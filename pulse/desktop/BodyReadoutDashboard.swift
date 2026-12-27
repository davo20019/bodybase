import AppKit
import WebKit

final class PulseWindow: NSObject, NSApplicationDelegate, WKNavigationDelegate {
    private var window: NSWindow!
    private var web: WKWebView!
    private let process = Process()
    private let input = Pipe()
    private let output = Pipe()
    private var root: URL?
    private var closing = false
    private let checking = CommandLine.arguments.contains("--check")

    func applicationDidFinishLaunching(_ notification: Notification) {
        NSApp.appearance = NSAppearance(named: .darkAqua)
        let menu = NSMenu()
        for (title, actions) in [
            ("BodyReadout Dashboard", [("Quit BodyReadout Dashboard", "terminate:", "q")]),
            ("Edit", [("Undo","undo:","z"),("Cut","cut:","x"),("Copy","copy:","c"),
                      ("Paste","paste:","v"),("Select All","selectAll:","a")]),
            ("View", [("Latest night","latest:","1"),("ECG research","ecgResearch:","2"),("Back","previous:","["),
                      ("Forward","next:","]"),("Refresh","reloadPage:","r")]),
            ("Window", [("Minimize","performMiniaturize:","m"),("Close","performClose:","w")])
        ] {
            let submenu = NSMenu(title: title)
            menu.addItem(withTitle: title, action: nil, keyEquivalent: "").submenu = submenu
            for (label, selector, key) in actions {
                let item = submenu.addItem(withTitle: label, action: NSSelectorFromString(selector), keyEquivalent: key)
                if title == "View" { item.target = self }
            }
        }
        NSApp.mainMenu = menu
        let frame = NSScreen.main?.visibleFrame ?? NSRect(x:0, y:0, width:1400, height:900)
        window = NSWindow(contentRect: NSRect(x:0,y:0,width:min(1430,frame.width*0.92),height:min(1050,frame.height*0.90)),
                          styleMask:[.titled,.resizable,.closable,.miniaturizable], backing:.buffered, defer:false)
        window.title = "BodyReadout Dashboard"
        window.isReleasedWhenClosed = false
        window.minSize = NSSize(width:720, height:510)
        window.center()
        if !checking { window.setFrameAutosaveName("BodyReadoutDashboard") }
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .nonPersistent()
        config.mediaTypesRequiringUserActionForPlayback = []
        web = WKWebView(frame:window.contentView!.bounds, configuration:config)
        web.navigationDelegate = self
        web.allowsBackForwardNavigationGestures = true
        web.underPageBackgroundColor = NSColor(red:0.035,green:0.071,blue:0.118,alpha:1)
        window.contentView = web
        if !checking {
            window.makeKeyAndOrderFront(nil)
            NSApp.activate(ignoringOtherApps:true)
        }
        guard let project = Bundle.main.object(forInfoDictionaryKey:"PulseProject") as? String else {
            return fail("The project path is missing. Rebuild the BodyReadout Dashboard app.")
        }
        let folder = URL(fileURLWithPath:project, isDirectory:true)
        process.currentDirectoryURL = folder
        process.executableURL = folder.appendingPathComponent("../.venv/bin/python")
        process.arguments = ["-B","review.py","--desktop"]
        process.standardInput = input
        process.standardOutput = output
        process.terminationHandler = { _ in
            DispatchQueue.main.async {
                if !self.closing { self.fail("The local viewer stopped. Reopen BodyReadout Dashboard or check the project folder.") }
            }
        }
        do { try process.run() }
        catch { return fail("Unable to start the local viewer. Check the project and Python environment.") }
        DispatchQueue.global().async {
            let data = self.output.fileHandleForReading.availableData
            let address = String(data:data,encoding:.utf8)?.trimmingCharacters(in:.whitespacesAndNewlines)
            DispatchQueue.main.async {
                guard !self.closing, let value=address, let url=URL(string:value),
                      url.host=="127.0.0.1",url.scheme=="http",url.port != nil else { return }
                self.root=url
                if CommandLine.arguments.contains("--ecg") { self.ecgResearch(self) }
                else { self.web.load(URLRequest(url:url)) }
            }
        }
    }
    @objc func ecgResearch(_ sender:Any?) {
        if let base=root, let address=URL(string:"#ecg",relativeTo:base)?.absoluteURL {
            web.load(URLRequest(url:address))
        }
    }
    @objc func latest(_ sender:Any?) { if let url=root { web.load(URLRequest(url:url)) } }
    @objc func previous(_ sender:Any?) { web.goBack() }
    @objc func next(_ sender:Any?) { web.goForward() }
    @objc func reloadPage(_ sender:Any?) { web.reload() }
    func webView(_ webView:WKWebView, decidePolicyFor action:WKNavigationAction,
                 decisionHandler:@escaping (WKNavigationActionPolicy)->Void) {
        guard let root=root, let url=action.request.url, url.absoluteString.hasPrefix(root.absoluteString)
        else { decisionHandler(.cancel); return }
        decisionHandler(.allow)
    }
    func webView(_ webView:WKWebView, didFinish navigation:WKNavigation!) {
        guard checking else { return }
        let test = """
        document.querySelector('nav a[href="#ecg"]')!==null &&
        typeof PulseECG.analyze==='function' && typeof ECGView.open==='function' &&
        (document.querySelector('#graph path')!==null || !document.getElementById('empty').hidden) &&
        document.querySelector('nav a[aria-current]')!==null
        """
        webView.evaluateJavaScript(test) { ok,error in
            if (ok as? Bool) != true { self.fail("Dashboard rendering failed"); return }
            print("BodyReadout Dashboard window verified")
            NSApp.terminate(nil)
        }
    }
    func webView(_ webView:WKWebView, didFailProvisionalNavigation navigation:WKNavigation!, withError error:Error) {
        if (error as NSError).code != NSURLErrorCancelled {fail("Unable to open the private dashboard. Reopen BodyReadout Dashboard.")}
    }
    private func fail(_ text:String) {
        guard !closing else { return }
        closing=true
        if checking { print(text); exit(1) }
        let alert=NSAlert()
        alert.messageText="BodyReadout Dashboard"
        alert.informativeText=text
        alert.runModal()
        NSApp.terminate(nil)
    }
    func applicationShouldTerminateAfterLastWindowClosed(_ sender:NSApplication)->Bool { true }
    func applicationWillTerminate(_ notification:Notification) {
        closing=true
        input.fileHandleForWriting.closeFile()
    }
}

let app=NSApplication.shared
let delegate=PulseWindow()
app.delegate=delegate
app.setActivationPolicy(CommandLine.arguments.contains("--check") ? .accessory : .regular)
app.run()
