// Whether macOS lets NewPipe onto the home network (System Settings > Privacy & Security > Local
// Network). Refused, every connection to the home media server or a phone fails as if nothing were
// there ("No route to host"), also those of the engine, which macOS counts as part of this app.

import Foundation
import Network

final class LocalNetwork {
    /// Called on the main queue when it was refused and isn't any more, or the other way round.
    var onChange: ((_ blocked: Bool) -> Void)?
    /// nil until macOS has said so once (no home network yet, or a macOS without this switch).
    private(set) var blocked: Bool?

    private var connection: NWConnection?
    private var asking: [(Bool?) -> Void] = []
    private var monitor: NWPathMonitor?
    private var next: DispatchWorkItem?

    /// Keeps an eye on it from now on: when the network changes, and while it is refused.
    func watch() {
        guard monitor == nil else { return }
        let m = NWPathMonitor()
        m.pathUpdateHandler = { [weak self] _ in self?.checkSoon(2) }
        m.start(queue: .main)
        monitor = m
    }

    /// Asks again, when anyone asked before (you may have been in System Settings).
    func checkAgain() {
        if monitor != nil { check() }
    }

    /// Asks macOS now. This opens a UDP "connection" to an address on the home network, which only
    /// makes macOS decide: nothing is sent. The first time ever, macOS asks you.
    func check(_ done: ((_ blocked: Bool?) -> Void)? = nil) {
        if let done = done { asking.append(done) }
        guard connection == nil else { return }
        guard let address = LocalNetwork.neighbour() else { finish(nil); return }
        let c = NWConnection(host: NWEndpoint.Host(address), port: 9, using: .udp)
        connection = c
        c.stateUpdateHandler = { [weak self, weak c] state in
            guard let self = self, let c = c, c === self.connection else { return }
            switch state {
            case .ready: self.finish(false)
            case .failed: self.finish(nil)
            default:
                // any other reason (the Wi-Fi just went, a VPN's kill switch) says nothing about it
                if c.currentPath?.unsatisfiedReason == .localNetworkDenied { self.finish(true) }
            }
        }
        c.start(queue: .main)
        DispatchQueue.main.asyncAfter(deadline: .now() + 3) { [weak self, weak c] in
            guard let self = self, let c = c, c === self.connection else { return }
            self.finish(nil)
        }
    }

    private func finish(_ found: Bool?) {
        connection?.stateUpdateHandler = nil
        connection?.cancel()
        connection = nil
        let before = blocked
        if let found = found { blocked = found }
        let waiting = asking
        asking = []
        waiting.forEach { $0(blocked) }
        if blocked != before && (blocked == true || before == true) { onChange?(blocked == true) }
        if blocked == true && monitor != nil { checkSoon(10) }
    }

    private func checkSoon(_ seconds: Double) {
        next?.cancel()
        let work = DispatchWorkItem { [weak self] in self?.check() }
        next = work
        DispatchQueue.main.asyncAfter(deadline: .now() + seconds, execute: work)
    }

    /// Another address on the network this Mac is on (Wi-Fi or a cable), or nil when it is on none.
    static func neighbour() -> String? {
        var list: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&list) == 0 else { return nil }
        defer { freeifaddrs(list) }
        var found: [(name: String, address: UInt32)] = []
        var at = list
        while let i = at {
            at = i.pointee.ifa_next
            let flags = Int32(bitPattern: i.pointee.ifa_flags)
            guard flags & IFF_UP != 0, flags & (IFF_LOOPBACK | IFF_POINTOPOINT) == 0,
                  let a = i.pointee.ifa_addr, a.pointee.sa_family == UInt8(AF_INET),
                  let m = i.pointee.ifa_netmask else { continue }
            let own = ipv4(a), mask = ipv4(m)
            if let n = neighbour(of: own, mask: mask) { found.append((String(cString: i.pointee.ifa_name), n)) }
        }
        // Wi-Fi and cables (en0, en1…) before what virtual machines make (bridge100…)
        let n = found.first { $0.name.hasPrefix("en") } ?? found.first
        return n.map { "\($0.address >> 24).\($0.address >> 16 & 255).\($0.address >> 8 & 255).\($0.address & 255)" }
    }

    /// The first address of a private network that isn't this Mac's own.
    static func neighbour(of own: UInt32, mask: UInt32) -> UInt32? {
        let home = own >> 24 == 10 || own >> 20 == 0xAC1 || own >> 16 == 0xC0A8
        guard home, ~mask >= 3 else { return nil }
        let first = (own & mask) + 1
        return first == own ? first + 1 : first
    }

    private static func ipv4(_ a: UnsafeMutablePointer<sockaddr>) -> UInt32 {
        return a.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { UInt32(bigEndian: $0.pointee.sin_addr.s_addr) }
    }
}
