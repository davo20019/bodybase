import AppKit
import AVFoundation
import CoreImage
import SwiftUI

private struct Assistant: Decodable, Identifiable {
    let id, state, snippet: String
    var name: String {
        ["codex":"Codex", "claude":"Claude Code", "desktop":"Claude Desktop",
         "chatgpt":"ChatGPT Desktop", "aidaemon":"AIDaemon"][id] ?? "Other MCP client"
    }
}

private struct Access: Decodable {
    var error, status, transport: String?
    var tools, writes, resources: Int?
    var trusted: Bool?
    var clients: [String]?
    var actions: [String]?
    var rows: [Assistant]?
    var actionSummary: String {
        var names = [String]()
        if actions?.contains("meal_agent") == true { names.append("meal photos, shared notes and nutrition estimates") }
        if actions?.contains("coach") == true { names.append("public workout messages") }
        return names.joined(separator: " and ")
    }
}

private final class Pairing: ObservableObject {
    @Published var access = Access()
    @Published var busy = false
    @Published var notice = ""
    @Published var address = ""
    @Published var fingerprint = ""
    @Published var code = ""

    func send(_ action: String, _ client: String = "") {
        guard !busy else { return }
        busy = true
        var fields = ["action": action, "client": client]
        if action == "address" { fields["address"] = address }
        if action == "pair" {
            fields["address"] = address
            fields["fingerprint"] = fingerprint
            fields["code"] = code
            code = ""
        }
        guard let data = try? JSONEncoder().encode(fields) else { busy = false; return }
        DispatchQueue.global(qos: .userInitiated).async {
            let worker = Process(), input = Pipe(), output = Pipe()
            worker.executableURL = Bundle.main.executableURL
            worker.arguments = ["--assistant-setup"]
            worker.standardInput = input
            worker.standardOutput = output
            worker.standardError = FileHandle.nullDevice
            let result: Access
            do {
                try worker.run()
                try input.fileHandleForWriting.write(contentsOf: data + Data([10]))
                try input.fileHandleForWriting.close()
                let response = output.fileHandleForReading.readDataToEndOfFile()
                worker.waitUntilExit()
                result = try JSONDecoder().decode(Access.self, from: response)
            } catch {
                try? input.fileHandleForWriting.close()
                result = Access(error: "Couldn’t run the local bridge. Reopen BodyReadout and try again.")
            }
            DispatchQueue.main.async {
                self.busy = false
                if let error = result.error { self.notice = error; return }
                self.access = result
                if action == "pair" || action == "forget" || action == "address" {
                    self.address = ""; self.fingerprint = ""
                }
                if action != "status" { self.notice = "" }
                if action == "connect" || action == "replace" {
                    self.notice = "Reopen your assistant or refresh its MCP servers to load this session."
                }
            }
        }
    }
}

// Camera frames are examined in memory. Only a BodyReadout invitation can fill the form.
private final class Scanner: NSObject, ObservableObject, AVCaptureVideoDataOutputSampleBufferDelegate {
    private let queue = DispatchQueue(label: "BodyReadout.camera")
    let session = AVCaptureSession()
    private let detector = CIDetector(ofType: CIDetectorTypeQRCode, context: nil, options: nil)
    @Published var scanning = false
    weak var pairing: Pairing?

    func start(_ pairing: Pairing) {
        self.pairing = pairing
        guard !scanning else { return }
        scanning = true
        AVCaptureDevice.requestAccess(for: .video) { [weak self] allowed in
            DispatchQueue.main.async {
                guard let self = self, self.scanning else { return }
                self.queue.async {
                    guard allowed, let camera = AVCaptureDevice.default(for: .video),
                          let input = try? AVCaptureDeviceInput(device: camera) else { return self.failed() }
                    if self.session.inputs.isEmpty {
                        let output = AVCaptureVideoDataOutput()
                        output.alwaysDiscardsLateVideoFrames = true
                        output.setSampleBufferDelegate(self, queue: self.queue)
                        guard self.session.canAddInput(input) else { return self.failed() }
                        self.session.addInput(input)
                        guard self.session.canAddOutput(output) else {
                            self.session.removeInput(input)
                            return self.failed()
                        }
                        self.session.addOutput(output)
                    }
                    self.session.startRunning()
                    if !self.session.isRunning { self.failed() }
                }
            }
        }
    }

    func stop() {
        scanning = false
        queue.async { self.session.stopRunning() }
    }

    private func failed() {
        DispatchQueue.main.async {
            self.stop()
            self.pairing?.notice = "Camera unavailable. Enter the details manually."
        }
    }

    func captureOutput(_ output: AVCaptureOutput, didOutput sampleBuffer: CMSampleBuffer, from connection: AVCaptureConnection) {
        guard let buffer = CMSampleBufferGetImageBuffer(sampleBuffer),
              let codes = detector?.features(in: CIImage(cvPixelBuffer: buffer)) as? [CIQRCodeFeature] else { return }
        for feature in codes {
            guard let text = feature.messageString, text.utf8.count < 128 else { continue }
            let parts = text.components(separatedBy: "\n")
            guard parts.count == 4, parts[0] == "bodyreadout-mcp-v1",
                  parts[2].count == 24, parts[3].count == 10 else { continue }
            DispatchQueue.main.async {
                guard self.scanning else { return }
                self.stop()
                self.pairing?.address = parts[1]
                self.pairing?.fingerprint = parts[2]
                self.pairing?.code = parts[3]
                self.pairing?.notice = ""
            }
            return
        }
    }
}

private final class CameraPreviewView: NSView {
    let previewLayer = AVCaptureVideoPreviewLayer()
    var onVisible: (() -> Void)?
    private var active = false

    override init(frame frameRect: NSRect) {
        super.init(frame: frameRect)
        wantsLayer = true
        layer?.backgroundColor = NSColor.black.cgColor
        layer?.cornerRadius = 12
        layer?.masksToBounds = true
        previewLayer.videoGravity = .resizeAspectFill
        previewLayer.backgroundColor = NSColor.black.cgColor
        layer?.addSublayer(previewLayer)
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

    override func layout() {
        super.layout()
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        previewLayer.frame = bounds
        CATransaction.commit()
    }

    override func viewWillDraw() {
        super.viewWillDraw()
        guard !active, window?.isVisible == true else { return }
        active = true
        onVisible?()
    }

    override func viewDidMoveToWindow() {
        super.viewDidMoveToWindow()
        if window == nil { active = false }
    }
}

private struct CameraPreview: NSViewRepresentable {
    let session: AVCaptureSession
    let onVisible: () -> Void

    func makeNSView(context: Context) -> CameraPreviewView {
        let view = CameraPreviewView(frame: .zero)
        view.previewLayer.session = session
        view.onVisible = onVisible
        return view
    }

    func updateNSView(_ nsView: CameraPreviewView, context: Context) {
        nsView.onVisible = onVisible
    }
}

struct AssistantsView: View {
    var onClose: (() -> Void)? = nil
    @StateObject private var pairing = Pairing()
    @StateObject private var scanner = Scanner()
    @State private var confirm: Assistant?
    @State private var manualExpanded = false
    @State private var allowInfo = false
    private var access: Access { pairing.access }
    private let mint = Color(red: 0.54, green: 0.94, blue: 0.82)
    private let amber = Color(red: 0.98, green: 0.72, blue: 0.34)
    private let timer = Timer.publish(every: 20, on: .main, in: .common).autoconnect()

    private var canPair: Bool {
        pairing.code.count == 10 && pairing.address.contains(":")
            && pairing.fingerprint.filter { $0 != " " }.count == 24
    }

    private func chip(_ text: String, _ color: Color) -> some View {
        Text(text)
            .font(.caption.weight(.semibold))
            .foregroundColor(color)
            .padding(.horizontal, 9).padding(.vertical, 4)
            .background(color.opacity(0.14), in: Capsule())
    }

    private var allowDetails: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("What this allows").font(.headline)
            if access.status == "paired" {
                Text("\(access.tools ?? 0) tools · \(access.resources ?? 0) resources · " +
                     (access.writes == 0 ? "read-only" : "\(access.writes ?? 0) write tools"))
                    .font(.callout).foregroundColor(.secondary)
                if !access.actionSummary.isEmpty {
                    Text("Extra actions · " + access.actionSummary).font(.callout)
                }
            }
            Text("Each enabled client uses the permissions approved on your phone and runs on its own AI provider.")
                .font(.callout).foregroundColor(.secondary)
            Text("Enabled assistants can send shared results to their provider.")
                .font(.callout).foregroundColor(amber)
            if access.trusted == true {
                Text("Permissions live in Sharing on your phone. Changes apply to all enabled clients; refresh each client to see new tools.")
                    .font(.callout).foregroundColor(.secondary)
            } else {
                Text("15-minute sessions end when you leave Sharing, tap Stop sharing, or reach 15 minutes. New sessions start with no clients enabled.")
                    .font(.callout).foregroundColor(.secondary)
            }
            Divider()
            Text("Phone setup: BodyReadout → Phone server → Sharing on the same private Wi-Fi, then scan the QR code.")
                .font(.callout).foregroundColor(.secondary)
        }.padding(16).frame(width: 360, alignment: .leading)
    }

    private var pair: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                Label("Pair phone", systemImage: "qrcode").font(.title3.bold())
                Spacer()
                Button(scanner.scanning ? "Stop camera" : "Scan QR") {
                    if scanner.scanning { scanner.stop() } else { scanner.start(pairing) }
                }.controlSize(.small)
            }
            CameraPreview(session: scanner.session, onVisible: { scanner.start(pairing) })
                .frame(height: 190)
                .overlay(alignment: .bottomTrailing) {
                    if pairing.code.count == 10 && !scanner.scanning {
                        chip("QR scanned", mint).padding(12)
                    } else if !scanner.scanning {
                        Label("Camera off", systemImage: "video.slash")
                            .font(.callout).foregroundColor(.secondary)
                            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .center)
                            .background(Color.black.opacity(0.72))
                    }
                }
                .clipShape(RoundedRectangle(cornerRadius: 12))
            DisclosureGroup("Enter manually", isExpanded: $manualExpanded) {
                VStack(spacing: 8) {
                    field("Address") { TextField("IP address and port", text: $pairing.address) }
                    field("Fingerprint") { TextField("24 characters", text: $pairing.fingerprint) }
                    field("One-time code") { SecureField("10 digits", text: $pairing.code) }
                }.textFieldStyle(.roundedBorder).font(.system(.body, design: .monospaced)).padding(.top, 8)
            }
            HStack {
                if pairing.code.count == 10 {
                    Label("Code ready", systemImage: "checkmark.circle.fill").font(.callout).foregroundColor(mint)
                } else if scanner.scanning {
                    Text("Point camera at phone QR").font(.callout).foregroundColor(.secondary)
                }
                Spacer()
                Button("Pair phone") { pairing.send("pair") }
                    .keyboardShortcut(.defaultAction)
                    .disabled(!canPair)
            }
        }.padding(20).background(Color.white.opacity(0.055), in: RoundedRectangle(cornerRadius: 16))
    }

    private func field<V: View>(_ label: String, @ViewBuilder input: () -> V) -> some View {
        HStack { Text(label).font(.body).frame(width: 110, alignment: .leading); input().accessibilityLabel(label) }
    }

    private func savePlugin(_ item: Assistant) {
        let save = NSSavePanel()
        save.nameFieldStringValue = "bodyreadout-phone.zip"
        save.message = "This plugin includes the app path on this Mac. Keep the file private. It contains no pairing credentials."
        guard save.runModal() == .OK, let url = save.url, let data = Data(base64Encoded: item.snippet) else { return }
        do {
            try data.write(to: url, options: .atomic)
            pairing.notice = "Choose Allow here. If your ChatGPT account supports plugin ZIPs, import this file in Plugins and use it on this Mac."
        } catch { pairing.notice = "Couldn’t save the plugin. Choose a different folder." }
    }

    private func row(_ item: Assistant) -> some View {
        let active = access.clients?.contains(item.id) == true
        let manual = item.state == "manual"
        let conflict = item.state == "conflict"
        let shortState = active ? "On" : conflict ? "Fix" : manual ? "Manual" :
            item.state == "marketplace" ? "Marketplace" :
            item.id == "chatgpt" ? (item.state == "ready" ? "Plugin on" : "Plugin") :
            item.state == "legacy" ? "Old bridge" : "Off"
        return HStack(spacing: 10) {
            VStack(alignment: .leading, spacing: 5) {
                Text(item.name).fontWeight(.semibold)
                HStack(spacing: 6) {
                    chip(shortState, active ? mint : conflict ? amber : Color.secondary)
                    if active {
                        chip(access.trusted == true ? "Trusted" : "15m", access.trusted == true ? mint : Color.secondary)
                    }
                }
            }
            Spacer()
            HStack(spacing: 8) {
                Image(systemName: (access.writes ?? 0) == 0 ? "lock.shield" : "lock.open")
                    .foregroundColor(.secondary)
                    .help((access.writes ?? 0) == 0 ? "Read-only tools" : "Can make changes")
                if access.actions?.contains("meal_agent") == true {
                    Image(systemName: "fork.knife").foregroundColor(.secondary).help("Meal & nutrition actions")
                }
                if access.actions?.contains("coach") == true {
                    Image(systemName: "figure.run").foregroundColor(.secondary).help("Workout coach actions")
                }
            }
            if item.id == "chatgpt" && manual {
                Button("Save plugin…") { savePlugin(item) }
            } else if manual || conflict {
                Button("Copy setup") {
                    NSPasteboard.general.clearContents()
                    NSPasteboard.general.setString(item.snippet, forType: .string)
                    pairing.notice = "Copied setup without credentials."
                }
            }
            if !conflict || active {
                Button(active ? "Disconnect" : manual ? "Allow" : "Connect") {
                    if active { pairing.send("disconnect", item.id) } else { confirm = item }
                }.disabled(!active && access.status != "paired")
            }
            if item.state == "ready" {
                Menu {
                    Button("Remove from client settings") { pairing.send("remove", item.id) }
                } label: { Image(systemName: "ellipsis") }.frame(width: 36).accessibilityLabel("Setup options")
            }
        }.padding(.vertical, 6).padding(.horizontal, 12)
            .background(Color.white.opacity(0.04), in: RoundedRectangle(cornerRadius: 10))
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 11) {
                HStack(spacing: 10) {
                    Label("AI Assistants", systemImage: "sparkles").font(.title.bold())
                    if access.status != nil && access.status != "unpaired" {
                        HStack(spacing: 6) {
                            chip(access.trusted == true ? "Trusted" : "15m Session", access.trusted == true ? mint : Color.secondary)
                            chip((access.writes ?? 0) == 0 ? "Read-only" : "Can write", (access.writes ?? 0) == 0 ? mint : amber)
                            chip(access.status == "paired" ? "On" : "Fix", access.status == "paired" ? mint : amber)
                        }
                    }
                    Spacer()
                    if pairing.busy { ProgressView().controlSize(.small) }
                    Button { pairing.send("check") } label: { Image(systemName: "arrow.clockwise") }
                        .buttonStyle(.borderless).help("Refresh").accessibilityLabel("Refresh")
                    Button { allowInfo.toggle() } label: {
                        Label("What this allows", systemImage: "info.circle").labelStyle(.titleAndIcon)
                    }
                    .font(.callout).buttonStyle(.borderless)
                    .popover(isPresented: $allowInfo, arrowEdge: .bottom) { allowDetails }
                    if let onClose { Button("Done", action: onClose).controlSize(.small) }
                }
                if access.status == "unpaired" {
                    pair
                } else if let status = access.status {
                    VStack(alignment: .leading, spacing: 12) {
                        HStack(spacing: 10) {
                            Text(status == "paired" ? "Phone linked" : "Phone unreachable")
                                .font(.headline).foregroundColor(status == "paired" ? mint : amber)
                            if status == "paired", let route = access.transport {
                                chip(route, Color.secondary)
                            }
                            Spacer()
                            Button(status == "paired" ? (access.trusted == true ? "Forget phone" : "End session") : "Pair again") {
                                pairing.send("forget")
                            }
                        }
                        if status != "paired" {
                            Text("Phone is not responding. Tap Pair again to reconnect, or update its Wi-Fi address below.")
                                .font(.callout).foregroundColor(.secondary)
                            DisclosureGroup("Change Wi-Fi address") {
                                HStack {
                                    TextField("Wi-Fi address and port", text: $pairing.address)
                                    Button("Update") { pairing.send("address") }.disabled(!pairing.address.contains(":"))
                                }.textFieldStyle(.roundedBorder).padding(.top, 6)
                            }.font(.callout)
                        }
                    }
                    .padding(12).background(Color.white.opacity(0.045), in: RoundedRectangle(cornerRadius: 12))
                }
                if !pairing.notice.isEmpty {
                    Label(pairing.notice, systemImage: "info.circle").font(.callout).foregroundColor(amber)
                }
                if access.rows != nil && access.status != "unpaired" {
                    HStack {
                        Text("Clients").font(.title3.bold())
                        Spacer()
                        Text("Enable per client").font(.caption).foregroundColor(.secondary)
                    }
                    VStack(spacing: 6) {
                        ForEach(access.rows ?? []) { item in
                            row(item)
                        }
                    }
                }
            }.lineSpacing(2).controlSize(.regular).padding(18).frame(maxWidth: .infinity, alignment: .leading)
        }.background(Color(red: 0.04, green: 0.08, blue: 0.13)).disabled(pairing.busy)
        .onAppear { pairing.send("status") }
        .onDisappear { scanner.stop() }
        .onReceive(timer) { _ in if access.status == "paired" || access.trusted == true { pairing.send("status") } }
        .onReceive(pairing.$notice) { text in
            if text.contains("Camera unavailable") { manualExpanded = true }
        }
        .alert(item: $confirm) { item in
            let legacy = item.state == "legacy"
            let detail = item.id == "chatgpt" && item.state == "available" ?
                "Install the local BodyReadout plugin for ChatGPT Desktop on this Mac?" : legacy ? "Replace the earlier command-line bridge in Codex settings?" :
                item.state == "available" ? "Add BodyReadout to this assistant’s settings on your Mac?" : (access.trusted == true ? "Allow the permissions selected on your phone?" : "Allow access for this session?")
            let extra = access.actionSummary.isEmpty ? "" : " Includes " + access.actionSummary + "."
            return Alert(title: Text("Connect \(item.name)?"),
                         message: Text(detail + extra + (access.trusted == true ? " Access lasts until you disconnect or revoke it." : "") + " This assistant can send shared data to its provider."),
                         primaryButton: .default(Text("Connect")) { pairing.send(legacy ? "replace" : "connect", item.id) },
                         secondaryButton: .cancel())
        }
    }
}

func assistantWindow() -> NSWindow {
    let window = NSWindow(contentRect: NSRect(x:0, y:0, width:660, height:700),
                          styleMask:[.titled, .closable, .resizable, .miniaturizable], backing:.buffered, defer:false)
    window.title = "BodyReadout · AI Assistants"
    window.isReleasedWhenClosed = false
    window.sharingType = .none
    window.minSize = NSSize(width: 560, height: 480)
    window.contentView = NSHostingView(rootView: AssistantsView())
    window.center()
    return window
}
