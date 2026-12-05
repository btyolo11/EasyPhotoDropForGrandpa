import AppKit
import SwiftUI
import UserNotifications

@MainActor
final class PhotoDropApp: NSObject, NSApplicationDelegate, UNUserNotificationCenterDelegate {
    private let model = ReceiverModel()
    private var statusItem: NSStatusItem?
    private var window: NSWindow?

    func applicationDidFinishLaunching(_ notification: Notification) {
        UNUserNotificationCenter.current().delegate = self
        let status = NSStatusBar.system.statusItem(withLength: NSStatusItem.squareLength)
        status.button?.image = NSImage(systemSymbolName: "arrow.down.to.line.compact", accessibilityDescription: "EasyPhotoDropForGrandpa")
        status.button?.toolTip = "EasyPhotoDropForGrandpa"
        let menu = NSMenu()
        let show = NSMenuItem(title: "Ouvrir EasyPhotoDropForGrandpa", action: #selector(openWindow), keyEquivalent: "")
        show.target = self
        menu.addItem(show)
        menu.addItem(.separator())
        let quit = NSMenuItem(title: "Quitter EasyPhotoDropForGrandpa", action: #selector(NSApplication.terminate(_:)), keyEquivalent: "q")
        quit.target = NSApp
        menu.addItem(quit)
        status.menu = menu
        statusItem = status
        installMainMenu()
        model.onNewRequest = { [weak self] in self?.showRequest() }
        model.launch()
        openWindow()
    }

    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows flag: Bool) -> Bool {
        openWindow()
        return true
    }

    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool { false }
    func applicationWillTerminate(_ notification: Notification) { model.stop() }

    @objc private func openWindow() {
        let window = dashboardWindow()
        window.makeKeyAndOrderFront(nil)
        NSApp.activate(ignoringOtherApps: true)
    }

    private func showRequest() {
        let window = dashboardWindow()
        if !window.isVisible { window.orderFrontRegardless() }
    }

    private func dashboardWindow() -> NSWindow {
        if let existing = window { return existing }
        let controller = NSHostingController(rootView: Dashboard(model: model))
        let panel = NSWindow(contentViewController: controller)
        panel.title = "EasyPhotoDropForGrandpa"
        panel.styleMask = [.titled, .closable, .miniaturizable, .resizable]
        panel.setContentSize(NSSize(width: 660, height: 665))
        panel.minSize = NSSize(width: 560, height: 470)
        panel.isReleasedWhenClosed = false
        panel.center()
        window = panel
        return panel
    }

    private func installMainMenu() {
        let menu = NSMenu()
        let app = NSMenuItem()
        let commands = NSMenu()
        commands.addItem(withTitle: "À propos d’EasyPhotoDropForGrandpa", action: #selector(NSApplication.orderFrontStandardAboutPanel(_:)), keyEquivalent: "")
        commands.addItem(.separator())
        commands.addItem(withTitle: "Quitter EasyPhotoDropForGrandpa", action: #selector(NSApplication.terminate(_:)), keyEquivalent: "q")
        app.submenu = commands
        menu.addItem(app)
        let editing = NSMenuItem()
        let edits = NSMenu(title: "Édition")
        edits.addItem(withTitle: "Copier", action: #selector(NSText.copy(_:)), keyEquivalent: "c")
        edits.addItem(withTitle: "Tout sélectionner", action: #selector(NSText.selectAll(_:)), keyEquivalent: "a")
        editing.submenu = edits
        menu.addItem(editing)
        NSApp.mainMenu = menu
    }

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification,
                                withCompletionHandler completion: @escaping (UNNotificationPresentationOptions) -> Void) {
        completion([.banner, .sound])
    }

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse,
                                withCompletionHandler completion: @escaping () -> Void) {
        DispatchQueue.main.async { self.openWindow(); completion() }
    }
}

@main
enum PhotoDrop {
    @MainActor static func main() {
        let app = NSApplication.shared
        let delegate = PhotoDropApp()
        app.delegate = delegate
        app.setActivationPolicy(.regular)
        withExtendedLifetime(delegate) { app.run() }
    }
}
