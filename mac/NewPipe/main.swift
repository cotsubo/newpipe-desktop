// NewPipe Desktop for macOS: a native window holding a WKWebView of the app. The app's engine
// (NewPipe Extractor, the library and a local server) is a bundled Java program this starts.

import Cocoa
import WebKit

let appVersion = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "1.0"

private let pageStyle = """
<style>
html,body{margin:0;height:100%;background:#000;color:#eee;font:15px -apple-system,system-ui,sans-serif}
.c{height:100%;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:18px;text-align:center;padding:24px;box-sizing:border-box}
.s{width:44px;height:44px;border-radius:50%;border:4px solid #333;border-top-color:#e53935;animation:r .9s linear infinite}
@keyframes r{to{transform:rotate(360deg)}}
p{max-width:560px;line-height:1.5;color:#bbb} code{background:#1b1b1b;padding:2px 6px;border-radius:4px}
</style>
"""
private func errorPage(_ title: String, _ text: String) -> String {
    return pageStyle + "<div class=\"c\"><h2>\(title)</h2><p>\(text)</p></div>"
}

private func htmlEscape(_ s: String) -> String {
    return s.replacingOccurrences(of: "&", with: "&amp;").replacingOccurrences(of: "<", with: "&lt;")
        .replacingOccurrences(of: ">", with: "&gt;")
}

final class AppDelegate: NSObject, NSApplicationDelegate, WKNavigationDelegate, WKUIDelegate, NSWindowDelegate,
    WKScriptMessageHandlerWithReply {
    var window: NSWindow!
    var webView: WKWebView!
    var engine: Process?
    var engineInput: Pipe?
    var engineOutput = Data()
    /// Phone sync's Bonjour announcement (while the engine's sync service is running).
    var syncService: NetService?
    var syncAnnounced = ""
    let localNetwork = LocalNetwork()
    var baseURL: URL?
    var pendingLinks: [String] = []
    var quitting = false
    var titleObservation: NSKeyValueObservation?
    var updater: Updater!
    var updateMenuItem: NSMenuItem?

    lazy var dataDir: URL = {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        var dir = base.appendingPathComponent("NewPipe Desktop", isDirectory: true)
        // for development and testing: run on another library than your own
        if let other = ProcessInfo.processInfo.environment["NPD_DATA_DIR"], !other.isEmpty {
            dir = URL(fileURLWithPath: other, isDirectory: true)
        }
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }()

    // MARK: lifecycle

    func applicationDidFinishLaunching(_ notification: Notification) {
        updater = Updater(version: appVersion, logURL: dataDir.appendingPathComponent("update.log"))
        updater.onEvent = { [weak self] event in self?.showUpdateNews(event) }
        updater.onStateChange = { [weak self] in self?.updateStateChanged() }
        localNetwork.onChange = { [weak self] blocked in self?.localNetworkChanged(blocked) }
        buildMenu()
        buildWindow()
        startEngine()
        updater.start()
    }

    func applicationDidBecomeActive(_ notification: Notification) {
        localNetwork.checkAgain()
    }

    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool {
        return true
    }

    func applicationShouldTerminate(_ sender: NSApplication) -> NSApplication.TerminateReply {
        if quitting || baseURL == nil {
            stopEngine()
            return .terminateNow
        }
        quitting = true
        // let the page save the playing position, then stop the engine
        webView.evaluateJavaScript("try{saveProgress()}catch(e){}") { _, _ in }
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.3) {
            self.stopEngine()
            sender.reply(toApplicationShouldTerminate: true)
        }
        return .terminateLater
    }

    func applicationWillTerminate(_ notification: Notification) {
        syncService?.stop()
        stopEngine()
        updater?.installIfReady()   // a downloaded update goes in now that NewPipe is closing
    }

    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows flag: Bool) -> Bool {
        if !flag { window?.makeKeyAndOrderFront(nil) }
        return true
    }

    func application(_ application: NSApplication, open urls: [URL]) {
        for url in urls where url.scheme == "http" || url.scheme == "https" {
            pendingLinks.append(url.absoluteString)
        }
        flushLinks()
    }

    // MARK: window

    func buildWindow() {
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .default()
        config.mediaTypesRequiringUserActionForPlayback = []
        config.allowsAirPlayForMediaPlayback = true
        if #available(macOS 12.3, *) {
            config.preferences.isElementFullscreenEnabled = true
        }
        config.preferences.javaScriptCanOpenWindowsAutomatically = false
        // the pages ask the window about updates and the home network through this
        config.userContentController.addScriptMessageHandler(self, contentWorld: .page, name: "npdMac")

        webView = WKWebView(frame: NSRect(x: 0, y: 0, width: 1280, height: 820), configuration: config)
        webView.navigationDelegate = self
        webView.uiDelegate = self
        webView.allowsBackForwardNavigationGestures = true
        webView.customUserAgent = nil
        if #available(macOS 12.0, *) {
            webView.underPageBackgroundColor = .black
        }
        if #available(macOS 13.3, *) {
            webView.isInspectable = ProcessInfo.processInfo.environment["NPD_DEVTOOLS"] != nil
        }
        let zoom = UserDefaults.standard.double(forKey: "zoom")
        if zoom > 0 { webView.pageZoom = CGFloat(zoom) }

        window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 1280, height: 820),
                          styleMask: [.titled, .closable, .miniaturizable, .resizable],
                          backing: .buffered, defer: false)
        window.title = "NewPipe"
        window.minSize = NSSize(width: 640, height: 420)
        window.collectionBehavior = [.fullScreenPrimary]
        window.backgroundColor = .black
        // A native "starting" screen rather than a page in the web view: a page there would stay
        // in its history, and Back (button, ⌘[ or a swipe) would return to it and seem to hang.
        window.contentView = makeLoadingView()
        window.delegate = self
        window.center()
        window.setFrameAutosaveName("NewPipeMainWindow")
        window.makeKeyAndOrderFront(nil)
        NSApp.activate(ignoringOtherApps: true)

        titleObservation = webView.observe(\.title, options: [.new]) { [weak self] view, _ in
            guard let self = self else { return }
            let t = view.title ?? "NewPipe"
            self.window.title = t.isEmpty ? "NewPipe" : (t.hasSuffix("NewPipe") ? t : t + " — NewPipe")
        }
    }

    private func makeLoadingView() -> NSView {
        let view = NSView()
        view.wantsLayer = true
        view.layer?.backgroundColor = NSColor.black.cgColor
        let spinner = NSProgressIndicator()
        spinner.style = .spinning
        spinner.appearance = NSAppearance(named: .darkAqua)
        spinner.startAnimation(nil)
        let label = NSTextField(labelWithString: "Starting NewPipe…")
        label.textColor = NSColor(white: 0.93, alpha: 1)
        label.font = .systemFont(ofSize: 15)
        let stack = NSStackView(views: [spinner, label])
        stack.orientation = .vertical
        stack.spacing = 18
        stack.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(stack)
        NSLayoutConstraint.activate([
            stack.centerXAnchor.constraint(equalTo: view.centerXAnchor),
            stack.centerYAnchor.constraint(equalTo: view.centerYAnchor),
        ])
        return view
    }

    /** Show the app's pages (or an error page) in the window. */
    private func showWebView() {
        if window.contentView !== webView { window.contentView = webView }
    }

    private func showError(_ title: String, _ text: String) {
        showWebView()
        webView.loadHTMLString(errorPage(title, text), baseURL: nil)
    }

    private func saveZoom() {
        UserDefaults.standard.set(Double(webView.pageZoom), forKey: "zoom")
    }

    func windowWillClose(_ notification: Notification) {
        saveZoom()
    }

    func buildMenu() {
        let main = NSMenu()

        let appItem = NSMenuItem()
        let appMenu = NSMenu()
        appMenu.addItem(withTitle: "About NewPipe", action: #selector(NSApplication.orderFrontStandardAboutPanel(_:)), keyEquivalent: "")
        updateMenuItem = appMenu.addItem(withTitle: "Check for Updates…", action: #selector(updateMenuChosen), keyEquivalent: "")
        appMenu.addItem(.separator())
        appMenu.addItem(withTitle: "Settings…", action: #selector(openSettings), keyEquivalent: ",")
        appMenu.addItem(.separator())
        appMenu.addItem(withTitle: "Hide NewPipe", action: #selector(NSApplication.hide(_:)), keyEquivalent: "h")
        let hideOthers = appMenu.addItem(withTitle: "Hide Others", action: #selector(NSApplication.hideOtherApplications(_:)), keyEquivalent: "h")
        hideOthers.keyEquivalentModifierMask = [.command, .option]
        appMenu.addItem(withTitle: "Show All", action: #selector(NSApplication.unhideAllApplications(_:)), keyEquivalent: "")
        appMenu.addItem(.separator())
        appMenu.addItem(withTitle: "Quit NewPipe", action: #selector(NSApplication.terminate(_:)), keyEquivalent: "q")
        appItem.submenu = appMenu
        main.addItem(appItem)

        let editItem = NSMenuItem()
        let edit = NSMenu(title: "Edit")
        edit.addItem(withTitle: "Undo", action: Selector(("undo:")), keyEquivalent: "z")
        let redo = edit.addItem(withTitle: "Redo", action: Selector(("redo:")), keyEquivalent: "z")
        redo.keyEquivalentModifierMask = [.command, .shift]
        edit.addItem(.separator())
        edit.addItem(withTitle: "Cut", action: #selector(NSText.cut(_:)), keyEquivalent: "x")
        edit.addItem(withTitle: "Copy", action: #selector(NSText.copy(_:)), keyEquivalent: "c")
        edit.addItem(withTitle: "Paste", action: #selector(NSText.paste(_:)), keyEquivalent: "v")
        edit.addItem(withTitle: "Select All", action: #selector(NSText.selectAll(_:)), keyEquivalent: "a")
        edit.addItem(.separator())
        edit.addItem(withTitle: "Find…", action: #selector(focusSearch), keyEquivalent: "f")
        editItem.submenu = edit
        main.addItem(editItem)

        let viewItem = NSMenuItem()
        let view = NSMenu(title: "View")
        view.addItem(withTitle: "Back", action: #selector(goBack), keyEquivalent: "[")
        view.addItem(withTitle: "Forward", action: #selector(goForward), keyEquivalent: "]")
        view.addItem(withTitle: "Reload", action: #selector(reloadPage), keyEquivalent: "r")
        view.addItem(.separator())
        view.addItem(withTitle: "Actual Size", action: #selector(zoomReset), keyEquivalent: "0")
        // "=" so that ⌘= works (as in Safari); "+" would need ⌘⇧= on most keyboards
        view.addItem(withTitle: "Zoom In", action: #selector(zoomIn), keyEquivalent: "=")
        view.addItem(withTitle: "Zoom Out", action: #selector(zoomOut), keyEquivalent: "-")
        view.addItem(.separator())
        let fs = view.addItem(withTitle: "Enter Full Screen", action: #selector(NSWindow.toggleFullScreen(_:)), keyEquivalent: "f")
        fs.keyEquivalentModifierMask = [.command, .control]
        viewItem.submenu = view
        main.addItem(viewItem)

        let windowItem = NSMenuItem()
        let win = NSMenu(title: "Window")
        win.addItem(withTitle: "Minimize", action: #selector(NSWindow.performMiniaturize(_:)), keyEquivalent: "m")
        win.addItem(withTitle: "Zoom", action: #selector(NSWindow.performZoom(_:)), keyEquivalent: "")
        win.addItem(withTitle: "Close", action: #selector(NSWindow.performClose(_:)), keyEquivalent: "w")
        windowItem.submenu = win
        main.addItem(windowItem)
        NSApp.windowsMenu = win

        NSApp.mainMenu = main
    }

    @objc func openSettings() { runJS("location.hash = '#/settings'") }
    @objc func focusSearch() { runJS("document.getElementById('search-input').focus()") }
    @objc func goBack() { webView.goBack() }
    @objc func goForward() { webView.goForward() }
    @objc func reloadPage() { webView.reload() }
    // saved at once: quitting with ⌘Q does not close the window, so windowWillClose never runs
    @objc func zoomReset() { webView.pageZoom = 1.0; saveZoom() }
    @objc func zoomIn() { webView.pageZoom = min(3.0, webView.pageZoom + 0.1); saveZoom() }
    @objc func zoomOut() { webView.pageZoom = max(0.5, webView.pageZoom - 0.1); saveZoom() }

    func runJS(_ script: String) {
        webView.evaluateJavaScript(script) { _, _ in }
    }

    // MARK: updates

    @objc func updateMenuChosen() {
        if updater.isReady { restartToUpdate() } else { updater.check(manual: true) }
    }

    func restartToUpdate() {
        guard updater.isReady else { return }
        updater.relaunchAfterInstall = true
        NSApp.terminate(nil)
    }

    private var updateState: [String: Any] {
        return ["version": appVersion, "automatic": updater.automatic, "status": updater.statusText,
                "ready": updater.isReady, "canUpdate": updater.canInstallInPlace]
    }

    private func json(_ value: Any) -> String {
        guard let data = try? JSONSerialization.data(withJSONObject: [value]),
              let text = String(data: data, encoding: .utf8) else { return "null" }
        return text + "[0]"
    }

    private func updateStateChanged() {
        if case .ready(let v) = updater.state {
            updateMenuItem?.title = "Restart to Install NewPipe \(v)"
        } else {
            updateMenuItem?.title = "Check for Updates…"
        }
        if baseURL != nil { runJS("window.npdMacUpdate && npdMacUpdate(\(json(updateState)))") }
    }

    /** News about an update: a message in the page (with "Restart now"), or a dialog if the page is not there. */
    private func showUpdateNews(_ event: Updater.Event) {
        if event.restart && !NSApp.isActive {
            NSApp.requestUserAttention(.informationalRequest)   // bounce the Dock icon once
        }
        let news = json(["text": event.text, "restart": event.restart])
        let script = "typeof npdMacNews === 'function' ? (npdMacNews(\(news)), true) : false"
        webView.evaluateJavaScript(script) { [weak self] result, _ in
            guard let self = self, (result as? Bool) != true else { return }
            let alert = NSAlert()
            alert.messageText = event.text
            if event.restart {
                alert.addButton(withTitle: "Restart Now")
                alert.addButton(withTitle: "Later")
            }
            alert.beginSheetModal(for: self.window) { r in
                if event.restart && r == .alertFirstButtonReturn { self.restartToUpdate() }
            }
        }
    }

    func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage,
                               replyHandler: @escaping (Any?, String?) -> Void) {
        // only the app's own pages may ask
        let origin = message.frameInfo.securityOrigin
        guard message.frameInfo.isMainFrame, let base = baseURL, origin.host == base.host, origin.port == base.port ?? 0,
              let body = message.body as? [String: Any], let action = body["action"] as? String else {
            replyHandler(nil, "not allowed")
            return
        }
        switch action {
        case "state": break
        case "setAutomatic": updater.automatic = body["value"] as? Bool ?? true
        case "check": updater.check(manual: true)
        case "restart":
            replyHandler(nil, nil)
            restartToUpdate()
            return
        case "localNetwork":
            localNetwork.watch()
            localNetwork.check { blocked in replyHandler(["blocked": blocked ?? false], nil) }
            return
        case "openLocalNetwork":
            // the list itself where this macOS has a link to it, else Privacy & Security
            if let url = URL(string: "x-apple.systempreferences:com.apple.settings.PrivacySecurity.extension?Privacy_LocalNetwork") {
                NSWorkspace.shared.open(url)
            }
            replyHandler(nil, nil)
            return
        default:
            replyHandler(nil, "unknown action")
            return
        }
        replyHandler(updateState, nil)
    }

    // MARK: the home network

    /// macOS refuses NewPipe the home network, or doesn't any more (LocalNetwork.swift).
    private func localNetworkChanged(_ blocked: Bool) {
        if !blocked && syncService != nil { announceSync(syncAnnounced) }   // the first one was refused
        if baseURL != nil { runJS("window.npdMacLocalNetwork && npdMacLocalNetwork(\(json(["blocked": blocked])))") }
    }

    func flushLinks() {
        guard baseURL != nil, webView != nil else { return }
        while !pendingLinks.isEmpty {
            let link = pendingLinks.removeFirst()
            if let data = try? JSONSerialization.data(withJSONObject: [link]),
               let json = String(data: data, encoding: .utf8) {
                runJS("submitSearch(\(json)[0])")
            }
        }
    }

    // MARK: links stay in the app only when they are the app's own pages

    private func isOwn(_ url: URL) -> Bool {
        if url.scheme == "about" || url.scheme == "blob" || url.scheme == "data" { return true }
        guard let base = baseURL else { return false }
        return url.host == base.host && url.port == base.port
    }

    func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction,
                 decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
        guard let url = navigationAction.request.url else { decisionHandler(.allow); return }
        if isOwn(url) { decisionHandler(.allow); return }
        if let s = url.scheme, ["http", "https", "mailto"].contains(s) {
            NSWorkspace.shared.open(url)
        }
        decisionHandler(.cancel)
    }

    func webView(_ webView: WKWebView, createWebViewWith configuration: WKWebViewConfiguration,
                 for navigationAction: WKNavigationAction, windowFeatures: WKWindowFeatures) -> WKWebView? {
        if let url = navigationAction.request.url, !isOwn(url), url.scheme == "http" || url.scheme == "https" {
            NSWorkspace.shared.open(url)
        }
        return nil
    }

    func webView(_ webView: WKWebView, runOpenPanelWith parameters: WKOpenPanelParameters,
                 initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping ([URL]?) -> Void) {
        let panel = NSOpenPanel()
        panel.allowsMultipleSelection = parameters.allowsMultipleSelection
        panel.canChooseDirectories = false
        panel.canChooseFiles = true
        panel.message = "Choose a NewPipe backup (NewPipeData-….zip)"
        panel.beginSheetModal(for: window) { response in
            completionHandler(response == .OK ? panel.urls : nil)
        }
    }

    func webView(_ webView: WKWebView, runJavaScriptAlertPanelWithMessage message: String,
                 initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping () -> Void) {
        let alert = NSAlert()
        alert.messageText = message
        alert.beginSheetModal(for: window) { _ in completionHandler() }
    }

    func webView(_ webView: WKWebView, runJavaScriptConfirmPanelWithMessage message: String,
                 initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping (Bool) -> Void) {
        let alert = NSAlert()
        alert.messageText = message
        alert.addButton(withTitle: "OK")
        alert.addButton(withTitle: "Cancel")
        alert.beginSheetModal(for: window) { r in completionHandler(r == .alertFirstButtonReturn) }
    }

    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
        if let base = baseURL { webView.load(URLRequest(url: base)) }
    }

    // MARK: engine

    private var javaURL: URL? {
        guard let res = Bundle.main.resourceURL else { return nil }
        #if arch(arm64)
        let order = ["runtime-arm64", "runtime-x64"]
        #else
        let order = ["runtime-x64", "runtime-arm64"]
        #endif
        for dir in order {
            let java = res.appendingPathComponent(dir).appendingPathComponent("bin/java")
            if FileManager.default.isExecutableFile(atPath: java.path) { return java }
        }
        return nil
    }

    func startEngine() {
        guard let java = javaURL, let jar = Bundle.main.url(forResource: "newpipe-desktop", withExtension: "jar") else {
            showError("NewPipe is incomplete", "The app’s engine is missing. Download NewPipe again.")
            return
        }
        let logURL = dataDir.appendingPathComponent("engine.log")
        // keep the log small: start a new one past 2 MB, keeping the previous one
        if let size = (try? FileManager.default.attributesOfItem(atPath: logURL.path))?[.size] as? NSNumber,
           size.intValue > 2_000_000 {
            let old = dataDir.appendingPathComponent("engine.log.1")
            try? FileManager.default.removeItem(at: old)
            try? FileManager.default.moveItem(at: logURL, to: old)
        }
        if !FileManager.default.fileExists(atPath: logURL.path) {
            FileManager.default.createFile(atPath: logURL.path, contents: nil)
        }
        let log = try? FileHandle(forWritingTo: logURL)
        log?.seekToEndOfFile()
        log?.write("\n--- starting \(Date())\n".data(using: .utf8)!)

        let p = Process()
        p.executableURL = java
        var args = ["-Xss2m", "-Xmx768m", "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1",
                    "-Djava.awt.headless=true", "-Dfile.encoding=UTF-8",
                    "-jar", jar.path, "--data-dir", dataDir.path]
        if let dev = ProcessInfo.processInfo.environment["NPD_DEV_WEB"] { args += ["--dev-web", dev] }
        p.arguments = args
        let input = Pipe()
        let output = Pipe()
        p.standardInput = input
        p.standardOutput = output
        p.standardError = log ?? FileHandle.nullDevice
        output.fileHandleForReading.readabilityHandler = { [weak self] handle in
            let chunk = handle.availableData
            if chunk.isEmpty { handle.readabilityHandler = nil; return }
            DispatchQueue.main.async { self?.engineSaid(chunk) }
        }
        p.terminationHandler = { [weak self] proc in
            DispatchQueue.main.async { self?.engineStopped(proc) }
        }
        do {
            try p.run()
            engine = p
            engineInput = input
        } catch {
            showError("NewPipe could not start", htmlEscape(error.localizedDescription))
        }
    }

    private func engineSaid(_ chunk: Data) {
        engineOutput.append(chunk)
        // handle whole lines only; keep a partial last line for the next chunk
        while let nl = engineOutput.firstIndex(of: 0x0A) {
            let lineData = engineOutput[engineOutput.startIndex..<nl]
            engineOutput.removeSubrange(engineOutput.startIndex...nl)
            guard let line = String(data: lineData, encoding: .utf8) else { continue }
            if line.hasPrefix("NPD_READY ") {
                let address = line.dropFirst("NPD_READY ".count).trimmingCharacters(in: .whitespaces)
                if baseURL == nil, let url = URL(string: address) {
                    baseURL = url
                    showWebView()
                    webView.load(URLRequest(url: url))
                    DispatchQueue.main.asyncAfter(deadline: .now() + 1.5) { self.flushLinks() }
                }
            } else if line.hasPrefix("NPD_SYNC ") {
                announceSync(String(line.dropFirst("NPD_SYNC ".count)))
            }
        }
    }

    /// "NPD_SYNC <port> <mac id> <name>" or "NPD_SYNC off": announce (or stop announcing) phone
    /// sync on the home network, so the phone finds this Mac even after its address changed.
    private func announceSync(_ what: String) {
        syncService?.stop()
        syncService = nil
        syncAnnounced = what
        let parts = what.split(separator: " ", maxSplits: 2).map(String.init)
        guard parts.count >= 2, let port = Int32(parts[0]) else { return }
        let name = parts.count > 2 ? parts[2] : (Host.current().localizedName ?? "Mac")
        let service = NetService(domain: "local.", type: "_npdsync._tcp.", name: name, port: port)
        service.setTXTRecord(NetService.data(fromTXTRecord: ["id": Data(parts[1].utf8)]))
        service.publish()
        syncService = service
    }

    private func engineStopped(_ proc: Process) {
        guard !quitting, proc === engine else { return }
        syncService?.stop()
        syncService = nil
        engineOutput = Data()
        baseURL = nil
        let log = dataDir.appendingPathComponent("engine.log").path
        showError("NewPipe’s engine stopped",
                  "It exited with code \(proc.terminationStatus). Details are in <code>\(htmlEscape(log))</code>. Quit NewPipe (⌘Q) and open it again.")
    }

    func stopEngine() {
        guard let p = engine else { return }
        engine = nil
        if !p.isRunning { return }
        try? engineInput?.fileHandleForWriting.close()   // the engine stops when its input closes
        let deadline = Date().addingTimeInterval(3)
        while p.isRunning && Date() < deadline { usleep(50_000) }
        if p.isRunning { p.terminate() }
    }
}

let app = NSApplication.shared
let delegate = AppDelegate()
app.delegate = delegate
app.setActivationPolicy(.regular)
app.run()
