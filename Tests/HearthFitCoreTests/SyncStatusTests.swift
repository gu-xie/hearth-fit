import Foundation
import Testing
@testable import HearthFitCore

private let syncEpoch = Date(timeIntervalSince1970: 1_700_000_000)

@Test func syncAgeAndChipBoundaries() {
    for (seconds, label) in [(899, nil), (900, "Last synced 15 min ago"),
                             (7200, "Last synced 2 h ago"), (259200, "Last synced 3 d ago")] {
        let status = SyncStatus.idle(last: syncEpoch, queued: false, now: syncEpoch.addingTimeInterval(Double(seconds)))
        #expect(status.chip == label)
        #expect(status.title == (label ?? "Up to date"))
    }
    #expect(SyncStatus.idle(last: syncEpoch, queued: true, now: syncEpoch) == .waiting)
    var outage = SyncOutage(since: syncEpoch, cause: .relay)
    outage.retry(.vault)
    #expect(!outage.visible(at: syncEpoch.addingTimeInterval(899)))
    #expect(outage.visible(at: syncEpoch.addingTimeInterval(900)))
    #expect(SyncStatus.unavailable(outage.cause).title == "Can't reach your Mac vault")
    #expect(SyncStatus.unavailable(.relay).title == "Relay unavailable, will retry")
}

@Test func syncUsesOnlyTheLastTenSecondsOfReceipts() {
    var run = SyncRun(started: syncEpoch)
    #expect(run.status(at: syncEpoch).title == "Getting ready to sync")
    #expect(run.status(at: syncEpoch.addingTimeInterval(2.99)).chip == nil)
    #expect(run.status(at: syncEpoch.addingTimeInterval(3)).chip == "Syncing")
    run.windows = 64
    run.total = 100
    run.acknowledge(9380, accepted: 0, at: syncEpoch)
    #expect(run.status(at: syncEpoch.addingTimeInterval(4)).detail ==
            "9,380 records · 64% of windows · —/s · estimating time")
    #expect(run.rate(at: syncEpoch.addingTimeInterval(5)) == "1876")
    run.acknowledge(3100, accepted: 36, at: syncEpoch.addingTimeInterval(8))
    run.eta = 85
    let end = syncEpoch.addingTimeInterval(10)
    let line = "12,480 records · 64% of windows · 310/s · about 1 min left"
    #expect(run.status(at: end).detail == line)
    #expect(run.rate(at: syncEpoch.addingTimeInterval(19)) == "0")
    run.manual = true
    #expect(run.status(at: end).title == "Refreshing · " + line)
    #expect(run.result.title == "Refreshed · 36 new records")
    #expect(SyncRun(started: end, manual: true).result.title == "Refreshed · nothing new")
    #expect(SyncRun.etaLabel(90) == "2 min")
    #expect(SyncRun.etaLabel(5400) == "90 min")
    #expect(SyncRun.etaLabel(5401) == "2 h")
}

@Test func syncRequiresConfirmedIndexingAndNoRetries() {
    var run = SyncRun(started: syncEpoch)
    run.total = 100
    for percent in [98, 99, 100] {
        run.windows = percent
        for indexing in [false, true] {
            run.indexing = indexing
            for retrying in [false, true] {
                let line = run.status(at: syncEpoch, retrying: retrying).detail
                #expect((line == "Finishing…") == (indexing && percent >= 99 && !retrying))
            }
        }
    }
}

@Test func reviewRejectsIdentifiersAndOnlyCountsRealChoices() {
    for name in ["ios-" + UUID().uuidString, "android-abc", "app.example.com", "HTTP 503", "{\"device\":1}"] {
        #expect(VaultConflict.deviceName(name) == nil)
    }
    #expect(VaultConflict.deviceName("Pixel") == "Pixel")
    #expect(VaultConflict.deviceName("iPhone") == "iPhone")
    func conflict(_ accepted: String, _ incoming: String) -> VaultConflict {
        VaultConflict(conflictId: "match", entityId: "example", acceptedValue: accepted,
                      incomingValue: incoming, acceptedByDeviceId: "A", incomingByDeviceId: "B", status: "open")
    }
    let item = conflict("keep_separate", "pair")
    #expect(item.mergeChoice == .applyIncoming)
    #expect(item.acceptedDevice == "your other device")
    #expect(conflict("pair", "keep_separate").mergeChoice == .keepAccepted)
    var snapshot = HealthV5Snapshot.empty
    snapshot.vaultSyncConflicts = [item, conflict("pair", "pair"), conflict("other", "pair")]
    #expect(snapshot.reviewCount == 1)
    snapshot.savedChoices = ["match"]
    #expect(snapshot.reviewCount == 0)
}
