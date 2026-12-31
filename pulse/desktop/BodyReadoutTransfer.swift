import AppKit
import SwiftUI

// The pipe is private to this window. Passphrases and codes never appear in process arguments.
final class Transfer: ObservableObject {
    struct Event: Decodable {
        let stage: String
        var message: String?
        var image: Data?
        var code: String?
    }

    @Published var event = Event(stage: "loading")
    private let worker = Process()
    private let input = Pipe()
    private let output = Pipe()
    private var activity: NSObjectProtocol?

    func start() {
        worker.executableURL = URL(fileURLWithPath: CommandLine.arguments[0])
            .deletingLastPathComponent().deletingLastPathComponent().appendingPathComponent("MacOS/BodyReadout")
        worker.arguments = ["--transfer-worker"]
        worker.standardInput = input
        worker.standardOutput = output
        worker.standardError = FileHandle.nullDevice
        do { try worker.run() } catch { return failed() }
        DispatchQueue.global().async {
            var buffer = Data()
            while true {
                let chunk = self.output.fileHandleForReading.availableData
                if chunk.isEmpty { break }
                buffer.append(chunk)
                while let end = buffer.firstIndex(of: 10) {
                    guard let next = try? JSONDecoder().decode(Event.self, from: buffer[..<end]) else {
                        DispatchQueue.main.async { self.failed() }
                        return
                    }
                    buffer.removeSubrange(...end)
                    DispatchQueue.main.async {
                        self.event = next
                        if ["done", "error"].contains(next.stage) { self.stop() }
                    }
                }
            }
            DispatchQueue.main.async {
                if !["done", "error"].contains(self.event.stage) { self.failed() }
            }
        }
    }

    func send(_ action: String, password: String = "") {
        do {
            if action == "prepare" {
                activity = ProcessInfo.processInfo.beginActivity(options: [.idleSystemSleepDisabled, .userInitiated],
                                                                 reason: "Moving BodyReadout history")
                event = Event(stage: "preparing")
            }
            let data = try JSONEncoder().encode(["action": action, "password": password])
            try input.fileHandleForWriting.write(contentsOf: data + Data([10]))
        } catch { failed() }
    }

    private func failed() {
        stop()
        event = Event(stage: "error", message: "Couldn’t start the transfer. Check the BodyReadout installation and reopen this window.")
    }

    func stop() {
        try? input.fileHandleForWriting.close()
        if let activity = activity {
            ProcessInfo.processInfo.endActivity(activity)
            self.activity = nil
        }
    }
}

struct TransferView: View {
    @ObservedObject var transfer: Transfer
    @State private var password = ""
    @State private var repeatPassword = ""
    @State private var lastStep = 0
    @State private var secondsLeft = 120
    @State private var lastCode: String? = nil
    @State private var updatedAt = Date()
    @State private var lastSignature = ""
    private let mint = Color(red: 0.54, green: 0.92, blue: 0.81)
    private let amber = Color(red: 0.98, green: 0.72, blue: 0.34)
    private let tick = Timer.publish(every: 1, on: .main, in: .common).autoconnect()
    private var stage: String { transfer.event.stage }
    private var longEnough: Bool { password.unicodeScalars.count >= 12 }
    private var matches: Bool { !password.isEmpty && password.utf8.elementsEqual(repeatPassword.utf8) }
    private var valid: Bool { longEnough && matches }

    private var stepMap: Int {
        switch stage {
        case "scan", "expired": return 1
        case "import": return 2
        case "verify": return 3
        case "done": return 4
        case "ready", "resume", "loading", "preparing": return 0
        default: return -1
        }
    }

    private var activeStep: Int { stepMap >= 0 ? stepMap : lastStep }

    private var countdownText: String {
        String(format: "%d:%02d", max(0, secondsLeft) / 60, max(0, secondsLeft) % 60)
    }

    private var rail: some View {
        let labels = ["Prepare", "Pair", "Import", "Verify", "Done"]
        return HStack(spacing: 10) {
            ForEach(0..<5, id: \.self) { index in
                let done = index < activeStep || stage == "done"
                VStack(alignment: .leading, spacing: 6) {
                    Capsule()
                        .fill(index <= activeStep ? mint : Color.white.opacity(0.14))
                        .frame(height: 4)
                    HStack(spacing: 4) {
                        if done { Image(systemName: "checkmark.circle.fill").font(.caption2).foregroundColor(mint) }
                        Text(labels[index])
                            .font(.caption.weight(index == activeStep ? .semibold : .regular))
                            .foregroundColor(index == activeStep ? .white : done ? mint : .secondary)
                    }
                }.frame(maxWidth: .infinity, alignment: .leading)
            }
        }
    }

    private func heading(_ text: String) -> some View {
        Text(text).font(.system(size: 25, weight: .bold))
    }

    private func action(_ title: String, _ run: @escaping () -> Void) -> some View {
        Button(action: run) {
            Text(title).font(.system(size: 15, weight: .semibold)).foregroundColor(Color.black)
                .padding(.horizontal, 22).frame(height: 42).background(Capsule().fill(mint))
        }.buttonStyle(.plain)
    }

    private func check(_ label: String, state: Int) -> some View {
        HStack(spacing: 10) {
            if state == 2 {
                Image(systemName: "checkmark.circle.fill").foregroundColor(mint)
            } else if state == 1 {
                ProgressView().controlSize(.small)
            } else {
                Image(systemName: "circle").foregroundColor(.secondary)
            }
            Text(label).font(.callout).foregroundColor(state == 0 ? .secondary : .primary)
        }
    }

    private var card: some View {
        VStack(alignment: .leading, spacing: 16) {
            switch stage {
            case "ready", "resume":
                HStack(spacing: 8) {
                    Image(systemName: "wifi").foregroundColor(mint)
                    Text("Same private Wi-Fi").font(.callout).foregroundColor(.secondary)
                }
                if stage == "ready" {
                    SecureField("Migration passphrase", text: $password).textFieldStyle(.roundedBorder)
                    SecureField("Repeat passphrase", text: $repeatPassword).textFieldStyle(.roundedBorder)
                    HStack(spacing: 20) {
                        Label("12+ characters", systemImage: longEnough ? "checkmark.circle.fill" : "circle")
                            .foregroundColor(longEnough ? mint : .secondary)
                        Label("Match", systemImage: matches ? "checkmark.circle.fill" : "circle")
                            .foregroundColor(matches ? mint : .secondary)
                    }.font(.callout)
                }
                Label("Starting stops recording on this Mac.", systemImage: "exclamationmark.triangle.fill")
                    .font(.callout).foregroundColor(amber)
                action(stage == "ready" ? "Prepare transfer" : "Resume transfer") {
                    transfer.send("prepare", password: password)
                    password = ""
                    repeatPassword = ""
                }.disabled(stage == "ready" && !valid).opacity(stage == "ready" && !valid ? 0.45 : 1)
            case "loading", "preparing":
                heading(stage == "loading" ? "Checking Mac…" : "Encrypting history…")
                ProgressView().progressViewStyle(.linear).tint(mint)
                Text(stage == "loading" ? "Starting secure channel" : "Keep this window open")
                    .font(.callout).foregroundColor(.secondary)
            case "scan":
                HStack(alignment: .center, spacing: 24) {
                    if let data = transfer.event.image, let image = NSImage(data: data) {
                        Image(nsImage: image).interpolation(.none).resizable()
                            .frame(width: 232, height: 232)
                            .background(Color.white)
                            .cornerRadius(10)
                            .accessibilityLabel("Pairing QR code")
                    }
                    VStack(alignment: .leading, spacing: 12) {
                        Text("Expires in").font(.caption).foregroundColor(.secondary)
                        Text(countdownText)
                            .font(.system(size: 34, weight: .bold, design: .monospaced))
                            .foregroundColor(secondsLeft < 20 ? amber : .white)
                        ProgressView(value: Double(max(0, secondsLeft)), total: 120)
                            .progressViewStyle(.linear).tint(secondsLeft < 20 ? amber : mint)
                            .frame(width: 180)
                        Text("Code").font(.caption).foregroundColor(.secondary).padding(.top, 4)
                        Text(transfer.event.code ?? "")
                            .font(.system(size: 22, weight: .semibold, design: .monospaced))
                            .foregroundColor(.secondary)
                        Button("New code") { transfer.send("renew") }.controlSize(.small)
                    }
                }
            case "expired":
                heading("Code expired")
                Text("Your encrypted copy is ready.")
                    .font(.callout).foregroundColor(.secondary)
                action("Get new code") { transfer.send("renew") }
            case "import":
                heading("Importing on phone")
                VStack(alignment: .leading, spacing: 12) {
                    check("Archive ready", state: 2)
                    check("Phone connected", state: 2)
                    check("Importing history", state: 1)
                    check("Verify on phone", state: 0)
                }
                Text("Tap Import on your phone and enter your passphrase.")
                    .font(.callout).foregroundColor(.secondary)
            case "verify":
                heading("Verify on phone")
                VStack(alignment: .leading, spacing: 12) {
                    check("Archive received", state: 2)
                    check("History visible in phone Dashboard", state: 0)
                    check("Computer link disconnected", state: 0)
                }
                Text("Phone server → Manage computer link → Disconnect")
                    .font(.callout).foregroundColor(mint)
                action("Finish") { transfer.send("finish") }
            case "done":
                HStack(spacing: 10) {
                    Image(systemName: "checkmark.seal.fill").font(.title).foregroundColor(mint)
                    heading("Transfer complete")
                }
                VStack(alignment: .leading, spacing: 8) {
                    Label("Originals kept on this Mac", systemImage: "checkmark.circle").font(.callout)
                    Label("Re-pair workout gear that only knew this Mac", systemImage: "checkmark.circle").font(.callout)
                    Text("If your watch says Sending to computer: on phone open Phone server → Watch → Receive watch data, and choose Switch to phone on the watch.")
                        .font(.callout).foregroundColor(.secondary).fixedSize(horizontal: false, vertical: true)
                }
                action("Done") { NSApp.terminate(nil) }
            default:
                HStack(spacing: 10) {
                    Image(systemName: "exclamationmark.triangle.fill").font(.title2).foregroundColor(amber)
                    heading(stage == "retry" ? "Paused" : "Transfer stopped")
                }
                Text(transfer.event.message ?? "Reopen this window to try again.")
                    .font(.callout).foregroundColor(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                if stage == "retry" { action("Retry") { transfer.send("retry") } }
                else { action("Close") { NSApp.terminate(nil) } }
            }
        }.frame(maxWidth: .infinity, alignment: .leading)
            .padding(22).background(Color.white.opacity(0.045), in: RoundedRectangle(cornerRadius: 16))
    }

    private var details: some View {
        DisclosureGroup("Details") {
            VStack(alignment: .leading, spacing: 6) {
                Text("What moves: health, sleep, meal and workout history into an empty phone library.")
                Text("What stays: original history and dashboard files on this Mac. Keep your passphrase safe.")
                Text("Starting quits the Mac tracker and dashboard and stops receiving watch data here, even if you close this window.")
                Text("Finish recordings and uploads on phone and watch before starting.")
            }.font(.caption).foregroundColor(.secondary).padding(.top, 6)
        }.font(.callout)
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                HStack {
                    Label("BODYREADOUT / PHONE", systemImage: "iphone")
                        .font(.caption.weight(.bold)).foregroundColor(mint)
                    Spacer()
                    Text(updatedAt, style: .time).font(.caption2).foregroundColor(.secondary)
                }
                rail
                card
                details
            }
            .font(.system(size: 15)).lineSpacing(2)
            .padding(26).frame(maxWidth: .infinity, alignment: .leading)
        }
        .background(Color(red: 0.035, green: 0.071, blue: 0.118))
        .onReceive(tick) { _ in
            let code = transfer.event.code
            if code != lastCode {
                lastCode = code
                if code != nil { secondsLeft = 120 }
            } else if stage == "scan" && secondsLeft > 0 {
                secondsLeft -= 1
            }
            if stepMap >= 0 { lastStep = stepMap }
            let signature = "\(stage)|\(transfer.event.message ?? "")"
            if signature != lastSignature { lastSignature = signature; updatedAt = Date() }
        }
    }
}

final class TransferWindow: NSObject, NSApplicationDelegate {
    private var window: NSWindow!
    private let transfer = Transfer()
    func applicationDidFinishLaunching(_ notification: Notification) {
        let menu = NSMenu()
        for (title, actions) in [("BodyReadout Transfer", [("Quit", "terminate:", "q")]),
                                 ("Edit", [("Paste","paste:","v"), ("Select All","selectAll:","a")])] {
            let submenu = NSMenu(title: title)
            menu.addItem(withTitle: title, action: nil, keyEquivalent: "").submenu = submenu
            for (name, selector, key) in actions {
                submenu.addItem(withTitle: name, action: NSSelectorFromString(selector), keyEquivalent: key)
            }
        }
        NSApp.mainMenu = menu
        window = NSWindow(contentRect: NSRect(x:0,y:0,width:660,height:640),
                          styleMask:[.titled,.closable,.miniaturizable],backing:.buffered,defer:false)
        window.title = "BodyReadout Transfer"
        window.appearance = NSAppearance(named: .darkAqua)
        window.isReleasedWhenClosed = false
        window.sharingType = .none
        window.contentView = NSHostingView(rootView: TransferView(transfer: transfer))
        window.center()
        window.makeKeyAndOrderFront(nil)
        NSApp.activate(ignoringOtherApps: true)
        transfer.start()
    }
    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool { true }
    func applicationWillTerminate(_ notification: Notification) { transfer.stop() }
}

let app = NSApplication.shared
let delegate = TransferWindow()
app.delegate = delegate
app.setActivationPolicy(.regular)
app.run()
