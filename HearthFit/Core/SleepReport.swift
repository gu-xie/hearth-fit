import Foundation

struct SleepSchedule: Codable, Equatable, Sendable {
    let count: Int
    let onsetVariationMinutes: Double?
    let wakeVariationMinutes: Double?
}

struct SleepComparison: Codable, Equatable, Sendable {
    let count: Int
    let mean: Double?
    let p25: Double?
    let p75: Double?
}

struct SleepRecording: Codable, Equatable, Sendable {
    let selectionReason: String
    let source: String
    let asleepMs: Int64
}

struct SleepHeartPoint: Codable, Equatable, Sendable {
    let startMs: Int64
    let mean: Double
    let breakBefore: Bool
}

struct SleepVital: Codable, Equatable, Sendable {
    let source: String
    let fallback: Bool
    let value: Double
    let kind: String
    let minimum: Double?
    let maximum: Double?
    let series: [SleepHeartPoint]?
}

struct SleepVitals: Codable, Equatable, Sendable {
    let readings: [String: SleepVital]
    let missing: [String: String]
}

struct SleepReport: Codable, Equatable, Sendable {
    let source: String
    let otherRecordings: [SleepRecording]
    let windowMs: Int64
    let zoneChanged: Bool
    let estimated: Bool
    let detailed: Bool
    let partial: Bool
    let timeline: [CanonicalSleepStageSegment]
    let totalsMs: [String: Int64]
    let asleepPercent: [String: Double]
    let awakenings: [CanonicalSleepStageSegment]?
    let continuityPercent: Double?
    let efficiencyPercent: Double?
    let efficiencyReason: String?
    let goalPercent: Int?
    let headline: String?
    let splitGapMs: Int64?
    let comparisons: [String: SleepComparison]
    let differentSourceMajority: Bool
    let vitals: SleepVitals?
}

struct CanonicalSleepStageSegment: Codable, Equatable, Sendable {
    let startMs: Int64
    let endMs: Int64
    let stage: String
}

struct CanonicalSleepSessionDetail: Codable, Equatable, Sendable {
    let date: String
    let startMs: Int64
    let endMs: Int64
    let asleepDurationMs: Int64
    var inBedDurationMs: Int64?
    let stages: [CanonicalSleepStageSegment]?
    let startZoneOffsetSec: Int?
    let endZoneOffsetSec: Int?
    let tzName: String?
    let startOffsetSupplied: Bool?
    let endOffsetSupplied: Bool?
    let report: SleepReport?
}

struct CanonicalSleepDayDetail: Codable, Equatable, Sendable {
    let date: String
    let mainSleep: CanonicalSleepSessionDetail?
    let naps: [CanonicalSleepSessionDetail]?
    let headline: String?
}

struct CanonicalHealthSleepResponse: Codable, Equatable, Sendable {
    let vaultRevision: Int64?
    let latestCompleted: String?
    let schedule: SleepSchedule?
    let from: String
    let through: String
    let sleepGoalHours: Double?
    let days: [CanonicalSleepDayDetail]
}

/// Store the wire response separately from observations so an incompatible
/// cached report cannot prevent loading the local health store.
struct CachedSleep: Codable, Sendable {
    let vault: String
    let syncedAt: Date
    let data: Data

    func response(for pairedVault: String) throws -> CanonicalHealthSleepResponse? {
        guard !pairedVault.isEmpty, vault == pairedVault else { return nil }
        let decoder = JSONDecoder()
        decoder.keyDecodingStrategy = .convertFromSnakeCase
        return try decoder.decode(CanonicalHealthSleepResponse.self, from: data)
    }
}

extension VaultReportRefresh {
    @discardableResult
    func refreshSleep(using transport: AppleVaultTransport, through date: Date, calendar: Calendar, goal: SleepGoal,
                      apply: @escaping @MainActor (Result<CachedSleep, Error>) throws -> Void) -> Task<Bool, Never> {
        let credentials = transport.credentials
        let request = Request(scope: credentials.vaultPubkeyHex + ":" + credentials.deviceId,
                              date: date, calendar: calendar, goalMinutes: goal.minutes)
        return refresh(.sleep, request: request) {
            do {
                let cache = try await transport.fetchSleepDetail(through: date, calendar: calendar, goal: goal)
                try Task.checkCancellation()
                try apply(.success(cache))
            } catch {
                try Task.checkCancellation()
                try apply(.failure(error))
                throw error
            }
        }
    }
}

extension AppleVaultTransport {
    func fetchSleepDetail(through date: Date, calendar: Calendar, goal: SleepGoal) async throws -> CachedSleep {
        let data = try await perform(path: "/api/v1/sync/canonical/health/sleep", query: [
            URLQueryItem(name: "through", value: VaultTrendsDateFormat.formatDay(date, calendar: calendar)),
            URLQueryItem(name: "days", value: "90"),
            URLQueryItem(name: "tz_offset_minutes", value: String(calendar.timeZone.secondsFromGMT(for: date) / 60)),
            URLQueryItem(name: "sleep_goal_hours", value: String(Double(goal.minutes) / 60))
        ])
        return CachedSleep(vault: credentials.vaultPubkeyHex, syncedAt: Date(), data: data)
    }
}

extension CanonicalSleepSessionDetail {
    func offsets(in zone: TimeZone) -> (start: Int, end: Int) {
        func resolve(_ supplied: Bool?, _ offset: Int?, _ time: Int64) -> Int {
            if let offset, supplied ?? (offset != 0) { return offset }
            return zone.secondsFromGMT(for: Date(timeIntervalSince1970: Double(time) / 1000))
        }
        return (resolve(startOffsetSupplied, startZoneOffsetSec, startMs),
                resolve(endOffsetSupplied, endZoneOffsetSec, endMs))
    }
}

extension CanonicalSleepStageSegment {
    var label: String { Self.label(stage) }

    static func label(_ stage: String) -> String {
        switch stage {
        case "core", "light": "Core / Light"
        case "rem": "REM"
        case "deep": "Deep"
        case "awake": "Awake"
        case "unspecified": "Asleep (unspecified)"
        default: "No data"
        }
    }
}

/// Offline and pre-report vault fallback for a single selected canonical session.
/// This never selects a winner or recalculates the duration used for readiness.
struct OfflineSleep {
    typealias Segment = CanonicalSleepStageSegment
    let timeline: [Segment]
    let headline: String
    let awakenings: [Segment]?
    let totalsMs: [String: Int64]
    let asleepPercent: [String: Double]

    init(start: Int64, end: Int64, asleep: Int64, goalMinutes: Int, stages: [Segment],
         estimated: Bool, offset: Int) {
        let valid = stages.filter { $0.startMs < end && $0.endMs > start && $0.endMs > $0.startMs }
        let edges = Set([start, end] + valid.flatMap { [max(start, $0.startMs), min(end, $0.endMs)] }).sorted()
        let ranked = valid.filter { $0.stage != "unknown" }.sorted {
            if ($0.stage == "unspecified") != ($1.stage == "unspecified") { return $1.stage == "unspecified" }
            return $0.startMs < $1.startMs
        }
        var segments: [Segment] = []
        var totals: [String: Int64] = [:]
        for (a, b) in zip(edges, edges.dropFirst()) {
            let kind = ranked.first { $0.startMs <= a && $0.endMs >= b }?.stage ?? "unknown"
            totals[kind, default: 0] += b - a
            let from = segments.last?.stage == kind ? segments.removeLast().startMs : a
            segments.append(Segment(startMs: from, endMs: b, stage: kind))
        }
        timeline = segments
        totalsMs = totals
        let sleeping = totals.filter { !["unknown", "awake"].contains($0.key) }
        let total = Double(sleeping.values.reduce(0, +))
        asleepPercent = sleeping.mapValues { 100 * Double($0) / total }
        let detailed = sleeping.keys.contains { $0 != "unspecified" }
        let recorded = segments.filter { sleeping[$0.stage] != nil }
        let pauses = segments.filter {
            $0.stage == "awake" && $0.startMs >= (recorded.first?.endMs ?? end)
                && $0.endMs <= (recorded.last?.startMs ?? start)
        }
        awakenings = detailed || totals["awake"] != nil ? pauses : nil
        headline = Self.headline(asleep: asleep, goalMinutes: goalMinutes, detailed: detailed,
                                 estimated: estimated, pauses: pauses, offset: offset)
    }

    static func headline(asleep: Int64, goalMinutes: Int, detailed: Bool, estimated: Bool,
                         pauses: [Segment], offset: Int) -> String {
        let goal = Int64(goalMinutes) * 60_000
        let close = asleep * 10 >= goal * 9
        if asleep <= 0 {
            return "No overnight sleep recorded"
        } else if estimated {
            let minutes = (asleep + 30_000) / 60_000
            return "Estimated sleep: \(minutes / 60)h \(minutes % 60)m"
        } else if !detailed {
            return asleep >= goal ? "Sleep goal met" : close ? "Close to your sleep goal" : "Short sleep"
        } else {
            let base = close ? "Solid sleep" : "Short sleep"
            if let longest = pauses.max(by: { $0.endMs - $0.startMs < $1.endMs - $1.startMs }),
               longest.endMs - longest.startMs >= 1_800_000 {
                let seconds = longest.startMs / 1000 + Int64(offset)
                let hour = ((seconds % 86400 + 86400) % 86400) / 3600
                return base + (hour < 4 ? " with a long night pause" :
                    hour < 12 ? " with a long morning pause" : " with a long pause")
            } else {
                return base + (pauses.count >= 3 ? " with several awakenings" : "")
            }
        }
    }
}

extension AppleNight {
    func offlineSleep(goal: SleepGoal, zone: TimeZone = .current) -> OfflineSleep {
        let last = intervals.last { $0.end == end }
        let recorded = last?.zoneSupplied == true ? last?.zone : nil
        let stages = intervals.filter { $0.stage != "in_bed" }.map {
            CanonicalSleepStageSegment(startMs: $0.start.healthMilliseconds, endMs: $0.end.healthMilliseconds,
                                       stage: $0.stage == "asleep" ? "unspecified" : $0.stage)
        }
        return OfflineSleep(start: first.start.healthMilliseconds, end: end.healthMilliseconds,
                            asleep: duration(inBed: false) ?? 0, goalMinutes: goal.minutes, stages: stages,
                            estimated: false, offset: (recorded ?? zone).secondsFromGMT(for: end))
    }
}
