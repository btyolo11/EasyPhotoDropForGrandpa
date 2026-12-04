import AppKit
import Darwin
import Foundation
import ServiceManagement
import Security
import SwiftUI
import UserNotifications

struct LaunchInfo: Decodable {
    let lan: Int
    let local: Int
    let id: String
}

struct Phone: Identifiable, Decodable {
    let id: String
    let name: String
}

struct PairOffer: Identifiable, Decodable {
    let id: String
    let name: String
    let code: String
}

struct IncomingBatch: Identifiable, Decodable {
    let id: String
    let name: String
    let decision: String
    let created: String
    let count: Int
    let total: Int64
    let received: Int64
    let completed: Int

    var active: Bool { decision == "accepted" && completed < count }
    var finished: Bool { decision == "accepted" && completed == count }
    var fraction: Double {
        total > 0 ? min(1, Double(received) / Double(total)) : Double(completed) / Double(max(1, count))
    }
    var detail: String {
        switch decision {
        case "pending": return "En attente"
        case "cancelled": return "Annulé"
        case "refused": return "Refusé"
        default: return finished ? "Terminé" : "Réception en cours"
        }
    }
}

struct ReceivedFile: Decodable {
    let name: String
    let size: Int64
    let path: String
    let duplicate: Bool?

    var url: URL { URL(fileURLWithPath: path) }
}

struct Snapshot: Decodable {
    var folder = ""
    var auto = false
    var offers: [PairOffer] = []
    var devices: [Phone] = []
    var batches: [IncomingBatch] = []
    var files: [ReceivedFile] = []
}

@MainActor
final class ReceiverModel: NSObject, ObservableObject, @preconcurrency NetServiceDelegate, @preconcurrency NetServiceBrowserDelegate {
    @Published private(set) var listening = false
    @Published private(set) var addresses: [String] = []
    @Published private(set) var state = Snapshot()
    @Published private(set) var pairingCode = ""
    @Published private(set) var nearby: [String] = []
    @Published private(set) var rates: [String: Double] = [:]
    @Published private(set) var loginStatus = SMAppService.mainApp.status
    @Published var error = ""

    private var process: Process?
    private var pipe: Pipe?
    private var info: LaunchInfo?
    private var dns: NetService?
    private var browser: NetServiceBrowser?
    private var timer: Timer?
    private var pairingExpires = Date.distantPast
    private var inFlight = false
    private var initialized = false
    private var completed: Set<String> = []
    private var notifiedOffers: Set<String> = []
    private var notifiedBatches: Set<String> = []
    private var samples: [String: (time: Date, bytes: Int64)] = [:]
    private var token = ""
    private let session: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 4
        config.connectionProxyDictionary = [:]
        config.urlCache = nil
        return URLSession(configuration: config)
    }()
    var onNewRequest: (() -> Void)?

    func launch() {
        guard process == nil else { return }
        do {
            let folders = FileManager.default
            let support = try folders.url(for: .applicationSupportDirectory, in: .userDomainMask,
                                          appropriateFor: nil, create: true).appendingPathComponent("PhotoDrop", isDirectory: true)
            let downloads = try folders.url(for: .downloadsDirectory, in: .userDomainMask,
                                            appropriateFor: nil, create: false).appendingPathComponent("PhotoDrop", isDirectory: true)
            guard let executable = Bundle.main.url(forAuxiliaryExecutable: "photodrop-receiver") else {
                throw NSError(domain: "PhotoDrop", code: 1, userInfo: [NSLocalizedDescriptionKey: "Le moteur de réception est absent."])
            }
            var random = [UInt8](repeating: 0, count: 32)
            guard SecRandomCopyBytes(kSecRandomDefault, random.count, &random) == errSecSuccess else {
                throw NSError(domain: "PhotoDrop", code: 2, userInfo: [NSLocalizedDescriptionKey: "Impossible de sécuriser la connexion locale."])
            }
            let key = random.map { String(format: "%02x", $0) }.joined()
            let child = Process()
            let output = Pipe()
            let input = Pipe()
            child.executableURL = executable
            child.arguments = [support.path, downloads.path]
            var environment = ProcessInfo.processInfo.environment
            environment["PHOTODROP_CONTROL"] = key
            child.environment = environment
            child.standardOutput = output
            child.standardInput = input
            child.terminationHandler = { [weak self] _ in
                DispatchQueue.main.async { self?.disconnect("La réception locale s’est arrêtée.") }
            }
            try child.run()
            process = child
            pipe = input
            token = key
            error = ""
            DispatchQueue.global(qos: .userInitiated).async { [weak self] in
                let handle = output.fileHandleForReading
                var line = Data()
                while line.count < 1024, let data = try? handle.read(upToCount: 1), let byte = data.first, byte != 10 {
                    line.append(byte)
                }
                let startup = try? JSONDecoder().decode(LaunchInfo.self, from: line)
                DispatchQueue.main.async {
                    guard let self, self.process === child else { return }
                    if let startup { self.ready(startup) }
                    else { self.stop(); self.error = "Le moteur de réception n’a pas démarré." }
                }
            }
        } catch { self.error = error.localizedDescription }
    }

    private func ready(_ startup: LaunchInfo) {
        info = startup
        listening = true
        addresses = Self.localAddresses().map { "\($0):\(startup.lan)" }
        let name = Host.current().localizedName ?? "Mon Mac"
        let service = NetService(domain: "local.", type: "_photodrop._tcp.", name: name, port: Int32(startup.lan))
        service.delegate = self
        service.setTXTRecord(NetService.data(fromTXTRecord: ["id": Data(startup.id.utf8), "v": Data("1".utf8)]))
        dns = service
        service.publish()
        let phones = NetServiceBrowser()
        phones.delegate = self
        browser = phones
        phones.searchForServices(ofType: "_photodrop-tx._tcp.", inDomain: "local.")
        timer = Timer.scheduledTimer(withTimeInterval: 1, repeats: true) { [weak self] _ in
            Task { @MainActor in self?.poll() }
        }
        poll()
    }

    func stop() {
        if let child = process { child.terminationHandler = nil }
        disconnect("")
    }

    private func disconnect(_ message: String) {
        timer?.invalidate()
        timer = nil
        dns?.stop()
        dns = nil
        browser?.stop()
        browser = nil
        try? pipe?.fileHandleForWriting.close()
        if process?.isRunning == true { process?.terminate() }
        pipe = nil
        process = nil
        info = nil
        listening = false
        addresses = []
        nearby = []
        pairingCode = ""
        initialized = false
        if !message.isEmpty { error = message }
    }

    func netService(_ sender: NetService, didNotPublish errorDict: [String: NSNumber]) {
        error = "La découverte Bonjour est indisponible. Utilise l’adresse du Mac."
    }

    func netServiceBrowser(_ browser: NetServiceBrowser, didFind service: NetService, moreComing: Bool) {
        if !nearby.contains(service.name) { nearby = (nearby + [service.name]).sorted() }
    }

    func netServiceBrowser(_ browser: NetServiceBrowser, didRemove service: NetService, moreComing: Bool) {
        nearby.removeAll { $0 == service.name }
    }

    private func poll() {
        guard !inFlight, let info else { return }
        if Date() >= pairingExpires { pairingCode = "" }
        let activeAddresses = Self.localAddresses().map { "\($0):\(info.lan)" }
        if activeAddresses != addresses { addresses = activeAddresses }
        inFlight = true
        request("/snapshot") { [weak self] result in
            guard let self else { return }
            self.inFlight = false
            guard self.info?.local == info.local else { return }
            if case let .success(data) = result, let snapshot = try? JSONDecoder().decode(Snapshot.self, from: data) {
                self.update(snapshot)
            }
        }
    }

    private func update(_ snapshot: Snapshot) {
        let now = Date()
        var nextSamples: [String: (Date, Int64)] = [:]
        var nextRates: [String: Double] = [:]
        for batch in snapshot.batches where batch.active {
            if let previous = samples[batch.id] {
                nextRates[batch.id] = Double(max(0, batch.received - previous.bytes)) / max(0.1, now.timeIntervalSince(previous.time))
            }
            nextSamples[batch.id] = (now, batch.received)
        }
        let batchIDs = Set(snapshot.batches.filter(\.finished).map(\.id))
        let offerIDs = Set(snapshot.offers.map(\.id))
        let pendingIDs = Set(snapshot.batches.filter { $0.decision == "pending" }.map(\.id))
        if initialized {
            for batch in snapshot.batches where batch.finished && !completed.contains(batch.id) {
                notify("Transfert reçu", "\(batch.count) fichier(s) de \(batch.name).")
            }
        }
        if !offerIDs.subtracting(notifiedOffers).isEmpty || !pendingIDs.subtracting(notifiedBatches).isEmpty {
            onNewRequest?()
            notify("Demande PhotoDrop", "Ouvre PhotoDrop pour consulter la demande.")
        }
        if !offerIDs.isEmpty && snapshot.offers.count < state.offers.count { pairingCode = "" }
        notifiedOffers = offerIDs
        notifiedBatches = pendingIDs
        initialized = true
        completed = batchIDs
        samples = nextSamples
        rates = nextRates
        state = snapshot
    }

    func openPair() {
        request("/pair/open", body: [:]) { [weak self] result in
            guard let self else { return }
            switch result {
            case let .success(data):
                if let payload = try? JSONSerialization.jsonObject(with: data) as? [String: String], let code = payload["code"] {
                    self.pairingCode = stride(from: 0, to: code.count, by: 4).map { offset in
                        String(code.dropFirst(offset).prefix(4)).uppercased()
                    }.joined(separator: "-")
                    self.pairingExpires = Date().addingTimeInterval(120)
                }
            case let .failure(reason): self.error = reason.localizedDescription
            }
        }
    }

    func pair(_ id: String, accept: Bool) {
        command("/pair/decision", ["id": id, "accept": accept])
        if accept { pairingCode = "" }
    }

    func approve(_ id: String, accept: Bool) { command("/batch/decision", ["id": id, "accept": accept]) }
    func cancel(_ id: String) { command("/batch/decision", ["id": id, "cancel": true]) }
    func remove(_ id: String) { command("/device/remove", ["id": id]) }
    func setAuto(_ value: Bool) { command("/settings", ["auto": value]) }

    func chooseFolder() {
        let picker = NSOpenPanel()
        picker.canChooseFiles = false
        picker.canChooseDirectories = true
        picker.canCreateDirectories = true
        picker.allowsMultipleSelection = false
        picker.prompt = "Choisir"
        picker.message = "Choisis le dossier où PhotoDrop enregistrera les fichiers reçus."
        if picker.runModal() == .OK, let url = picker.url { command("/settings", ["folder": url.path]) }
    }

    func revealFolder() {
        if !state.folder.isEmpty { NSWorkspace.shared.open(URL(fileURLWithPath: state.folder, isDirectory: true)) }
    }

    func setLaunchAtLogin(_ value: Bool) {
        let service = SMAppService.mainApp
        do {
            if value { try service.register() } else { try service.unregister() }
            loginStatus = service.status
            if loginStatus == .requiresApproval { SMAppService.openSystemSettingsLoginItems() }
        } catch {
            loginStatus = service.status
            self.error = "L’ouverture à la connexion est indisponible pour cette copie. Installe PhotoDrop dans Applications."
        }
    }

    func refreshLoginStatus() { loginStatus = SMAppService.mainApp.status }

    private func command(_ path: String, _ body: [String: Any]) {
        request(path, body: body) { [weak self] result in
            if case let .failure(reason) = result { self?.error = reason.localizedDescription }
            self?.poll()
        }
    }

    private func request(_ path: String, body: [String: Any]? = nil,
                         completion: @escaping @MainActor (Result<Data, Error>) -> Void) {
        guard let info, let url = URL(string: "http://127.0.0.1:\(info.local)\(path)") else {
            completion(.failure(NSError(domain: "PhotoDrop", code: 3,
                       userInfo: [NSLocalizedDescriptionKey: "La réception locale est indisponible."])))
            return
        }
        var request = URLRequest(url: url)
        request.setValue("Bearer " + token, forHTTPHeaderField: "Authorization")
        if let body {
            request.httpMethod = "POST"
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
            request.httpBody = try? JSONSerialization.data(withJSONObject: body)
        }
        session.dataTask(with: request) { data, response, error in
            let result: Result<Data, Error>
            if let error { result = .failure(error) }
            else if let data, let http = response as? HTTPURLResponse, (200..<300).contains(http.statusCode) {
                result = .success(data)
            } else {
                let payload = data.flatMap { try? JSONSerialization.jsonObject(with: $0) as? [String: String] }
                result = .failure(NSError(domain: "PhotoDrop", code: 4,
                    userInfo: [NSLocalizedDescriptionKey: payload?["error"] ?? "Le moteur de réception est indisponible."]))
            }
            DispatchQueue.main.async { completion(result) }
        }.resume()
    }

    func requestNotifications() {
        UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound]) { _, _ in }
    }

    private func notify(_ title: String, _ message: String) {
        let content = UNMutableNotificationContent()
        content.title = title
        content.body = message
        content.sound = .default
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: UUID().uuidString, content: content, trigger: nil))
    }

    private static func localAddresses() -> [String] {
        var list: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&list) == 0, let first = list else { return [] }
        defer { freeifaddrs(first) }
        var addresses = Set<String>()
        var cursor: UnsafeMutablePointer<ifaddrs>? = first
        while let link = cursor {
            let entry = link.pointee
            if let address = entry.ifa_addr, address.pointee.sa_family == UInt8(AF_INET),
               entry.ifa_flags & UInt32(IFF_UP) != 0, entry.ifa_flags & UInt32(IFF_LOOPBACK) == 0 {
                var ip = [CChar](repeating: 0, count: Int(NI_MAXHOST))
                if getnameinfo(address, socklen_t(address.pointee.sa_len), &ip, socklen_t(ip.count), nil, 0, NI_NUMERICHOST) == 0 {
                    addresses.insert(String(cString: ip))
                }
            }
            cursor = entry.ifa_next
        }
        return addresses.sorted()
    }
}
