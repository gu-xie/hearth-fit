import Foundation
import Testing
@testable import HearthFitCore

@Test func recentBeforeArchiveAndRawLast() {
    let phases = BackfillLane.phases([.heartRate, .stepCount, .workout, .sleepAnalysis, .restingHeartRate])
    #expect(phases.map(\.0) == [.recent, .history, .samples, .samples])
    #expect(phases[0].1.map(\.kind) == [.workout, .sleepAnalysis, .restingHeartRate])
    #expect(phases[2].1.allSatisfy { $0.window == .recent })
    let pivot = Date(timeIntervalSince1970: 1_700_000_000)
    for kind in [AppleReadType.heartRate, .stepCount, .sleepAnalysis, .workout] {
        let ranges = phases.flatMap(\.1).filter { $0.kind == kind }.map { $0.window.bounds(pivot: pivot) }
        #expect(ranges.first?.end == nil)
        #expect(ranges.last?.start == nil)
        for (left,right) in zip(ranges,ranges.dropFirst()) { #expect(left.start == right.end) }
    }
}

@Test func outOfOrderReceiptsSurviveProcessDeath() throws {
    let pivot = Date(timeIntervalSince1970: 1_700_000_000)
    var ledger = HistoryLedger(pivot: pivot, bound: nil)
    for window in [BackfillLane.Window.recent, .archive, .previous, .year] {
        var cursor = ledger.cursor(window)
        let start = cursor.since
        cursor.history = HistoryProgress(total: 2000)
        let saved = try JSONEncoder().encode(ledger)
        cursor.acknowledge(anchor: Data([7]), count: 2000, kind: .heartRate)
        // A kill before the protected replacement must replay the entire page.
        let interrupted = try JSONDecoder().decode(HistoryLedger.self, from: saved)
        #expect(interrupted.cursor(window).anchor == nil)
        #expect(interrupted.cursor(window).since == start)
        ledger.commit(cursor, for: window)
        ledger = try JSONDecoder().decode(HistoryLedger.self, from: JSONEncoder().encode(ledger))
        #expect(ledger.cursor(window).anchor == Data([7]))
        #expect(ledger.progress(for: .heartRate)?.finished == false)
        cursor.acknowledge(anchor: Data([8]), count: 0, kind: .heartRate)
        ledger.commit(cursor, for: window)
    }
    #expect(ledger.progress(for: .heartRate)?.completed == 8000)
    #expect(ledger.progress(for: .heartRate)?.finished == true)
}

@Test func wakeCoalescesNotificationsAndCompletesOnceOnExpiration() {
    var wake = BackfillWake()
    #expect(!wake.submit(enabled: false) == true)
    #expect(wake.submit(enabled: true) == true)
    #expect(!wake.submit(enabled: true) == true)
    wake.rejected()
    #expect(wake.submit(enabled: true) == true)
    wake.begin()
    #expect(wake.submit(enabled: true) == true)
    #expect(wake.finish() == true)
    #expect(!wake.finish() == true)
    #expect(wake.scheduled)
}
