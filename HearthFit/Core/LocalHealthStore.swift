import Foundation
import PulseBridgeKit

// MARK: - Consent Separation (Local Read vs Vault Upload)

/// Separates on-device read-only health access from vault upload consent (spec §7.1, §9 criterion 20).
///
/// - Offline users grant local read only (`vaultUpload == .none`): 0 bytes leave the phone.
/// - Google onboarding users who grant health before pairing hold `.pendingAccountVault`,
///   which binds automatically on first approval of the expected primary vault (never if the
///   vault key changed!).
/// - Offline users who link Google later stay at `.none` unless they explicitly opt in to
///   also upload previously granted local health data.
enum LocalHealthVaultUploadConsent: Codable, Equatable, Sendable {
    case none
    case pendingAccountVault(expectedVaultPubkeyHex: String?)
    case consentedVault(vaultPubkeyHex: String)

    func allowsUpload(toVaultPubkeyHex vaultPubkeyHex: String) -> Bool {
        let normalized = vaultPubkeyHex.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard !normalized.isEmpty else { return false }
        switch self {
        case .none:
            return false
        case .pendingAccountVault(let expected):
            guard let expected = expected?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(),
                  !expected.isEmpty else {
                return true
            }
            return expected == normalized
        case .consentedVault(let consented):
            return consented.lowercased() == normalized
        }
    }

    mutating func resolveForApprovedPairing(vaultPubkeyHex: String) -> Bool {
        let normalized = vaultPubkeyHex.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard !normalized.isEmpty else { return false }
        switch self {
        case .none:
            return false
        case .pendingAccountVault(let expected):
            if let expected = expected?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(),
               !expected.isEmpty,
               expected != normalized {
                // Primary vault changed before upload: require explicit re-consent.
                self = .none
                return false
            }
            self = .consentedVault(vaultPubkeyHex: normalized)
            return true
        case .consentedVault(let consented):
            return consented.lowercased() == normalized
        }
    }
}

struct LocalHealthConsentState: Codable, Equatable, Sendable {
    var localReadEnabled: Bool = false
    var vaultUpload: LocalHealthVaultUploadConsent = .none

    func allowsUpload(toVaultPubkeyHex vaultPubkeyHex: String) -> Bool {
        localReadEnabled && vaultUpload.allowsUpload(toVaultPubkeyHex: vaultPubkeyHex)
    }
}

// MARK: - Persisted Local Health Observation (Full Read Set, Zero GPS Routes)

struct StoredLocalHealthObservation: Codable, Equatable, Sendable {
    enum StoredPayload: Codable, Equatable, Sendable {
        case quantity(Double)
        case sleep(String)
        case workout(
            activity: UInt,
            indoor: Bool,
            seconds: Double,
            distance: Double?,
            energy: Double?,
            totalEnergy: Double? = nil,
            averageHeartRate: Double? = nil,
            maximumHeartRate: Double? = nil
        )
    }

    let kind: AppleReadType
    let id: String
    let device: String
    let product: String?
    let source: String
    let start: Date
    let end: Date
    let zoneIdentifier: String
    let zoneSupplied: Bool?
    let manual: Bool?
    let payload: StoredPayload

    init(from observation: AppleObservation) {
        self.kind = observation.kind
        self.id = observation.id
        self.device = observation.device
        self.product = observation.product
        self.source = observation.source
        self.start = observation.start
        self.end = observation.end
        self.zoneIdentifier = observation.zone.identifier
        self.zoneSupplied = observation.zoneSupplied
        self.manual = observation.manual
        switch observation.payload {
        case .quantity(let value):
            self.payload = .quantity(value)
        case .sleep(let stage):
            self.payload = .sleep(stage)
        case .workout(let activity, let indoor, let seconds, let distance, let energy, let totalEnergy, let averageHeartRate, let maximumHeartRate):
            self.payload = .workout(
                activity: activity,
                indoor: indoor,
                seconds: seconds,
                distance: distance,
                energy: energy,
                totalEnergy: totalEnergy,
                averageHeartRate: averageHeartRate,
                maximumHeartRate: maximumHeartRate
            )
        }
    }

    func toAppleObservation() -> AppleObservation {
        let obsPayload: AppleObservation.Payload = switch payload {
        case .quantity(let value): .quantity(value)
        case .sleep(let stage): .sleep(stage)
        case .workout(let activity, let indoor, let seconds, let distance, let energy, let totalEnergy, let averageHeartRate, let maximumHeartRate):
            .workout(
                activity: activity,
                indoor: indoor,
                seconds: seconds,
                distance: distance,
                energy: energy,
                totalEnergy: totalEnergy,
                averageHeartRate: averageHeartRate,
                maximumHeartRate: maximumHeartRate
            )
        }
        return AppleObservation(
            kind: kind,
            id: id,
            device: device,
            product: product,
            source: source,
            start: start,
            end: end,
            zone: TimeZone(identifier: zoneIdentifier) ?? .current,
            manual: manual,
            payload: obsPayload,
            zoneSupplied: zoneSupplied
        )
    }
}

struct LocalHealthVaultUploadProgress: Codable, Equatable, Sendable {
    var uploadedObservationIDs: [String: Set<String>] = [:]
    var uploadedTombstoneIDs: [String: Set<String>] = [:]
    var sleepIndex: AppleSleepIndex? = nil
}

// MARK: - Local Readiness Result (Matches Vault §11 Formulas)

struct LocalReadinessResult: Equatable, Sendable {
    let targetDate: Date
    let score: Int?
    let sleepScore: Int?
    let hrvScore: Int?
    let rhrScore: Int?
    let sleepMinutes: Int?
    let hrvMs: Double?
    let hrvDeviceId: String?
    let hrvMethod: HealthV5HRVMethod?
    let hrvBaselineMs: Double?
    let rhrBpm: Double?
    let rhrBaselineBpm: Double?
    let recordedBaselineNights: Int
    let missingReasons: [HealthV5MissingReason]

    var readinessInput: HealthV5ReadinessInput {
        HealthV5ReadinessInput(
            finalScore: score,
            hrvComponentScore: hrvScore,
            rhrComponentScore: rhrScore,
            sleepComponentScore: sleepScore,
            usualRange: nil,
            usualMedian: nil,
            recordedNights: recordedBaselineNights,
            justReachedBaseline: false,
            missingReasons: missingReasons,
            reasonSummary: missingReasons.isEmpty ? nil : missingReasons.map(\.userMessage).joined(separator: " · ")
        )
    }
}

// MARK: - Durable On-Device Local Health Store

/// Persists full Apple Health read-set observations locally (excluding GPS routes) so offline
/// and pre-approval iPhones compute real §11 readiness and 7D/30D/90D trends with zero vault
/// calls. Once paired with explicit upload consent, syncs pending records up to the vault via
/// the existing E2EE v2 `AppleHealthBatch` + `AppleVaultTransport` protocol with zero protocol changes.
struct LocalHealthStoreData: Codable, Sendable {
    static let currentSchemaVersion = 1
    static let retentionDays = 120

    var schemaVersion: Int = Self.currentSchemaVersion
    var consent: LocalHealthConsentState = LocalHealthConsentState()
    var observationsByKind: [String: [String: StoredLocalHealthObservation]] = [:]
    var tombstonesByKind: [String: Set<String>] = [:]
    var vaultProgress: [String: LocalHealthVaultUploadProgress] = [:]
    var cachedSleep: CachedSleep?

    var totalObservationCount: Int {
        observationsByKind.values.reduce(0) { $0 + $1.count }
    }

    func observations(for kind: AppleReadType) -> [StoredLocalHealthObservation] {
        Array((observationsByKind[kind.rawValue] ?? [:]).values)
    }

    /// Ingests observations and deletions for one read type. Never retains GPS routes.
    mutating func ingest(
        kind: AppleReadType,
        observations: [AppleObservation],
        removed: [UUID] = [],
        now: Date = .now
    ) {
        guard kind != .route else { return }
        var map = observationsByKind[kind.rawValue] ?? [:]
        var tombs = tombstonesByKind[kind.rawValue] ?? []

        for obs in observations where obs.kind == kind {
            map[obs.id] = StoredLocalHealthObservation(from: obs)
            tombs.remove(obs.id)
        }
        for uuid in removed {
            let id = uuid.uuidString
            map.removeValue(forKey: id)
            tombs.insert(id)
        }

        // Retain 120 days (90D trends + 28D baseline lookback + buffer) to keep store compact.
        let cutoff = now.addingTimeInterval(-Double(Self.retentionDays) * 86_400)
        map = map.filter { $0.value.end >= cutoff }

        observationsByKind[kind.rawValue] = map.isEmpty ? nil : map
        tombstonesByKind[kind.rawValue] = tombs.isEmpty ? nil : tombs
    }

    /// Returns observations and tombstones for `kind` not yet uploaded to `vaultPubkeyHex`.
    func pendingForVault(
        kind: AppleReadType,
        vaultPubkeyHex: String
    ) -> (observations: [AppleObservation], removed: [UUID]) {
        guard kind != .route else { return ([], []) }
        let vaultKey = vaultPubkeyHex.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let progress = vaultProgress[vaultKey]
        let uploadedObs = progress?.uploadedObservationIDs[kind.rawValue] ?? []
        let uploadedTombs = progress?.uploadedTombstoneIDs[kind.rawValue] ?? []

        let pendingObs = (observationsByKind[kind.rawValue] ?? [:])
            .values
            .filter { !uploadedObs.contains($0.id) }
            .sorted { ($0.start, $0.id) < ($1.start, $1.id) }
            .map { $0.toAppleObservation() }

        let pendingRemoved = (tombstonesByKind[kind.rawValue] ?? [])
            .filter { !uploadedTombs.contains($0) }
            .sorted()
            .compactMap(UUID.init(uuidString:))

        return (pendingObs, pendingRemoved)
    }

    mutating func markUploadedToVault(
        kind: AppleReadType,
        observationIDs: [String],
        removedIDs: [String],
        sleepIndex: AppleSleepIndex? = nil,
        vaultPubkeyHex: String
    ) {
        let vaultKey = vaultPubkeyHex.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        var progress = vaultProgress[vaultKey] ?? LocalHealthVaultUploadProgress()
        var obsSet = progress.uploadedObservationIDs[kind.rawValue] ?? []
        obsSet.formUnion(observationIDs)
        progress.uploadedObservationIDs[kind.rawValue] = obsSet

        var tombSet = progress.uploadedTombstoneIDs[kind.rawValue] ?? []
        tombSet.formUnion(removedIDs)
        progress.uploadedTombstoneIDs[kind.rawValue] = tombSet

        if kind == .sleepAnalysis, let sleepIndex {
            progress.sleepIndex = sleepIndex
        }
        vaultProgress[vaultKey] = progress
    }

    // MARK: - §11 Local Readiness & 90-Day Trends Computation (Matches vault/crates/core/src/health_summary.rs)

    private static let baselineWindowDays = 28
    private static let baselineMinDays = 7

    private struct DailyHRVValue {
        let valueMs: Double
        let latestTimestamp: Date
        let isWatch: Bool
        let sourceLabel: String
    }

    private struct DailyRHRValue {
        let bpm: Double
        let deviceId: String
        let isWatch: Bool
        let sourceLabel: String
    }

    private static func median(_ values: [Double]) -> Double? {
        let valid = values.filter { $0.isFinite && $0 > 0 }.sorted()
        guard !valid.isEmpty else { return nil }
        let mid = valid.count / 2
        if valid.count % 2 == 1 {
            return valid[mid]
        }
        return (valid[mid - 1] + valid[mid]) / 2.0
    }

    private static func sleepScore(hoursAsleep: Double, goalHours: Double) -> Double? {
        guard hoursAsleep.isFinite, hoursAsleep > 0, goalHours.isFinite, goalHours > 0 else { return nil }
        return min(max(100.0 * min(1.0, hoursAsleep / goalHours), 0.0), 100.0)
    }

    private static func hrvScore(lastNightMs: Double, baselineMs: Double) -> Double? {
        guard lastNightMs.isFinite, lastNightMs > 0, baselineMs.isFinite, baselineMs > 0 else { return nil }
        return min(max(75.0 + 100.0 * (lastNightMs - baselineMs) / baselineMs, 0.0), 100.0)
    }

    private static func rhrScore(lastNightBpm: Double, baselineBpm: Double) -> Double? {
        guard lastNightBpm.isFinite, lastNightBpm > 0, baselineBpm.isFinite, baselineBpm > 0 else { return nil }
        return min(max(75.0 - 200.0 * (lastNightBpm - baselineBpm) / baselineBpm, 0.0), 100.0)
    }

    func appleNights(calendar: Calendar) -> [AppleNight] {
        let intervals: [AppleSleepInterval] = observations(for: .sleepAnalysis).compactMap { obs in
            guard case .sleep(let stage) = obs.payload else { return nil }
            return AppleSleepInterval(
                id: obs.id,
                device: obs.device,
                product: obs.product,
                source: obs.source,
                start: obs.start,
                end: obs.end,
                zone: TimeZone(identifier: obs.zoneIdentifier) ?? calendar.timeZone,
                stage: stage, zoneSupplied: obs.zoneSupplied
            )
        }
        return AppleNight.group(intervals)
    }

    private func buildDailySleepMinutes(calendar: Calendar) -> [Date: Int] {
        let nights = appleNights(calendar: calendar)
        var sleepByDay: [Date: Int] = [:]
        for night in nights {
            guard let asleepMs = night.duration(inBed: false), asleepMs > 0 else { continue }
            let minutes = Int((Double(asleepMs) / 60_000.0).rounded())
            guard minutes > 0 else { continue }
            let wakeDay = calendar.startOfDay(for: night.end)
            sleepByDay[wakeDay] = max(sleepByDay[wakeDay] ?? 0, minutes)
        }
        return sleepByDay
    }

    private struct HRVSeriesKey: Hashable {
        let deviceId: String
        let method: HealthV5HRVMethod
    }

    private func buildDailyHRV(calendar: Calendar) -> [HRVSeriesKey: [Date: DailyHRVValue]] {
        let allHRV = observations(for: .heartRateVariabilitySDNN) + observations(for: .heartRateVariabilityRMSSD)
        var grouped: [HRVSeriesKey: [Date: [StoredLocalHealthObservation]]] = [:]
        for obs in allHRV {
            guard case .quantity(let ms) = obs.payload, ms.isFinite, ms > 0 else { continue }
            let method: HealthV5HRVMethod = obs.kind == .heartRateVariabilityRMSSD ? .rmssd : .sdnn
            let key = HRVSeriesKey(deviceId: obs.device, method: method)
            let day = calendar.startOfDay(for: obs.start)
            grouped[key, default: [:]][day, default: []].append(obs)
        }

        var result: [HRVSeriesKey: [Date: DailyHRVValue]] = [:]
        for (key, byDay) in grouped {
            var daily: [Date: DailyHRVValue] = [:]
            for (day, samples) in byDay {
                let values = samples.compactMap { obs -> Double? in
                    if case .quantity(let v) = obs.payload { return v }
                    return nil
                }
                guard let med = Self.median(values),
                      let latest = samples.max(by: { $0.start < $1.start }) else { continue }
                daily[day] = DailyHRVValue(
                    valueMs: med,
                    latestTimestamp: latest.start,
                    isWatch: latest.product == "watch",
                    sourceLabel: latest.product == "watch" ? "Apple Watch" : latest.source
                )
            }
            if !daily.isEmpty {
                result[key] = daily
            }
        }
        return result
    }

    private func buildDailyRHR(calendar: Calendar) -> [Date: DailyRHRValue] {
        let samples = observations(for: .restingHeartRate)
        var byDayDevice: [Date: [String: [StoredLocalHealthObservation]]] = [:]
        for obs in samples {
            guard case .quantity(let bpm) = obs.payload, bpm.isFinite, bpm > 0 else { continue }
            let day = calendar.startOfDay(for: obs.start)
            byDayDevice[day, default: [:]][obs.device, default: []].append(obs)
        }

        var selected: [Date: DailyRHRValue] = [:]
        for (day, devMap) in byDayDevice {
            var candidates: [DailyRHRValue] = []
            for (deviceId, devSamples) in devMap {
                let values = devSamples.compactMap { obs -> Double? in
                    if case .quantity(let v) = obs.payload { return v }
                    return nil
                }
                guard let med = Self.median(values),
                      let latest = devSamples.max(by: { $0.start < $1.start }) else { continue }
                candidates.append(DailyRHRValue(
                    bpm: med,
                    deviceId: deviceId,
                    isWatch: latest.product == "watch",
                    sourceLabel: latest.product == "watch" ? "Apple Watch" : latest.source
                ))
            }
            candidates.sort { lhs, rhs in
                if lhs.isWatch != rhs.isWatch { return lhs.isWatch && !rhs.isWatch }
                return lhs.deviceId < rhs.deviceId
            }
            if let winner = candidates.first {
                selected[day] = winner
            }
        }
        return selected
    }

    private func buildDailySteps(calendar: Calendar) -> [Date: Int] {
        var totals: [Date: Double] = [:]
        for obs in observations(for: .stepCount) {
            guard case .quantity(let count) = obs.payload, count.isFinite, count > 0 else { continue }
            let day = calendar.startOfDay(for: obs.start)
            totals[day, default: 0] += count
        }
        return totals.mapValues { Int($0.rounded()) }
    }

    private func buildDailyActiveKcal(calendar: Calendar) -> [Date: Double] {
        var totals: [Date: Double] = [:]
        for obs in observations(for: .activeEnergyBurned) {
            guard case .quantity(let kcal) = obs.payload, kcal.isFinite, kcal > 0 else { continue }
            let day = calendar.startOfDay(for: obs.start)
            totals[day, default: 0] += kcal
        }
        return totals
    }

    private func buildDailyDistanceKm(calendar: Calendar) -> [Date: Double] {
        let distanceObs = observations(for: .distanceWalkingRunning)
            + observations(for: .distanceCycling)
            + observations(for: .distanceSwimming)
        var totalsMeters: [Date: Double] = [:]
        for obs in distanceObs {
            guard case .quantity(let meters) = obs.payload, meters.isFinite, meters > 0 else { continue }
            let day = calendar.startOfDay(for: obs.start)
            totalsMeters[day, default: 0] += meters
        }
        return totalsMeters.mapValues { $0 / 1000.0 }
    }

    private func baselineWindow(before targetDay: Date, calendar: Calendar) -> ClosedRange<Date>? {
        guard let start = calendar.date(byAdding: .day, value: -Self.baselineWindowDays, to: targetDay),
              let end = calendar.date(byAdding: .day, value: -1, to: targetDay)
        else { return nil }
        return calendar.startOfDay(for: start)...calendar.startOfDay(for: end)
    }

    /// Computes local §11 readiness for `targetDate` using the exact same baseline and weighting
    /// contract as `vault/crates/core/src/health_summary.rs`. Never fabricates scores.
    func computeReadiness(
        for targetDate: Date,
        sleepGoalMinutes: Int = SleepGoal().minutes,
        calendar: Calendar = .autoupdatingCurrent
    ) -> LocalReadinessResult {
        let targetDay = calendar.startOfDay(for: targetDate)
        let sleepByDay = buildDailySleepMinutes(calendar: calendar)
        let hrvBySeries = buildDailyHRV(calendar: calendar)
        let rhrByDay = buildDailyRHR(calendar: calendar)
        return computeReadinessFromMaps(
            targetDay: targetDay,
            sleepGoalMinutes: sleepGoalMinutes,
            sleepByDay: sleepByDay,
            hrvBySeries: hrvBySeries,
            rhrByDay: rhrByDay,
            calendar: calendar
        )
    }

    private func computeReadinessFromMaps(
        targetDay: Date,
        sleepGoalMinutes: Int,
        sleepByDay: [Date: Int],
        hrvBySeries: [HRVSeriesKey: [Date: DailyHRVValue]],
        rhrByDay: [Date: DailyRHRValue],
        calendar: Calendar
    ) -> LocalReadinessResult {
        let goalHours = Double(SleepGoal(minutes: sleepGoalMinutes).minutes) / 60.0
        let window = baselineWindow(before: targetDay, calendar: calendar)

        var missing: [HealthV5MissingReason] = []

        // 1. Sleep
        let todaySleepMinutes = sleepByDay[targetDay]
        let sleepBaselineDays: Int = {
            guard let window else { return 0 }
            return sleepByDay.filter { window.contains($0.key) && $0.value > 0 }.count
        }()
        let rawSleepScore: Double? = {
            guard let mins = todaySleepMinutes, mins > 0 else {
                missing.append(.sleep)
                return nil
            }
            guard sleepBaselineDays >= Self.baselineMinDays else {
                missing.append(.unavailable)
                return nil
            }
            return Self.sleepScore(hoursAsleep: Double(mins) / 60.0, goalHours: goalHours)
        }()

        // 2. HRV (strictly separated by (deviceId, method); watch priority)
        let todayHRVCandidates: [(HRVSeriesKey, DailyHRVValue)] = hrvBySeries.compactMap { key, daily in
            guard let todayVal = daily[targetDay] else { return nil }
            return (key, todayVal)
        }.sorted { lhs, rhs in
            if lhs.1.isWatch != rhs.1.isWatch { return lhs.1.isWatch && !rhs.1.isWatch }
            if lhs.0.deviceId != rhs.0.deviceId { return lhs.0.deviceId < rhs.0.deviceId }
            return lhs.0.method.rawValue < rhs.0.method.rawValue
        }

        let selectedHRV = todayHRVCandidates.first
        let hrvBaselineVals: [Double] = {
            guard let selectedHRV, let window, let series = hrvBySeries[selectedHRV.0] else { return [] }
            return series.filter { window.contains($0.key) }.map(\.value.valueMs)
        }()
        let hrvBaselineDays = hrvBaselineVals.count
        let hrvBaselineMs = hrvBaselineDays >= Self.baselineMinDays ? Self.median(hrvBaselineVals) : nil
        let rawHRVScore: Double? = {
            guard let selectedHRV else {
                missing.append(.hrv)
                return nil
            }
            guard let baselineMs = hrvBaselineMs else {
                missing.append(.hrvBaseline)
                return nil
            }
            return Self.hrvScore(lastNightMs: selectedHRV.1.valueMs, baselineMs: baselineMs)
        }()

        // 3. RHR
        let todayRHR = rhrByDay[targetDay]
        let rhrBaselineVals: [Double] = {
            guard let window else { return [] }
            return rhrByDay.filter { window.contains($0.key) }.map(\.value.bpm)
        }()
        let rhrBaselineDays = rhrBaselineVals.count
        let rhrBaselineBpm = rhrBaselineDays >= Self.baselineMinDays ? Self.median(rhrBaselineVals) : nil
        let rawRHRScore: Double? = {
            guard let todayRHR else {
                missing.append(.restingHeartRate)
                return nil
            }
            guard let baselineBpm = rhrBaselineBpm else {
                missing.append(.restingBaseline)
                return nil
            }
            return Self.rhrScore(lastNightBpm: todayRHR.bpm, baselineBpm: baselineBpm)
        }()

        // 4. Final readiness: strictly all 3 components required, zero partial scoring
        let finalScore: Int? = {
            guard missing.isEmpty,
                  let s = rawSleepScore,
                  let h = rawHRVScore,
                  let r = rawRHRScore else { return nil }
            let weighted = min(max(0.40 * h + 0.30 * r + 0.30 * s, 0.0), 100.0)
            return Int(weighted.rounded())
        }()

        let recordedNights = min(sleepBaselineDays, hrvBaselineDays, rhrBaselineDays)
        return LocalReadinessResult(
            targetDate: targetDay,
            score: finalScore,
            sleepScore: rawSleepScore.map { Int($0.rounded()) },
            hrvScore: rawHRVScore.map { Int($0.rounded()) },
            rhrScore: rawRHRScore.map { Int($0.rounded()) },
            sleepMinutes: todaySleepMinutes,
            hrvMs: selectedHRV?.1.valueMs,
            hrvDeviceId: selectedHRV?.0.deviceId,
            hrvMethod: selectedHRV?.0.method,
            hrvBaselineMs: hrvBaselineMs,
            rhrBpm: todayRHR?.bpm,
            rhrBaselineBpm: rhrBaselineBpm,
            recordedBaselineNights: recordedNights,
            missingReasons: missing
        )
    }

    /// Builds a 90-day `VaultBackedHealthV5TrendsRepository` directly from on-device HealthKit data
    /// so offline iPhones see real readiness, sleep, HRV (SDNN/RMSSD separated), RHR, and activity
    /// trends with zero vault connection.
    func buildLocalTrendsRepository(
        through targetDate: Date,
        sleepGoalMinutes: Int = SleepGoal().minutes,
        calendar: Calendar = .autoupdatingCurrent
    ) -> VaultBackedHealthV5TrendsRepository {
        let endDay = calendar.startOfDay(for: targetDate)
        let startDay = calendar.date(byAdding: .day, value: -89, to: endDay) ?? endDay
        let sleepByDay = buildDailySleepMinutes(calendar: calendar)
        let hrvBySeries = buildDailyHRV(calendar: calendar)
        let rhrByDay = buildDailyRHR(calendar: calendar)
        let stepsByDay = buildDailySteps(calendar: calendar)
        let activeKcalByDay = buildDailyActiveKcal(calendar: calendar)
        let distanceKmByDay = buildDailyDistanceKm(calendar: calendar)

        var days: [VaultTrendsDayRecord] = []
        var readinessByDay: [Date: Double] = [:]

        for offset in -89...0 {
            guard let day = calendar.date(byAdding: .day, value: offset, to: endDay) else { continue }
            let dayStart = calendar.startOfDay(for: day)
            let readiness = computeReadinessFromMaps(
                targetDay: dayStart,
                sleepGoalMinutes: sleepGoalMinutes,
                sleepByDay: sleepByDay,
                hrvBySeries: hrvBySeries,
                rhrByDay: rhrByDay,
                calendar: calendar
            )
            if let score = readiness.score {
                readinessByDay[dayStart] = Double(score)
            }
            let hrvRecords: [VaultTrendsHRVRecord] = hrvBySeries.compactMap { key, series in
                guard let val = series[dayStart] else { return nil }
                return VaultTrendsHRVRecord(
                    deviceId: key.deviceId,
                    method: key.method.rawValue.lowercased(),
                    valueMs: val.valueMs,
                    sourceLabel: val.sourceLabel
                )
            }
            let steps = stepsByDay[dayStart]
            let strain: Double? = steps.map { Double($0) / 1000.0 }
            let record = VaultTrendsDayRecord(
                date: VaultTrendsDateFormat.formatDay(dayStart, calendar: calendar),
                readiness: readiness.score,
                sleepMinutes: sleepByDay[dayStart],
                strain: strain,
                hrv: hrvRecords,
                restingBpm: rhrByDay[dayStart]?.bpm,
                steps: steps,
                distanceKm: distanceKmByDay[dayStart],
                activeKcal: activeKcalByDay[dayStart]
            )
            days.append(record)
        }

        let window = baselineWindow(before: endDay, calendar: calendar)
        let baselineFrom = window.map { VaultTrendsDateFormat.formatDay($0.lowerBound, calendar: calendar) }
            ?? VaultTrendsDateFormat.formatDay(startDay, calendar: calendar)
        let baselineThrough = window.map { VaultTrendsDateFormat.formatDay($0.upperBound, calendar: calendar) }
            ?? VaultTrendsDateFormat.formatDay(endDay, calendar: calendar)

        func scalarBaseline(_ map: [Date: Double]) -> VaultTrendsScalarBaseline {
            guard let window else { return .empty() }
            let vals = map.filter { window.contains($0.key) }.map(\.value)
            let med = vals.count >= Self.baselineMinDays ? Self.median(vals) : nil
            return VaultTrendsScalarBaseline(median: med, daysCount: vals.count)
        }

        let hrvBaselines: [VaultTrendsHRVBaseline] = hrvBySeries.map { key, series in
            let vals = window.map { w in series.filter { w.contains($0.key) }.map(\.value.valueMs) } ?? []
            let med = vals.count >= Self.baselineMinDays ? Self.median(vals) : nil
            let label = series.values.first?.sourceLabel ?? key.deviceId
            return VaultTrendsHRVBaseline(
                deviceId: key.deviceId,
                method: key.method.rawValue.lowercased(),
                sourceLabel: label,
                medianMs: med,
                daysCount: vals.count
            )
        }

        let baselines = VaultTrendsBaselines(
            from: baselineFrom,
            through: baselineThrough,
            readiness: scalarBaseline(readinessByDay),
            sleepMinutes: scalarBaseline(sleepByDay.mapValues(Double.init)),
            strain: scalarBaseline(stepsByDay.mapValues { Double($0) / 1000.0 }),
            restingBpm: scalarBaseline(rhrByDay.mapValues(\.bpm)),
            hrv: hrvBaselines
        )

        let response = VaultTrendsResponse(
            vaultRevision: 0,
            readOnlyHealth: true,
            from: VaultTrendsDateFormat.formatDay(startDay, calendar: calendar),
            through: VaultTrendsDateFormat.formatDay(endDay, calendar: calendar),
            tzOffsetMinutes: calendar.timeZone.secondsFromGMT(for: endDay) / 60,
            sleepGoalHours: Double(SleepGoal(minutes: sleepGoalMinutes).minutes) / 60.0,
            isEstimate: true,
            days: days,
            baselines: baselines
        )
        return VaultBackedHealthV5TrendsRepository(response: response, calendar: calendar)
    }
}

// MARK: - Persistence & Vault E2EE Sync Driver

/// Durable on-device file store for `LocalHealthStoreData` (excluded from iCloud/OS backup).
struct LocalHealthStorePersistence: Sendable {
    let url: URL

    static var application: LocalHealthStorePersistence {
        LocalHealthStorePersistence(
            url: URL.applicationSupportDirectory.appending(path: "HearthFit/local-health-store-v1.json")
        )
    }

    func load() -> LocalHealthStoreData {
        guard let data = try? Data(contentsOf: url),
              let decoded = try? JSONDecoder().decode(LocalHealthStoreData.self, from: data),
              decoded.schemaVersion == LocalHealthStoreData.currentSchemaVersion else {
            return LocalHealthStoreData()
        }
        return decoded
    }

    func save(_ store: LocalHealthStoreData) throws {
        var dir = url.deletingLastPathComponent()
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try? dir.setResourceValues(values)

        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        let data = try encoder.encode(store)
        #if os(iOS)
        try data.write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        #else
        try data.write(to: url, options: [.atomic])
        #endif
        var fileURL = url
        try? fileURL.setResourceValues(values)
    }

    func clear() {
        try? FileManager.default.removeItem(at: url)
    }
}

/// Syncs locally cached Apple Health observations to a paired Mac Vault using the existing
/// mandatory E2EE v2 `AppleHealthBatch` + `AppleVaultTransport` protocol (zero protocol changes).
enum LocalHealthVaultSyncer {
    struct SyncOutcome: Equatable, Sendable {
        let uploadedRecordCount: Int
        let skippedDueToConsent: Bool
    }

    static func syncPending(
        store: inout LocalHealthStoreData,
        credentials: SyncCredentials,
        transport: AppleVaultTransport? = nil,
        kinds: [AppleReadType] = AppleReadType.standard
    ) async throws -> SyncOutcome {
        let vaultKey = credentials.vaultPubkeyHex.lowercased()
        guard store.consent.localReadEnabled else {
            return SyncOutcome(uploadedRecordCount: 0, skippedDueToConsent: true)
        }
        if case .pendingAccountVault = store.consent.vaultUpload {
            _ = store.consent.vaultUpload.resolveForApprovedPairing(vaultPubkeyHex: vaultKey)
        }
        guard store.consent.allowsUpload(toVaultPubkeyHex: vaultKey) else {
            return SyncOutcome(uploadedRecordCount: 0, skippedDueToConsent: true)
        }

        let activeTransport = transport ?? AppleVaultTransport(credentials: credentials)
        var totalUploaded = 0

        for kind in kinds where kind != .route {
            let pending = store.pendingForVault(kind: kind, vaultPubkeyHex: vaultKey)
            guard !pending.observations.isEmpty || !pending.removed.isEmpty else { continue }

            var cursor = AppleCursor.start(bound: nil, previous: nil)
            if kind == .sleepAnalysis {
                cursor.sleep = store.vaultProgress[vaultKey]?.sleepIndex
            }
            let batch = try AppleHealthBatch(
                kind: kind,
                observations: pending.observations,
                removed: pending.removed,
                cursor: &cursor
            )
            if batch.count > 0 {
                try await batch.send(using: activeTransport)
                totalUploaded += batch.count
            }
            store.markUploadedToVault(
                kind: kind,
                observationIDs: pending.observations.map(\.id),
                removedIDs: pending.removed.map(\.uuidString),
                sleepIndex: kind == .sleepAnalysis ? cursor.sleep : nil,
                vaultPubkeyHex: vaultKey
            )
        }

        return SyncOutcome(uploadedRecordCount: totalUploaded, skippedDueToConsent: false)
    }
}
