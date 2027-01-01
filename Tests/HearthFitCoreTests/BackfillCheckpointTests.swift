import Foundation
import Testing
@testable import HearthFitCore

// Delivery, receipt loss and termination around the atomic checkpoint can occur
// in different orders across date windows. Keep the durable model independent.
@Test func interruptedLaneCheckpointsMatchDurableModel() throws {
    let windows: [BackfillLane.Window] = [.recent, .year, .previous, .archive]
    for seed in 1...32 {
        var state = UInt64(seed)
        func draw() -> Int {
            state = state &* 6364136223846793005 &+ 1442695040888963407
            return Int(state >> 32)
        }
        var ledger = HistoryLedger(pivot: Date(timeIntervalSince1970: 1_700_000_000), bound: nil)
        var disk = try JSONEncoder().encode(ledger)
        var acknowledged = [Int](repeating: 0, count: windows.count)
        for _ in 0..<64 {
            let i = draw() % windows.count
            var page = ledger.cursor(windows[i])
            if page.history == nil { page.history = HistoryProgress(total: 0) }
            let fault = draw() % 4
            if fault != 0 { // Received the authenticated reply.
                page.acknowledge(anchor: Data([UInt8(acknowledged[i] + 1)]), count: 2000, kind: .heartRate)
                ledger.commit(page, for: windows[i])
                if fault != 1 { // Survived through the atomic replacement.
                    disk = try JSONEncoder().encode(ledger)
                    acknowledged[i] += 1
                }
            }
            ledger = try JSONDecoder().decode(HistoryLedger.self, from: disk)
            for (j, window) in windows.enumerated() {
                let expected = acknowledged[j] == 0 ? nil : Data([UInt8(acknowledged[j])])
                #expect(ledger.cursor(window).anchor == expected)
            }
            #expect((ledger.progress(for: .heartRate)?.completed ?? 0) == acknowledged.reduce(0, +) * 2000)
            #expect(ledger.progress(for: .heartRate)?.finished != true)
        }
    }
}
