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
