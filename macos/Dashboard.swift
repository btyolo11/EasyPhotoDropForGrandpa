import AppKit
import QuickLookThumbnailing
import SwiftUI

@MainActor
struct Dashboard: View {
    @ObservedObject var model: ReceiverModel
    @State private var section = "Réception"
    @State private var removing: Phone?
    private let blue = Color(red: 0.12, green: 0.40, blue: 0.92)

    var body: some View {
        VStack(spacing: 0) {
            header
            Divider()
            Picker("Page", selection: $section) {
                Text("Réception").tag("Réception")
                Text("Historique").tag("Historique")
                Text("Réglages").tag("Réglages")
            }
            .labelsHidden()
            .pickerStyle(.segmented)
            .frame(maxWidth: 420)
            .padding(.top, 15)
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    if !model.error.isEmpty {
                        HStack(alignment: .top) {
                            Image(systemName: "exclamationmark.circle")
                            Text(model.error).frame(maxWidth: .infinity, alignment: .leading)
                            Button("Fermer") { model.error = "" }.buttonStyle(.borderless)
                        }
                        .padding(12)
                        .background(Color.orange.opacity(0.13), in: RoundedRectangle(cornerRadius: 12))
                    }
                    ForEach(model.state.offers) { offer in pairRequest(offer) }
                    ForEach(model.state.batches.filter { $0.decision == "pending" }) { batch in batchRequest(batch) }
                    switch section {
                    case "Réglages": settings
                    case "Historique": history
                    default: reception
                    }
                }
                .padding(22)
            }
        }
        .background(Color(nsColor: .windowBackgroundColor))
        .frame(minWidth: 560, idealWidth: 660, minHeight: 470, idealHeight: 665)
        .tint(blue)
        .confirmationDialog("Retirer cet appareil de confiance ?", isPresented: Binding(
            get: { removing != nil }, set: { if !$0 { removing = nil } }
        ), titleVisibility: .visible) {
            Button("Retirer", role: .destructive) {
                if let removing { model.remove(removing.id) }
                removing = nil
            }
            Button("Retour", role: .cancel) { removing = nil }
        }
        .onReceive(NotificationCenter.default.publisher(for: NSApplication.didBecomeActiveNotification)) { _ in
            model.refreshLoginStatus()
        }
    }

    private var header: some View {
        HStack(spacing: 14) {
            Image(nsImage: NSImage(named: NSImage.Name("AppIcon")) ?? NSApp.applicationIconImage)
                .resizable().aspectRatio(contentMode: .fit).frame(width: 56, height: 56)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 5) {
                Text("EasyPhotoDropForGrandpa").font(.system(size: 26, weight: .semibold)).accessibilityAddTraits(.isHeader)
                Label(model.listening ? "Prêt à recevoir" : "Réception indisponible",
                      systemImage: model.listening ? "checkmark.circle.fill" : "exclamationmark.circle")
                    .foregroundStyle(model.listening ? Color.green : Color.secondary)
                    .font(.subheadline)
            }
            Spacer()
            Button { model.revealFolder() } label: { Label("Ouvrir le dossier", systemImage: "folder") }
                .disabled(model.state.folder.isEmpty)
        }
        .padding(20)
    }

    private var reception: some View {
        VStack(alignment: .leading, spacing: 16) {
            group("Connexion") {
                if model.listening {
                    Text("Connecte ton téléphone et ce Mac au même réseau Wi-Fi.").foregroundStyle(.secondary)
                    if !model.nearby.isEmpty { Label(model.nearby.joined(separator: " · "), systemImage: "iphone") }
                    HStack {
                        Button("Appairer un téléphone") { model.openPair() }
                            .buttonStyle(.borderedProminent)
                        Spacer()
                    }
                    if !model.pairingCode.isEmpty {
                        VStack(alignment: .leading, spacing: 5) {
                            Text("Code à saisir sur le téléphone").font(.subheadline)
                            Text(model.pairingCode).font(.system(.title2, design: .monospaced).weight(.semibold))
                                .textSelection(.enabled)
                        }
                    }
                    if model.addresses.isEmpty {
                        Text("Aucune adresse IPv4 active.").foregroundStyle(.secondary)
                    } else {
                        ForEach(model.addresses, id: \.self) { address in
                            HStack {
                                Text(address).font(.system(.body, design: .monospaced)).textSelection(.enabled)
                                Button("Copier l’adresse") {
                                    NSPasteboard.general.clearContents()
                                    NSPasteboard.general.setString(address, forType: .string)
                                }
                                .buttonStyle(.borderless)
                            }
                        }
                    }
                } else {
                    Button("Relancer la réception") { model.launch() }
                }
            }

            group("Transferts en cours") {
                let active = model.state.batches.filter(\.active)
                if active.isEmpty { Text("Aucun transfert en cours.").foregroundStyle(.secondary) }
                ForEach(active) { batch in
                    VStack(alignment: .leading, spacing: 7) {
                        HStack {
                            Text(batch.name).fontWeight(.medium)
                            Spacer()
                            Button("Annuler") { model.cancel(batch.id) }.buttonStyle(.borderless)
                        }
                        ProgressView(value: batch.fraction)
                            .accessibilityLabel("Progression du transfert de \(batch.name)")
                            .accessibilityValue(Text(batch.fraction, format: .percent.precision(.fractionLength(0))))
                        let speed = model.rates[batch.id] ?? 0
                        Text("\(batch.completed)/\(batch.count) fichiers · \(bytes(batch.received)) / \(bytes(batch.total)) · \(bytes(Int64(speed)))/s")
                            .foregroundStyle(.secondary)
                            .font(.caption.monospacedDigit())
                    }
                }
            }
            group("Reçus récemment") { files(Array(model.state.files.prefix(8))) }
        }
    }

    private var history: some View {
        VStack(alignment: .leading, spacing: 16) {
            group("Fichiers reçus") { files(model.state.files) }
            group("Historique des transferts") {
                if model.state.batches.isEmpty { Text("Aucun transfert.").foregroundStyle(.secondary) }
                ForEach(model.state.batches) { batch in
                    HStack {
                        VStack(alignment: .leading, spacing: 4) {
                            Text(batch.name).fontWeight(.medium)
                            Text("\(batch.completed)/\(batch.count) fichiers · \(date(batch.created))")
                                .font(.caption).foregroundStyle(.secondary)
                        }
                        Spacer()
                        Text(batch.detail).foregroundStyle(.secondary)
                    }
                }
            }
        }
    }

    private var settings: some View {
        VStack(alignment: .leading, spacing: 16) {
            group("Réception") {
                Toggle("Accepter automatiquement les appareils de confiance", isOn: Binding(
                    get: { model.state.auto }, set: { model.setAuto($0) }
                ))
                Text(model.state.folder).font(.caption).foregroundStyle(.secondary).textSelection(.enabled)
                Button("Changer le dossier de réception") { model.chooseFolder() }
                Button("Autoriser les notifications") { model.requestNotifications() }
                Toggle("Ouvrir à la connexion au Mac", isOn: Binding(
                    get: { model.loginStatus == .enabled || model.loginStatus == .requiresApproval },
                    set: { model.setLaunchAtLogin($0) }
                ))
                if model.loginStatus == .requiresApproval { Text("Autorisation à confirmer dans Réglages Système.").foregroundStyle(.secondary) }
            }
            .disabled(!model.listening)
            group("Appareils de confiance") {
                if model.state.devices.isEmpty { Text("Aucun téléphone appairé.").foregroundStyle(.secondary) }
                ForEach(model.state.devices) { phone in
                    HStack {
                        Label(phone.name, systemImage: "iphone")
                        Spacer()
                        Button("Retirer") { removing = phone }
                    }
                }
            }
        }
    }

    private func pairRequest(_ offer: PairOffer) -> some View {
        group("Appairage demandé") {
            Text("Vérifie que \(offer.name) affiche le même code.")
            Text(offer.code.uppercased())
                .font(.system(.title2, design: .monospaced).weight(.semibold))
                .textSelection(.enabled)
            HStack {
                Button("Accepter") { model.pair(offer.id, accept: true) }.buttonStyle(.borderedProminent)
                Button("Refuser") { model.pair(offer.id, accept: false) }
            }
        }
    }

    private func batchRequest(_ batch: IncomingBatch) -> some View {
        group("Demande de transfert") {
            Text("\(batch.name) souhaite envoyer \(batch.count) fichier(s) · \(bytes(batch.total))")
            HStack {
                Button("Accepter") { model.approve(batch.id, accept: true) }.buttonStyle(.borderedProminent)
                Button("Refuser") { model.approve(batch.id, accept: false) }
            }
        }
    }

    private func group<Content: View>(_ title: String, @ViewBuilder _ content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 11) {
            Text(title).font(.headline).accessibilityAddTraits(.isHeader)
            content()
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Color(nsColor: .controlBackgroundColor), in: RoundedRectangle(cornerRadius: 15))
        .overlay {
            RoundedRectangle(cornerRadius: 15).strokeBorder(Color.primary.opacity(0.08), lineWidth: 1)
        }
    }

    @ViewBuilder
    private func files(_ files: [ReceivedFile]) -> some View {
        if files.isEmpty { Text("Aucun fichier reçu.").foregroundStyle(.secondary) }
        LazyVStack(alignment: .leading, spacing: 10) {
            ForEach(Array(files.enumerated()), id: \.offset) { _, file in
                HStack(spacing: 10) {
                    FileThumbnail(url: file.url)
                    VStack(alignment: .leading, spacing: 3) {
                        Text(file.url.lastPathComponent).lineLimit(1)
                        Text(bytes(file.size) + (file.duplicate == true ? " · Doublon retrouvé" : ""))
                            .font(.caption).foregroundStyle(.secondary)
                    }
                    Spacer()
                    Button("Afficher") { NSWorkspace.shared.activateFileViewerSelecting([file.url]) }
                }
                .id(file.path)
            }
        }
    }

    private func bytes(_ count: Int64) -> String {
        ByteCountFormatter.string(fromByteCount: count, countStyle: .file)
    }

    private func date(_ string: String) -> String {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        if let date = formatter.date(from: string) { return date.formatted(date: .abbreviated, time: .shortened) }
        formatter.formatOptions = [.withInternetDateTime]
        return formatter.date(from: string)?.formatted(date: .abbreviated, time: .shortened) ?? ""
    }
}

@MainActor
private struct FileThumbnail: View {
    let url: URL
    @State private var rendered: NSImage?

    var body: some View {
        Group {
            if let rendered { Image(nsImage: rendered).resizable().aspectRatio(contentMode: .fit) }
            else { Image(systemName: "doc").foregroundStyle(.secondary) }
        }
        .frame(width: 38, height: 38)
        .background(Color.accentColor.opacity(0.09), in: RoundedRectangle(cornerRadius: 7))
        .accessibilityHidden(true)
        .task(id: url) {
            let query = QLThumbnailGenerator.Request(fileAt: url, size: CGSize(width: 76, height: 76), scale: 1,
                                                     representationTypes: .all)
            if let thumb = try? await QLThumbnailGenerator.shared.generateBestRepresentation(for: query) {
                rendered = thumb.nsImage
            }
        }
    }
}
