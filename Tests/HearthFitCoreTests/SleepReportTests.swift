import Foundation
import Testing
@testable import HearthFitCore

struct SleepReportTests {
    @Test func sharedFullNightOfflineAndOldVault() throws {
        let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent()
        let data = try Data(contentsOf: root.appending(path: "vault/contracts/sleep-v2-night.json"))
        let stamp = Date(timeIntervalSince1970: 1000)
        var local = LocalHealthStoreData()
        local.cachedSleep = CachedSleep(vault: "synthetic", syncedAt: stamp, data: data)
        let stored = try JSONDecoder().decode(LocalHealthStoreData.self, from: JSONEncoder().encode(local))
        let snapshot = try #require(stored.cachedSleep)
        #expect(snapshot.syncedAt == stamp)
        #expect(try snapshot.response(for: "different") == nil)
        let response = try #require(try snapshot.response(for: "synthetic"))
        let s = try #require(response.days.first?.mainSleep)
        let report = try #require(s.report)
        let offset = s.offsets(in: TimeZone(secondsFromGMT: -18000)!)
        #expect(offset.start == 0 && offset.end == 0)
        let offline = OfflineSleep(start: s.startMs, end: s.endMs, asleep: s.asleepDurationMs,
                                   goalMinutes: 480, stages: s.stages ?? [], estimated: false, offset: offset.end)
        #expect(offline.headline == "Solid sleep with a long morning pause")
        #expect(offline.headline == report.headline)
        #expect(offline.timeline == report.timeline)
        #expect(offline.totalsMs == report.totalsMs)
        #expect(offline.asleepPercent == report.asleepPercent)
        #expect(offline.timeline[1].label == "Core / Light")
        #expect(report.comparisons["asleep_ms"]?.count == 0)
        #expect(report.goalPercent == 92 && report.efficiencyPercent == 80)
        #expect(report.vitals?.missing["sdnn"] != nil)
        let old = Data(#"{"from":"2026-05-15","through":"2026-05-15","days":[{"date":"2026-05-15","main_sleep":{"date":"2026-05-15","start_ms":10,"end_ms":30,"asleep_duration_ms":20,"stages":[{"stage":"unspecified","start_ms":10,"end_ms":30}]}}]}"#.utf8)
        let legacy = CachedSleep(vault: "old", syncedAt: stamp, data: old)
        let session = try #require(try legacy.response(for: "old")?.days.first?.mainSleep)
        #expect(session.report == nil && session.asleepDurationMs == 20)
        #expect(session.stages?.first?.stage == "unspecified")
        #expect(session.offsets(in: TimeZone(secondsFromGMT: 3600)!).start == 3600)
    }

    @Test func preservesUnknownUTCAndIndependentEndpointProvenance() throws {
        func interval(_ stage: String, _ start: Double, _ supplied: Bool, _ offset: Int) -> AppleSleepInterval {
            AppleSleepInterval(id: stage, device: "watch", product: "watch", source: "fixture",
                               start: Date(timeIntervalSince1970: start), end: Date(timeIntervalSince1970: start + 3600),
                               zone: TimeZone(secondsFromGMT: offset)!, stage: stage, zoneSupplied: supplied)
        }
        for supplied in [false, true] {
            let intervals = [interval("asleep", 0, true, 0), interval("unknown", 3600, supplied, 3600)]
            let night = try #require(AppleNight.group(intervals).first)
            let row = night.row(revision: 1)
            #expect(row["start_zone_offset_sec"] as? Int == 0)
            #expect(row["end_zone_offset_sec"] as? Int == (supplied ? 3600 : nil))
            #expect(row["asleep_duration_ms"] as? Int64 == 3_600_000)
            let stages = try #require(row["stages"] as? [[String: Any]])
            #expect(stages[0]["stage"] as? String == "unspecified")
            #expect(stages[0]["unknown"] == nil && stages[1]["unknown"] as? Bool == true)
            let offline = night.offlineSleep(goal: SleepGoal())
            #expect(offline.timeline.map(\.label) == ["Asleep (unspecified)", "No data"])
            #expect(offline.asleepPercent == ["unspecified": 100])
        }
    }
}
