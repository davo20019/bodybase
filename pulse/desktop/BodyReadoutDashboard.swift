import AppKit
import WebKit
import SwiftUI

private final class ScriptMessageProxy: NSObject, WKScriptMessageHandler {
    weak var target: PulseWindow?
    init(target: PulseWindow) { self.target = target }
    func userContentController(_ controller: WKUserContentController, didReceive message: WKScriptMessage) {
        target?.handleMessage(message)
    }
}

final class PulseWindow: NSObject, NSWindowDelegate, WKNavigationDelegate, WKDownloadDelegate {
    private var window: NSWindow!
    private var web: WKWebView!
    private var skeleton: NSView!
    private var process = Process()
    private var input = Pipe()
    private var output = Pipe()
    private var root: URL?
    private var pendingLocalURL: URL?
    private var openECGAfterLaunch = CommandLine.arguments.contains("--ecg")
    private var closing = false
    private let checking = CommandLine.arguments.contains("--check")
    private var checkStage = "starting the dashboard worker"

    private var titleObservation: NSKeyValueObservation?
    private var urlObservation: NSKeyValueObservation?
    private var scriptProxy: ScriptMessageProxy?
    private var backAccessory: NSTitlebarAccessoryViewController?
    private var downloads = Set<WKDownload>()

    private var assistantPanel: NSWindow?
    private var assistantSheet: NSWindow?

    func install() {
        NSAppleEventManager.shared().setEventHandler(self, andSelector: #selector(reopen(_:reply:)),
            forEventClass: AEEventClass(kCoreEventClass), andEventID: AEEventID(kAEReopenApplication))
        NSApp.appearance = NSAppearance(named: .darkAqua)
        let menu = NSMenu()
        for (title, actions) in [
            ("BodyReadout", [("Dashboard", "dashboard:", "0"), ("AI Assistants…", "assistants:", ","), ("Move history to phone…", "moveHistory:", ""),
                                      ("Quit BodyReadout", "terminate:", "q")]),
            ("Edit", [("Undo","undo:","z"),("Cut","cut:","x"),("Copy","copy:","c"),
                      ("Paste","paste:","v"),("Select All","selectAll:","a")]),
            ("View", [("Latest night","latest:","1"),("ECG research","ecgResearch:","2"),
                      ("Quick Switch…","quickSwitch:","k"),("Back","previous:","["),
                      ("Forward","next:","]"),("Refresh","reloadPage:","r")]),
            ("Window", [("Minimize","performMiniaturize:","m"),("Close","performClose:","w")])
        ] {
            let submenu = NSMenu(title: title)
            menu.addItem(withTitle: title, action: nil, keyEquivalent: "").submenu = submenu
            for (label, selector, key) in actions {
                let item = submenu.addItem(withTitle: label, action: NSSelectorFromString(selector), keyEquivalent: key)
                if title == "View" || ["moveHistory:", "dashboard:", "assistants:"].contains(selector) { item.target = self }
            }
        }
        NSApp.mainMenu = menu
        if checking {
            let assistant = assistantWindow()
            precondition(assistant.contentView != nil)
            // Cold CI hosts start both a bundled Python process and WebKit.
            DispatchQueue.main.asyncAfter(deadline: .now() + 120) {
                self.fail("Dashboard check timed out while " + self.checkStage)
            }
        }
    }

    @objc private func reopen(_ event: NSAppleEventDescriptor, reply: NSAppleEventDescriptor) {
        dashboard(nil)
    }

    private func makeSkeleton(in container: NSView) -> NSView {
        let view = NSView(frame: container.bounds)
        view.autoresizingMask = [.width, .height]
        view.wantsLayer = true
        view.layer?.backgroundColor = NSColor(red: 0.035, green: 0.071, blue: 0.118, alpha: 1).cgColor
        let stack = NSStackView()
        stack.orientation = .vertical
        stack.alignment = .centerX
        stack.spacing = 14
        let brand = NSTextField(labelWithString: "BodyReadout")
        brand.font = .systemFont(ofSize: 24, weight: .semibold)
        brand.textColor = NSColor(red: 0.57, green: 0.93, blue: 0.83, alpha: 1)
        let label = NSTextField(labelWithString: "Opening dashboard…")
        label.font = .systemFont(ofSize: 14)
        label.textColor = NSColor(red: 0.61, green: 0.69, blue: 0.77, alpha: 1)
        let bar = NSProgressIndicator()
        bar.style = .bar
        bar.isIndeterminate = true
        bar.controlSize = .small
        bar.widthAnchor.constraint(equalToConstant: 180).isActive = true
        bar.startAnimation(nil)
        stack.addArrangedSubview(brand)
        stack.addArrangedSubview(label)
        stack.addArrangedSubview(bar)
        stack.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(stack)
        NSLayoutConstraint.activate([
            stack.centerXAnchor.constraint(equalTo: view.centerXAnchor),
            stack.centerYAnchor.constraint(equalTo: view.centerYAnchor),
        ])
        return view
    }

    private func showSkeleton() {
        guard let container = window?.contentView, let skeleton else { return }
        container.addSubview(skeleton, positioned: .above, relativeTo: nil)
        skeleton.frame = container.bounds
        skeleton.isHidden = false
    }

    private func hideSkeleton() {
        skeleton?.isHidden = true
    }

    private func loadURL(_ url: URL) {
        guard web != nil else { return }
        showSkeleton()
        web.load(URLRequest(url: url))
    }

    func openLocalURL(_ url: URL) {
        guard url.scheme == "http", url.host == "localhost" || url.host == "127.0.0.1", url.port != nil else { return }
        if window == nil {
            pendingLocalURL = url
            dashboard(nil)
            return
        }
        window.makeKeyAndOrderFront(nil)
        NSApp.activate(ignoringOtherApps: true)
        loadURL(url)
    }

    @objc func dashboard(_ sender: Any?) {
        if let current = window {
            current.makeKeyAndOrderFront(nil)
            NSApp.activate(ignoringOtherApps: true)
            return
        }
        closing = false
        root = nil
        process = Process()
        input = Pipe()
        output = Pipe()
        let frame = NSScreen.main?.visibleFrame ?? NSRect(x:0, y:0, width:1400, height:900)
        window = NSWindow(contentRect: NSRect(x:0,y:0,width:min(1430,frame.width*0.92),height:min(1050,frame.height*0.90)),
                          styleMask:[.titled,.resizable,.closable,.miniaturizable], backing:.buffered, defer:false)
        window.title = "BodyReadout"
        window.delegate = self
        window.isReleasedWhenClosed = false
        window.minSize = NSSize(width:720, height:510)
        window.center()
        if !checking { window.setFrameAutosaveName("BodyReadoutDashboard") }
        let config = WKWebViewConfiguration()
        config.websiteDataStore = checking ? .nonPersistent() : .default()
        config.mediaTypesRequiringUserActionForPlayback = []
        let proxy = ScriptMessageProxy(target: self)
        scriptProxy = proxy
        config.userContentController.add(proxy, name: "pulseApp")
        let container = NSView(frame: window.contentView!.bounds)
        container.autoresizingMask = [.width, .height]
        web = WKWebView(frame: container.bounds, configuration: config)
        web.autoresizingMask = [.width, .height]
        web.navigationDelegate = self
        web.allowsBackForwardNavigationGestures = true
        web.underPageBackgroundColor = NSColor(red:0.035,green:0.071,blue:0.118,alpha:1)
        container.addSubview(web)
        skeleton = makeSkeleton(in: container)
        container.addSubview(skeleton)
        window.contentView = container
        titleObservation = web.observe(\.title, options: [.new]) { [weak self] wv, _ in
            DispatchQueue.main.async {
                guard let self, let window = self.window, wv === self.web else { return }
                let title = wv.title ?? ""
                window.title = title.isEmpty ? "BodyReadout" : title
            }
        }
        urlObservation = web.observe(\.url, options: [.new]) { [weak self] _, _ in
            DispatchQueue.main.async { self?.updateChrome() }
        }
        if !checking {
            window.makeKeyAndOrderFront(nil)
            NSApp.activate(ignoringOtherApps:true)
        }
        let process = self.process
        let output = self.output
        process.executableURL = Bundle.main.executableURL
        process.arguments = ["--desktop"]
        process.standardInput = input
        process.standardOutput = output
        process.terminationHandler = { process in
            DispatchQueue.main.async {
                if !self.closing && self.process === process { self.fail("The local viewer stopped. Reopen the dashboard.") }
            }
        }
        do { try process.run() }
        catch { return fail("Unable to start the local viewer. Reinstall BodyReadout and try again.") }
        DispatchQueue.global().async {
            let data = output.fileHandleForReading.availableData
            let address = String(data:data,encoding:.utf8)?.trimmingCharacters(in:.whitespacesAndNewlines)
            DispatchQueue.main.async {
                guard !self.closing, self.process === process else { return }
                guard let value=address, let url=URL(string:value),
                      url.host=="127.0.0.1",url.scheme=="http",url.port != nil else {
                    self.fail("The local viewer did not provide a valid dashboard address.")
                    return
                }
                self.root = url
                if self.checking {
                    self.checkStage = "loading the dashboard in WebKit"
                    self.loadURL(url)
                } else if let pending = self.pendingLocalURL {
                    self.pendingLocalURL = nil
                    self.loadURL(pending)
                } else if self.openECGAfterLaunch, let address = URL(string: "#ecg", relativeTo: url)?.absoluteURL {
                    self.openECGAfterLaunch = false
                    self.loadURL(address)
                } else {
                    self.loadURL(url)
                }
            }
        }
    }

    private func updateChrome() {
        guard let window = window, web != nil else { return }
        if window.title.isEmpty { window.title = "BodyReadout" }
        let onDashboard = root.map { base in web.url?.absoluteString.hasPrefix(base.absoluteString) ?? true } ?? true
        if onDashboard {
            if let accessory = backAccessory, let index = window.titlebarAccessoryViewControllers.firstIndex(where: { $0 === accessory }) {
                window.removeTitlebarAccessoryViewController(at: index)
            }
        } else if backAccessory == nil {
            let button = NSButton(title: "Dashboard", target: self, action: #selector(dashboardHome(_:)))
            button.bezelStyle = .rounded
            button.controlSize = .small
            button.sizeToFit()
            let accessory = NSTitlebarAccessoryViewController()
            accessory.layoutAttribute = .right
            accessory.view = button
            accessory.view.frame = NSRect(x: 0, y: 0, width: button.frame.width, height: button.frame.height)
            window.addTitlebarAccessoryViewController(accessory)
            backAccessory = accessory
        }
    }

    private func closeAssistantSheet() {
        guard let sheet = assistantSheet else { return }
        if let host = window { host.endSheet(sheet) }
        sheet.contentView = nil
        sheet.orderOut(nil)
        assistantSheet = nil
    }

    @objc func assistants(_ sender: Any?) {
        if window == nil { dashboard(nil) }
        guard let host = window else { return }
        if assistantSheet != nil { host.makeKeyAndOrderFront(nil); return }
        let closeHandler: () -> Void = { [weak self] in
            DispatchQueue.main.async { self?.closeAssistantSheet() }
        }
        let sheet = NSWindow(contentRect: NSRect(x:0, y:0, width:620, height:690),
                             styleMask:[.titled, .closable], backing:.buffered, defer:false)
        sheet.title = "BodyReadout · AI Assistants"
        sheet.isReleasedWhenClosed = false
        sheet.sharingType = .none
        sheet.delegate = self
        sheet.contentView = NSHostingView(rootView: AssistantsView(onClose: closeHandler))
        assistantSheet = sheet
        host.makeKeyAndOrderFront(nil)
        NSApp.activate(ignoringOtherApps: true)
        host.beginSheet(sheet, completionHandler: nil)
    }

    @objc func moveHistory(_ sender:Any?) {
        let transfer = Process()
        transfer.executableURL = Bundle.main.bundleURL.appendingPathComponent("Contents/Helpers/BodyReadoutTransfer")
        do { try transfer.run() }
        catch { NSAlert(error: error).runModal() }
    }

    @objc func ecgResearch(_ sender:Any?) {
        if window == nil { openECGAfterLaunch = true; dashboard(nil); return }
        guard let base = root, let address = URL(string: "#ecg", relativeTo: base)?.absoluteURL else { return }
        if web.url?.absoluteString.hasPrefix(base.absoluteString) == true {
            web.evaluateJavaScript("location.hash = 'ecg'") { _, _ in }
        } else {
            loadURL(address)
        }
    }

    @objc func latest(_ sender:Any?) { dashboardHome(sender) }
    @objc func dashboardHome(_ sender:Any?) {
        if window == nil { dashboard(nil); return }
        if let url = root { loadURL(url) }
    }

    @objc func quickSwitch(_ sender:Any?) {
        web?.evaluateJavaScript("window.dispatchEvent(new Event('pulse-quick-switch'))") { _, _ in }
    }

    @objc func previous(_ sender:Any?) { stepNight(forward: false) }
    @objc func next(_ sender:Any?) { stepNight(forward: true) }

    private func stepNight(forward: Bool) {
        guard let web else { return }
        let onRoot = root.map { base in web.url?.absoluteString.hasPrefix(base.absoluteString) ?? false } ?? false
        guard onRoot else {
            if forward { web.goForward() } else { web.goBack() }
            return
        }
        let fn = forward ? "next" : "prev"
        web.evaluateJavaScript("window.PulseShortcuts && window.PulseShortcuts.\(fn) ? window.PulseShortcuts.\(fn)() : false") { result, _ in
            if (result as? Bool) != true {
                if forward { web.goForward() } else { web.goBack() }
            }
        }
    }

    @objc func reloadPage(_ sender:Any?) { web?.reload() }

    func handleMessage(_ message: WKScriptMessage) {
        guard message.name == "pulseApp", let body = message.body as? [String: Any],
              let action = body["action"] as? String else { return }
        switch action {
        case "assistants":
            assistants(nil)
        case "transfer":
            moveHistory(nil)
        case "dashboard":
            dashboardHome(nil)
        case "local":
            guard let path = body["path"] as? String, path.hasPrefix("/"), !path.hasPrefix("//"),
                  !path.contains("\n"), !path.contains(" "),
                  let port = body["port"] as? Int, port > 0, port < 65536,
                  let url = URL(string: "http://127.0.0.1:\(port)\(path)") else { return }
            openLocalURL(url)
        default:
            break
        }
    }

    func webView(_ webView:WKWebView, decidePolicyFor action:WKNavigationAction,
                 decisionHandler:@escaping (WKNavigationActionPolicy)->Void) {
        guard webView === web, let url = action.request.url else { decisionHandler(.cancel); return }
        if action.shouldPerformDownload {
            decisionHandler(.download)
            return
        }
        if url.scheme == "about" || url.scheme == "data" || url.scheme == "blob" {
            decisionHandler(.allow)
            return
        }
        if action.targetFrame == nil && (url.scheme == "http" || url.scheme == "https") {
            if url.host == "localhost" || url.host == "127.0.0.1" {
                webView.load(action.request)
            } else {
                NSWorkspace.shared.open(url)
            }
            decisionHandler(.cancel)
            return
        }
        if let base = root, url.absoluteString.hasPrefix(base.absoluteString) {
            decisionHandler(.allow)
            return
        }
        if url.scheme == "http" && (url.host == "localhost" || url.host == "127.0.0.1") {
            decisionHandler(.allow)
            return
        }
        if (url.scheme == "http" || url.scheme == "https") && action.navigationType == .linkActivated {
            NSWorkspace.shared.open(url)
        }
        decisionHandler(.cancel)
    }

    func webView(_ webView: WKWebView, navigationAction: WKNavigationAction, didBecome download: WKDownload) {
        download.delegate = self
        downloads.insert(download)
    }

    func webView(_ webView: WKWebView, navigationResponse: WKNavigationResponse, didBecome download: WKDownload) {
        download.delegate = self
        downloads.insert(download)
    }

    func download(_ download: WKDownload, decideDestinationUsing response: URLResponse,
                  suggestedFilename: String, completionHandler: @escaping (URL?) -> Void) {
        let directory = FileManager.default.urls(for: .downloadsDirectory, in: .userDomainMask).first
            ?? URL(fileURLWithPath: NSHomeDirectory(), isDirectory: true)
        let clean = (suggestedFilename as NSString).lastPathComponent
        let baseName = clean.isEmpty ? "bodyreadout-export.png" : clean
        let ext = (baseName as NSString).pathExtension
        let stem = (baseName as NSString).deletingPathExtension
        var destination = directory.appendingPathComponent(baseName)
        var counter = 1
        while FileManager.default.fileExists(atPath: destination.path) {
            let suffix = ext.isEmpty ? " \(counter)" : " \(counter).\(ext)"
            destination = directory.appendingPathComponent(stem + suffix)
            counter += 1
        }
        completionHandler(destination)
    }

    func downloadDidFinish(_ download: WKDownload) { downloads.remove(download) }

    func download(_ download: WKDownload, didFailWithError error: Error, resumeData: Data?) {
        downloads.remove(download)
    }

    func webView(_ webView:WKWebView, didFinish navigation:WKNavigation!) {
        hideSkeleton()
        updateChrome()
        guard checking else { return }
        checkStage = "verifying the dashboard content"
        let test = """
        document.querySelector('nav a[href="#ecg"]')!==null &&
        typeof PulseECG.analyze==='function' && typeof ECGView.open==='function' &&
        (document.querySelector('#graph path')!==null || !document.getElementById('empty').hidden) &&
        document.querySelector('nav a[aria-current]')!==null
        """
        webView.evaluateJavaScript(test) { ok,error in
            if (ok as? Bool) != true { self.fail("Dashboard rendering failed"); return }
            print("BodyReadout menu and Dashboard verified")
            NSApp.terminate(nil)
        }
    }

    func webView(_ webView:WKWebView, didFailProvisionalNavigation navigation:WKNavigation!, withError error:Error) {
        if webView === web && (error as NSError).code != NSURLErrorCancelled {
            hideSkeleton()
            fail("Unable to open the private dashboard. Reopen BodyReadout Dashboard.")
        }
    }

    private func fail(_ text:String) {
        guard !closing else { return }
        closing=true
        if checking {
            FileHandle.standardError.write(Data((text + "\n").utf8))
            exit(1)
        }
        let alert=NSAlert()
        alert.messageText="BodyReadout Dashboard"
        alert.informativeText=text
        alert.runModal()
        window?.close()
    }

    func windowWillClose(_ notification:Notification) {
        if let sheet = assistantSheet, notification.object as? NSWindow === sheet {
            if let host = window { host.endSheet(sheet) }
            sheet.contentView = nil
            assistantSheet = nil
        } else if notification.object as? NSWindow === assistantPanel {
            assistantPanel?.contentView = nil
            assistantPanel = nil
        } else if notification.object as? NSWindow === window {
            closing = true
            if let sheet = assistantSheet {
                window.endSheet(sheet)
                sheet.orderOut(nil)
                assistantSheet = nil
            }
            titleObservation?.invalidate()
            titleObservation = nil
            urlObservation?.invalidate()
            urlObservation = nil
            backAccessory = nil
            web.configuration.userContentController.removeScriptMessageHandler(forName: "pulseApp")
            web.navigationDelegate = nil
            input.fileHandleForWriting.closeFile()
            process.terminationHandler = nil
            root = nil
            web = nil
            skeleton = nil
            window = nil
        }
    }
}

private let windows = PulseWindow()

@_cdecl("installWindows") public func installWindows() { windows.install() }
@_cdecl("openDashboard") public func openDashboard() { windows.dashboard(nil) }
@_cdecl("openAssistants") public func openAssistants() { windows.assistants(nil) }
@_cdecl("openTransfer") public func openTransfer() { windows.moveHistory(nil) }
@_cdecl("openDashboardURL") public func openDashboardURL(_ cURL: UnsafePointer<CChar>?) {
    guard let cURL else { return }
    let text = String(cString: cURL)
    guard let url = URL(string: text) else { return }
    DispatchQueue.main.async { windows.openLocalURL(url) }
}
