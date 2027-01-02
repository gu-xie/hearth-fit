import Foundation

struct SleepDestination {
    let origin: String
    var day: String?
}

struct SleepHistory: Sendable {
    struct Day: Identifiable, Sendable {
        let id: String
        var night: SleepNight?
        let naps: [SleepNight]
    }

    var days: [Day] = []
    var syncedAt: Date?
    var offline = false
    var legacy = false
    var latest: SleepNight? { days.last(where: { $0.night != nil })?.night }

    func selected(_ date: String?) -> Day? {
        if let date, let match = days.first(where: { $0.id == date && $0.night != nil }) { return match }
        return days.last(where: { $0.night != nil }) ?? days.last(where: { !$0.naps.isEmpty }) ?? days.last
    }

    init() {}

    init(_ feed: CanonicalHealthSleepResponse, now: Date, calendar: Calendar, goal: Int,
         syncedAt: Date? = nil, offline: Bool = false) {
        self.syncedAt = syncedAt
        self.offline = offline
        let byDate = Dictionary(grouping: feed.days, by: \.date)
        let today = calendar.startOfDay(for: now)
        func completed(_ session: CanonicalSleepSessionDetail) -> SleepNight? {
            guard session.endMs <= now.healthMilliseconds, session.endMs > session.startMs,
                  session.asleepDurationMs > 0 else { return nil }
            return SleepNight(session, goal: goal, zone: calendar.timeZone)
        }
        // Pad missing calendar days, including days since the last successful sync.
        for offset in -119...0 {
            guard let date = calendar.date(byAdding: .day, value: offset, to: today) else { continue }
            let key = VaultTrendsDateFormat.formatDay(date, calendar: calendar)
            let sources = byDate[key] ?? []
            var night = sources.compactMap(\.mainSleep).compactMap(completed).min(by: TodaySleep.preferred)
            if let item = night, item.session.report == nil {
                legacy = true
                night?.comparisons = Self.compare(days.suffix(30).compactMap(\.night))
            }
            let naps = sources.flatMap { $0.naps ?? [] }.compactMap(completed)
            if naps.contains(where: { $0.session.report == nil }) { legacy = true }
            days.append(Day(id: key, night: night, naps: naps))
        }
        days = Array(days.suffix(90))
    }

    // Older vaults and local-only imports lack the canonical per-night summaries.
    static func compare(_ prior: [SleepNight]) -> [String: SleepComparison] {
        var values: [String: [Double]] = [:]
        for night in prior {
            values["asleep_ms", default: []].append(Double(night.session.asleepDurationMs))
            if night.detailed {
                for (key, value) in night.totals where key != "unknown" {
                    values[key + "_ms", default: []].append(Double(value))
                }
            }
            for key in ["awakenings", "continuity_percent", "efficiency_percent"] {
                if let value = night.metric(key) { values[key, default: []].append(value) }
            }
        }
        return values.mapValues { samples in
            let sorted = samples.sorted()
            let n = sorted.count
            func percentile(_ p: Double) -> Double? {
                guard n >= 7 else { return nil }
                let index = Double(n - 1) * p
                let lower = Int(index)
                return sorted[lower] + (sorted[Int(ceil(index))] - sorted[lower]) * (index - Double(lower))
            }
            return SleepComparison(count: n, mean: n >= 7 ? samples.reduce(0, +) / Double(n) : nil,
                                   p25: percentile(0.25), p75: percentile(0.75))
        }
    }
}

extension SleepComparison {
    var average: Double? { count >= 7 ? mean : nil }
    var sampleLabel: String {
        count < 7 ? "\(count) of 7 prior nights available" : "Based on \(count) of 30 nights"
    }
    static let empty = Self(count: 0, mean: nil, p25: nil, p75: nil)
}

struct SleepNight: Sendable {
    typealias Segment = CanonicalSleepStageSegment
    let session: CanonicalSleepSessionDetail
    let offsets: (start: Int, end: Int)
    let timeline: [Segment]
    let totals: [String: Int64]
    let percentages: [String: Double]
    let pauses: [Segment]?
    private(set) var headline: String
    private(set) var goalPercent: Int
    var comparisons: [String: SleepComparison]
    var vitals: SleepVitals?
    var source: String
    var otherRecordings: [SleepRecording]
    var splitGap: Int64?
    var differentSourceMajority = false
    var partial: Bool {
        if let report = session.report { return report.partial }
        let displayed = totals.filter { !["awake", "unknown"].contains($0.key) }.values.reduce(0, +)
        return abs(displayed - session.asleepDurationMs) > 60_000
    }
    var date: String { session.date }
    var minutes: Int { Int((session.asleepDurationMs + 30_000) / 60_000) }
    var window: Int64 { session.endMs - session.startMs }
    var baseline: SleepComparison { comparisons["asleep_ms"] ?? .empty }
    var detailed: Bool { ["core", "deep", "rem"].contains { totals[$0] != nil } }
    var changedZone: Bool { session.report?.zoneChanged ?? (offsets.start != offsets.end) }
    var startMinute: Int { Self.minute(session.startMs, offset: offsets.start) }
    var endMinute: Int { Self.minute(session.endMs, offset: offsets.end) }
    var stages: [String] {
        ["awake", "rem", "core", "deep"] + ["unspecified", "unknown"].filter { totals[$0] != nil }
    }
    var longest: Segment? { pauses?.max { $0.endMs - $0.startMs < $1.endMs - $1.startMs } }
    var initialCursor: Double {
        guard let pause = longest ?? timeline.first else { return 0 }
        return fraction(pause.startMs + (pause.endMs - pause.startMs) / 2)
    }

    init(_ session: CanonicalSleepSessionDetail, goal: Int, zone: TimeZone) {
        self.session = session
        offsets = session.offsets(in: zone)
        let report = session.report
        source = report?.source ?? "Health"
        differentSourceMajority = report?.differentSourceMajority ?? false
        vitals = report?.vitals
        otherRecordings = report?.otherRecordings ?? []
        splitGap = report?.splitGapMs
        comparisons = report?.comparisons ?? [:]
        goalPercent = Self.progress(asleep: session.asleepDurationMs, goal: goal)
        if let report {
            timeline = report.timeline
            totals = report.totalsMs
            percentages = report.asleepPercent
            pauses = report.awakenings
        } else {
            let local = OfflineSleep(start: session.startMs, end: session.endMs, asleep: session.asleepDurationMs,
                                     goalMinutes: goal, stages: session.stages ?? [], estimated: false, offset: offsets.end)
            timeline = local.timeline
            totals = local.totalsMs
            percentages = local.asleepPercent
            pauses = local.awakenings
        }
        // A cached headline may have been computed with a different global goal.
        headline = OfflineSleep.headline(asleep: session.asleepDurationMs, goalMinutes: goal,
            detailed: !Set(percentages.keys).isDisjoint(with: ["core", "deep", "rem"]),
            estimated: report?.estimated == true, pauses: pauses ?? [], offset: offsets.end)
    }

    private static func progress(asleep: Int64, goal: Int) -> Int {
        Int((100 * min(1, Double(asleep) / Double(goal * 60_000))).rounded())
    }

    mutating func updateGoal(_ minutes: Int) {
        goalPercent = Self.progress(asleep: session.asleepDurationMs, goal: minutes)
        headline = OfflineSleep.headline(asleep: session.asleepDurationMs, goalMinutes: minutes, detailed: detailed,
            estimated: session.report?.estimated == true, pauses: pauses ?? [], offset: offsets.end)
    }

    func metric(_ key: String) -> Double? {
        switch key {
        case "awake_ms": return totals["awake"].map(Double.init)
        case "awakenings": return pauses.map { Double($0.count) }
        case "continuity_percent":
            if let report = session.report { return report.continuityPercent }
            guard Double(window - (totals["unknown"] ?? 0)) >= 0.9 * Double(window) else { return nil }
            return 100 * Double(session.asleepDurationMs) / Double(session.asleepDurationMs + (totals["awake"] ?? 0))
        default:
            if let report = session.report { return report.efficiencyPercent }
            guard let bed = session.inBedDurationMs, bed >= session.asleepDurationMs else { return nil }
            return 100 * Double(session.asleepDurationMs) / Double(bed)
        }
    }

    static func minute(_ time: Int64, offset: Int) -> Int {
        Int(((time / 1000 + Int64(offset)) % 86400 + 86400) % 86400 / 60)
    }

    func fraction(_ time: Int64) -> Double { min(1, max(0, Double(time - session.startMs) / Double(window))) }
    func time(_ fraction: Double) -> Int64 {
        session.startMs + min(window - 1, max(0, Int64(Double(window) * fraction)))
    }
    func segment(at fraction: Double) -> Segment? {
        let ms = time(fraction)
        return timeline.first { $0.startMs <= ms && ms < $0.endMs }
    }
    func pulse(at fraction: Double) -> Double? {
        let ms = time(fraction)
        return vitals?.readings["heart_rate"]?.series?.first { $0.startMs <= ms && ms < $0.startMs + 300_000 }?.mean
    }

    var summarySegments: [TodayPastFeedSegment] {
        let tones: [String: TodayPastFeedSegment.Tone] = [
            "awake": .sleepAwake, "core": .sleepCore, "deep": .sleepDeep, "rem": .sleepRem, "unspecified": .sleepUnspecified
        ]
        let total = totals.filter { tones[$0.key] != nil }.values.reduce(0, +)
        return stages.compactMap { stage in
            guard let ms = totals[stage], ms > 0, let tone = tones[stage] else { return nil }
            return TodayPastFeedSegment(id: stage, label: Segment.label(stage), fraction: Double(ms) / Double(total), tone: tone)
        }
    }
}

extension SleepSchedule {
    init(nights: [SleepNight]) {
        let eligible = nights.filter { !$0.changedZone }
        func variation(_ minutes: [Int]) -> Double? {
            guard minutes.count >= 7 else { return nil }
            func distance(_ a: Int, _ b: Int) -> Int { min(abs(a - b), 1440 - abs(a - b)) }
            guard let center = minutes.map({ m in (minutes.reduce(0) { $0 + distance(m, $1) }, m) }).min(by: <)?.1 else { return nil }
            let deviations = minutes.map { distance(center, $0) }.sorted()
            return Double(deviations[(minutes.count - 1) / 2] + deviations[minutes.count / 2]) / 2
        }
        self.init(count: eligible.count, onsetVariationMinutes: variation(eligible.map(\.startMinute)),
                  wakeVariationMinutes: variation(eligible.map(\.endMinute)))
    }
}
