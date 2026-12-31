// One local socket pair per request. Only encrypted TLS records pass through here.
import Foundation
import CoreBluetooth
import Darwin

final class Radio: NSObject, CBCentralManagerDelegate, CBPeripheralDelegate, StreamDelegate {
    let prefix = "3FB41C2B-D9AD-44F3-A406-E355B030CA"
    var central: CBCentralManager!
    var peer: CBPeripheral?
    var psm: CBL2CAPPSM = 0
    var link: CBL2CAPChannel?
    var pending = Data()
    let input = DispatchSource.makeReadSource(fileDescriptor: STDIN_FILENO, queue: .main)

    func start() {
        central = CBCentralManager(delegate: self, queue: .main,
                                   options: [CBCentralManagerOptionShowPowerAlertKey: false])
        DispatchQueue.main.asyncAfter(deadline: .now() + 5.5) { if self.link == nil { exit(1) } }
        DispatchQueue.main.asyncAfter(deadline: .now() + 75) { exit(1) }
    }
    func centralManagerDidUpdateState(_ manager: CBCentralManager) {
        if manager.state == .unknown || manager.state == .resetting { return }
        guard manager.state == .poweredOn else { exit(1) }
        manager.scanForPeripherals(withServices: nil, options: nil)
    }
    func centralManager(_ manager: CBCentralManager, didDiscover peripheral: CBPeripheral,
                        advertisementData: [String: Any], rssi: NSNumber) {
        guard peer == nil, let ids = advertisementData[CBAdvertisementDataServiceUUIDsKey] as? [CBUUID],
              let id = ids.first(where: { $0.uuidString.hasPrefix(prefix) }),
              let port = UInt16(id.uuidString.suffix(2), radix: 16), (128...255).contains(port) else { return }
        psm = port
        peer = peripheral
        manager.stopScan()
        peripheral.delegate = self
        manager.connect(peripheral, options: nil)
    }
    func centralManager(_ manager: CBCentralManager, didConnect peripheral: CBPeripheral) {
        peripheral.openL2CAPChannel(psm)
    }
    func centralManager(_ manager: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
        exit(1)
    }
    func centralManager(_ manager: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?) {
        if link == nil { exit(1) }
        // Allow queued response bytes to drain before closing the pipe.
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.25) { exit(0) }
    }
    func peripheral(_ peripheral: CBPeripheral, didOpen channel: CBL2CAPChannel?, error: Error?) {
        guard let channel = channel, error == nil, let rx = channel.inputStream, let tx = channel.outputStream else { exit(1) }
        link = channel
        for stream in [rx as Stream, tx as Stream] {
            stream.delegate = self
            stream.schedule(in: .main, forMode: .default)
            stream.open()
        }
        input.setEventHandler { [weak self] in
            guard let self = self else { return }
            var buffer = [UInt8](repeating: 0, count: 8192)
            let n = Darwin.read(STDIN_FILENO, &buffer, buffer.count)
            guard n > 0, self.pending.count + n <= 131072 else { exit(0) }
            self.pending.append(contentsOf: buffer.prefix(n))
            self.flush()
        }
        input.resume()
    }
    func flush() {
        guard let out = link?.outputStream else { return }
        while !pending.isEmpty && out.hasSpaceAvailable {
            let n = pending.withUnsafeBytes { buf in
                out.write(buf.bindMemory(to: UInt8.self).baseAddress!, maxLength: min(512, buf.count))
            }
            if n < 0 { exit(1) }
            if n == 0 { break }
            pending.removeFirst(n)
        }
    }
    func stream(_ stream: Stream, handle event: Stream.Event) {
        if event.contains(.hasSpaceAvailable) { flush() }
        if event.contains(.hasBytesAvailable), let rx = stream as? InputStream {
            var buffer = [UInt8](repeating: 0, count: 8192)
            while rx.hasBytesAvailable {
                let n = rx.read(&buffer, maxLength: buffer.count)
                if n < 0 { exit(1) }
                if n == 0 { break }
                do { try FileHandle.standardOutput.write(contentsOf: Data(buffer.prefix(n))) }
                catch { exit(1) }
            }
        }
        if event.contains(.errorOccurred) || event.contains(.endEncountered) { exit(0) }
    }
}
let radio = Radio()
radio.start()
RunLoop.main.run()
