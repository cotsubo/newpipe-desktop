// Checks mac/NewPipe/LocalNetwork.swift: which address it asks macOS about, and that macOS answers.
// Whether the answer is "allowed" or "refused" is up to the Mac it runs on; pass the one expected.
// Run: swiftc -o /tmp/lan mac/NewPipe/LocalNetwork.swift mac/test/main.swift && /tmp/lan [allowed|refused]

import Foundation

var failed = 0
func check(_ what: String, _ ok: Bool) {
    print(ok ? "ok    " : "FAILED", what)
    if !ok { failed += 1 }
}
func neighbour(_ own: UInt32, _ mask: UInt32) -> UInt32? { return LocalNetwork.neighbour(of: own, mask: mask) }

check("192.168.0.204/24: the first address", neighbour(0xC0A800CC, 0xFFFFFF00) == 0xC0A80001)
check("192.168.0.1/24, this Mac's own: the next", neighbour(0xC0A80001, 0xFFFFFF00) == 0xC0A80002)
check("172.20.10.5/28, a phone's hotspot", neighbour(0xAC140A05, 0xFFFFFFF0) == 0xAC140A01)
check("10.99.226.97/24", neighbour(0x0A63E261, 0xFFFFFF00) == 0x0A63E201)
check("8.8.8.8/24, not a home network: none", neighbour(0x08080808, 0xFFFFFF00) == nil)
check("100.76.142.67/24, Tailscale's: none", neighbour(0x644C8E43, 0xFFFFFF00) == nil)
check("192.168.0.204/32, nobody else there: none", neighbour(0xC0A800CC, 0xFFFFFFFF) == nil)

let expected = CommandLine.arguments.dropFirst().first
let network = LocalNetwork()
let started = Date()
var told: [Bool] = []
network.onChange = { told.append($0) }
print("asking macOS about", LocalNetwork.neighbour() ?? "nothing (no home network here)")
network.check { blocked in
    let word = blocked.map { $0 ? "refused" : "allowed" } ?? "unknown"
    print("macOS says:", word, String(format: "(%.2f s)", Date().timeIntervalSince(started)))
    if let expected = expected { check("it says \(expected)", word == expected) }
    DispatchQueue.main.async {
        check("the window is told of a refusal, not of a yes that was always there", told == (blocked == true ? [true] : []))
        exit(failed == 0 ? 0 : 1)
    }
}
dispatchMain()
