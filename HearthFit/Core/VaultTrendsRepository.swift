import Foundation
import PulseBridgeKit

// MARK: - Vault 90-Day Trends Wire Models (GET /api/v1/sync/canonical/trends)

struct VaultTrendsHRVRecord: Decodable, Equatable, Sendable {
    let deviceId: String
    let method: String
    let valueMs: Double
    let sourceLabel: String

    enum CodingKeys: String, CodingKey {
        case deviceId = "device_id"
        case method
        case valueMs = "value_ms"
        case sourceLabel = "source_label"
    }

    init(deviceId: String, method: String, valueMs: Double, sourceLabel: String) {
        self.deviceId = deviceId
        self.method = method
        self.valueMs = valueMs
        self.sourceLabel = sourceLabel
    }
}

struct VaultTrendsDayRecord: Decodable, Equatable, Sendable {
    let date: String
    let readiness: Int?
    let sleepMinutes: Int?
    let strain: Double?
    let hrv: [VaultTrendsHRVRecord]
    let restingBpm: Double?
    let steps: Int?
    let distanceKm: Double?
    let activeKcal: Double?

    enum CodingKeys: String, CodingKey {
        case date
        case readiness
        case sleepMinutes = "sleep_minutes"
        case strain
        case hrv
        case restingBpm = "resting_bpm"
        case steps
        case distanceKm = "distance_km"
        case activeKcal = "active_kcal"
    }

    init(
        date: String,
        readiness: Int? = nil,
        sleepMinutes: Int? = nil,
        strain: Double? = nil,
        hrv: [VaultTrendsHRVRecord] = [],
        restingBpm: Double? = nil,
        steps: Int? = nil,
        distanceKm: Double? = nil,
        activeKcal: Double? = nil
    ) {
        self.date = date
        self.readiness = readiness
        self.sleepMinutes = sleepMinutes
        self.strain = strain
        self.hrv = hrv
        self.restingBpm = restingBpm
        self.steps = steps
        self.distanceKm = distanceKm
        self.activeKcal = activeKcal
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        date = try container.decode(String.self, forKey: .date)
        readiness = try container.decodeIfPresent(Int.self, forKey: .readiness)
        sleepMinutes = try container.decodeIfPresent(Int.self, forKey: .sleepMinutes)
        strain = try container.decodeIfPresent(Double.self, forKey: .strain)
        hrv = try container.decodeIfPresent([VaultTrendsHRVRecord].self, forKey: .hrv) ?? []
        restingBpm = try container.decodeIfPresent(Double.self, forKey: .restingBpm)
        steps = try container.decodeIfPresent(Int.self, forKey: .steps)
        distanceKm = try container.decodeIfPresent(Double.self, forKey: .distanceKm)
        activeKcal = try container.decodeIfPresent(Double.self, forKey: .activeKcal)
    }

    /// True when the Vault calendar slot has no readings for any metric.
    /// Measured zeros (`0` / `0.0`) are non-nil and therefore NOT empty.
    var isEmpty: Bool {
        readiness == nil
            && sleepMinutes == nil
            && strain == nil
            && hrv.isEmpty
            && restingBpm == nil
            && steps == nil
            && distanceKm == nil
            && activeKcal == nil
    }

    func toHealthDay() -> HealthDay {
        var hrvMap: [HRVKey: Int] = [:]
        for entry in hrv {
            guard entry.valueMs.isFinite, entry.valueMs > 0 else { continue }
            let method: HRVKey.Method? = switch entry.method.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() {
            case "sdnn": .sdnn
            case "rmssd": .rmssd
            default: nil
            }
            guard let method, !entry.deviceId.isEmpty else { continue }
            let rounded = Int(entry.valueMs.rounded())
            guard rounded > 0 else { continue }
            hrvMap[HRVKey(deviceID: entry.deviceId, method: method)] = rounded
        }
        return HealthDay(
            hrv: hrvMap,
            restingBPM: restingBpm.flatMap { ($0.isFinite && $0 > 0) ? Int($0.rounded()) : nil },
            sleepMinutes: sleepMinutes.flatMap { $0 > 0 ? $0 : nil },
            steps: steps.flatMap { $0 >= 0 ? $0 : nil },
            load: strain.flatMap { ($0.isFinite && $0 >= 0) ? $0 : nil },
            readiness: readiness.flatMap { (0...100).contains($0) ? $0 : nil },
            distanceKm: distanceKm.flatMap { ($0.isFinite && $0 >= 0) ? $0 : nil },
            activeKcal: activeKcal.flatMap { ($0.isFinite && $0 >= 0) ? Int($0.rounded()) : nil }
        )
    }
}

struct VaultTrendsScalarBaseline: Decodable, Equatable, Sendable {
    static let defaultMinDays = 7

    let median: Double?
    let daysCount: Int
    let minDays: Int
    let daysNeeded: Int

    enum CodingKeys: String, CodingKey {
        case median
        case daysCount = "days_count"
        case minDays = "min_days"
        case daysNeeded = "days_needed"
    }

    init(
        median: Double? = nil,
        daysCount: Int = 0,
        minDays: Int = VaultTrendsScalarBaseline.defaultMinDays,
        daysNeeded: Int? = nil
    ) {
        let clampedMin = max(minDays, VaultTrendsScalarBaseline.defaultMinDays)
        let clampedCount = max(0, daysCount)
        self.median = median.flatMap { $0.isFinite ? $0 : nil }
        self.daysCount = clampedCount
        self.minDays = clampedMin
        self.daysNeeded = daysNeeded.map { max(0, $0) } ?? max(0, clampedMin - clampedCount)
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        let rawMedian = try container.decodeIfPresent(Double.self, forKey: .median)
        let rawDaysCount = try container.decodeIfPresent(Int.self, forKey: .daysCount) ?? 0
        let rawMinDays = try container.decodeIfPresent(Int.self, forKey: .minDays) ?? Self.defaultMinDays
        let rawDaysNeeded = try container.decodeIfPresent(Int.self, forKey: .daysNeeded)
        self.init(
            median: rawMedian,
            daysCount: rawDaysCount,
            minDays: rawMinDays,
            daysNeeded: rawDaysNeeded
        )
    }

    static func empty(minDays: Int = VaultTrendsScalarBaseline.defaultMinDays) -> Self {
        let required = max(minDays, defaultMinDays)
        return Self(median: nil, daysCount: 0, minDays: required, daysNeeded: required)
    }
}

struct VaultTrendsHRVBaseline: Decodable, Equatable, Sendable {
    let deviceId: String
    let method: String
    let sourceLabel: String
    let medianMs: Double?
    let daysCount: Int
    let minDays: Int
    let daysNeeded: Int

    enum CodingKeys: String, CodingKey {
        case deviceId = "device_id"
        case method
        case sourceLabel = "source_label"
        case medianMs = "median_ms"
        case daysCount = "days_count"
        case minDays = "min_days"
        case daysNeeded = "days_needed"
    }

    init(
        deviceId: String,
        method: String,
        sourceLabel: String = "",
        medianMs: Double? = nil,
        daysCount: Int = 0,
        minDays: Int = VaultTrendsScalarBaseline.defaultMinDays,
        daysNeeded: Int? = nil
    ) {
        let clampedMin = max(minDays, VaultTrendsScalarBaseline.defaultMinDays)
        let clampedCount = max(0, daysCount)
        self.deviceId = deviceId
        self.method = method
        self.sourceLabel = sourceLabel
        self.medianMs = medianMs.flatMap { $0.isFinite ? $0 : nil }
        self.daysCount = clampedCount
        self.minDays = clampedMin
        self.daysNeeded = daysNeeded.map { max(0, $0) } ?? max(0, clampedMin - clampedCount)
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        let deviceId = try container.decode(String.self, forKey: .deviceId)
        let method = try container.decode(String.self, forKey: .method)
        let sourceLabel = try container.decodeIfPresent(String.self, forKey: .sourceLabel) ?? ""
        let medianMs = try container.decodeIfPresent(Double.self, forKey: .medianMs)
        let daysCount = try container.decodeIfPresent(Int.self, forKey: .daysCount) ?? 0
        let minDays = try container.decodeIfPresent(Int.self, forKey: .minDays) ?? VaultTrendsScalarBaseline.defaultMinDays
        let daysNeeded = try container.decodeIfPresent(Int.self, forKey: .daysNeeded)
        self.init(
            deviceId: deviceId,
            method: method,
            sourceLabel: sourceLabel,
            medianMs: medianMs,
            daysCount: daysCount,
            minDays: minDays,
            daysNeeded: daysNeeded
        )
    }

    var scalarBaseline: VaultTrendsScalarBaseline {
        VaultTrendsScalarBaseline(
            median: medianMs,
            daysCount: daysCount,
            minDays: minDays,
            daysNeeded: daysNeeded
        )
    }
}

struct VaultTrendsBaselines: Decodable, Equatable, Sendable {
    let windowDays: Int
    let minDays: Int
    let from: String
    let through: String
    let readiness: VaultTrendsScalarBaseline
    let sleepMinutes: VaultTrendsScalarBaseline
    let strain: VaultTrendsScalarBaseline
    let restingBpm: VaultTrendsScalarBaseline
    let hrv: [VaultTrendsHRVBaseline]

    enum CodingKeys: String, CodingKey {
        case windowDays = "window_days"
        case minDays = "min_days"
        case from
        case through
        case readiness
        case sleepMinutes = "sleep_minutes"
        case strain
        case restingBpm = "resting_bpm"
        case hrv
    }

    init(
        windowDays: Int = 28,
        minDays: Int = VaultTrendsScalarBaseline.defaultMinDays,
        from: String,
        through: String,
        readiness: VaultTrendsScalarBaseline = .empty(),
        sleepMinutes: VaultTrendsScalarBaseline = .empty(),
        strain: VaultTrendsScalarBaseline = .empty(),
        restingBpm: VaultTrendsScalarBaseline = .empty(),
        hrv: [VaultTrendsHRVBaseline] = []
    ) {
        self.windowDays = windowDays
        self.minDays = max(minDays, VaultTrendsScalarBaseline.defaultMinDays)
        self.from = from
        self.through = through
        self.readiness = readiness
        self.sleepMinutes = sleepMinutes
        self.strain = strain
        self.restingBpm = restingBpm
        self.hrv = hrv
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        let windowDays = try container.decodeIfPresent(Int.self, forKey: .windowDays) ?? 28
        let minDays = try container.decodeIfPresent(Int.self, forKey: .minDays) ?? VaultTrendsScalarBaseline.defaultMinDays
        let from = try container.decode(String.self, forKey: .from)
        let through = try container.decode(String.self, forKey: .through)
        let readiness = try container.decodeIfPresent(VaultTrendsScalarBaseline.self, forKey: .readiness) ?? .empty(minDays: minDays)
        let sleepMinutes = try container.decodeIfPresent(VaultTrendsScalarBaseline.self, forKey: .sleepMinutes) ?? .empty(minDays: minDays)
        let strain = try container.decodeIfPresent(VaultTrendsScalarBaseline.self, forKey: .strain) ?? .empty(minDays: minDays)
        let restingBpm = try container.decodeIfPresent(VaultTrendsScalarBaseline.self, forKey: .restingBpm) ?? .empty(minDays: minDays)
        let hrv = try container.decodeIfPresent([VaultTrendsHRVBaseline].self, forKey: .hrv) ?? []
        self.init(
            windowDays: windowDays,
            minDays: minDays,
            from: from,
            through: through,
            readiness: readiness,
            sleepMinutes: sleepMinutes,
            strain: strain,
            restingBpm: restingBpm,
            hrv: hrv
        )
    }
}

struct VaultTrendsResponse: Decodable, Equatable, Sendable {
    let vaultRevision: Int64
    let readOnlyHealth: Bool
    let from: String
    let through: String
    let tzOffsetMinutes: Int
    let sleepGoalHours: Double
    let isEstimate: Bool
    let days: [VaultTrendsDayRecord]
    let baselines: VaultTrendsBaselines?

    enum CodingKeys: String, CodingKey {
        case vaultRevision = "vault_revision"
        case readOnlyHealth = "read_only_health"
        case from
        case through
        case tzOffsetMinutes = "tz_offset_minutes"
        case sleepGoalHours = "sleep_goal_hours"
        case isEstimate = "is_estimate"
        case days
        case baselines
    }

    init(
        vaultRevision: Int64,
        readOnlyHealth: Bool = true,
        from: String,
        through: String,
        tzOffsetMinutes: Int = 0,
        sleepGoalHours: Double = 8.0,
        isEstimate: Bool = true,
        days: [VaultTrendsDayRecord],
        baselines: VaultTrendsBaselines? = nil
    ) {
        self.vaultRevision = vaultRevision
        self.readOnlyHealth = readOnlyHealth
        self.from = from
        self.through = through
        self.tzOffsetMinutes = tzOffsetMinutes
        self.sleepGoalHours = sleepGoalHours
        self.isEstimate = isEstimate
        self.days = days
        self.baselines = baselines
    }
}

// MARK: - Errors & Transport Protocol

enum VaultTrendsError: Error, LocalizedError, Equatable, Sendable {
    case invalidRequest
    case unauthorized(Int)
    case vaultPaused
    case httpStatus(Int)
    case invalidResponse

    var errorDescription: String? {
        switch self {
        case .invalidRequest:
            return "Invalid vault trends request."
        case .unauthorized:
            return "Vault device authorization failed. Re-pair your local vault to refresh trends."
        case .vaultPaused:
            return "Local vault sync is paused right now."
        case .httpStatus:
            return "Can't reach your Mac vault to refresh 90-day trends."
        case .invalidResponse:
            return "Received an invalid trends response from your local vault."
        }
    }
}

protocol VaultTrendsFetching: Sendable {
    func fetchTrends(
        through date: Date,
        days: Int,
        calendar: Calendar,
        sleepGoalHours: Double
    ) async throws -> VaultTrendsResponse
}

/// Device-authenticated, mandatory sender-authenticated v2 E2EE client for
/// `GET /api/v1/sync/canonical/trends`. Never accepts plaintext JSON responses.
struct PairedVaultTrendsClient: VaultTrendsFetching, Sendable {
    typealias Transport = @Sendable (URLRequest) async throws -> (Data, URLResponse)

    static let canonicalPath = "/api/v1/sync/canonical/trends"
    private static let e2eeContentType = "application/vnd.pulsebridge.e2ee+json"

    let credentials: SyncCredentials
    var send: Transport

    init(
        credentials: SyncCredentials,
        send: @escaping Transport = { try await URLSession.shared.data(for: $0) }
    ) {
        self.credentials = credentials
        self.send = send
    }

    func fetchTrends(
        through date: Date,
        days: Int = 90,
        calendar: Calendar,
        sleepGoalHours: Double = 8.0
    ) async throws -> VaultTrendsResponse {
        let clampedDays = min(max(days, 1), 90)
        let throughString = VaultTrendsDateFormat.formatDay(date, calendar: calendar)
        let tzOffset = Self.clampedTZOffsetMinutes(for: date, calendar: calendar)
        let goal = (sleepGoalHours.isFinite && sleepGoalHours > 0) ? sleepGoalHours : 8.0

        return try await executeRequest(queryItems: [
            URLQueryItem(name: "through", value: throughString),
            URLQueryItem(name: "days", value: String(clampedDays)),
            URLQueryItem(name: "tz_offset_minutes", value: String(tzOffset)),
            URLQueryItem(name: "sleep_goal_hours", value: Self.formatSleepGoal(goal))
        ])
    }

    func fetchTrends(
        from startDate: Date,
        through endDate: Date,
        calendar: Calendar,
        sleepGoalHours: Double = 8.0
    ) async throws -> VaultTrendsResponse {
        let startDay = calendar.startOfDay(for: startDate)
        let endDay = calendar.startOfDay(for: endDate)
        guard startDay <= endDay else {
            throw VaultTrendsError.invalidRequest
        }
        let spanDays = (calendar.dateComponents([.day], from: startDay, to: endDay).day ?? -1) + 1
        guard (1...90).contains(spanDays) else {
            throw VaultTrendsError.invalidRequest
        }
        let fromString = VaultTrendsDateFormat.formatDay(startDay, calendar: calendar)
        let throughString = VaultTrendsDateFormat.formatDay(endDay, calendar: calendar)
        let tzOffset = Self.clampedTZOffsetMinutes(for: endDay, calendar: calendar)
        let goal = (sleepGoalHours.isFinite && sleepGoalHours > 0) ? sleepGoalHours : 8.0

        return try await executeRequest(queryItems: [
            URLQueryItem(name: "from", value: fromString),
            URLQueryItem(name: "through", value: throughString),
            URLQueryItem(name: "tz_offset_minutes", value: String(tzOffset)),
            URLQueryItem(name: "sleep_goal_hours", value: Self.formatSleepGoal(goal))
        ])
    }

    private func executeRequest(queryItems: [URLQueryItem]) async throws -> VaultTrendsResponse {
        guard VaultEndpointPolicy.isAllowedBaseURL(credentials.baseURL),
              !credentials.deviceToken.isEmpty
        else {
            throw VaultTrendsError.invalidRequest
        }

        let url = credentials.baseURL
            .appending(path: Self.canonicalPath)
            .appending(queryItems: queryItems)
        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData)
        request.httpMethod = "GET"
        request.setValue("Bearer " + credentials.transportBearer, forHTTPHeaderField: "Authorization")
        request.setValue("1", forHTTPHeaderField: "x-pulsebridge-e2ee")
        request.setValue(Self.e2eeContentType, forHTTPHeaderField: "Accept")

        let (data, response) = try await send(request)
        guard let http = response as? HTTPURLResponse else {
            throw VaultTrendsError.invalidResponse
        }
        switch http.statusCode {
        case 200:
            break
        case 401, 403:
            throw VaultTrendsError.unauthorized(http.statusCode)
        case 503:
            throw VaultTrendsError.vaultPaused
        default:
            throw VaultTrendsError.httpStatus(http.statusCode)
        }

        let envelope: E2EEEnvelope
        let plaintext: Data
        do {
            envelope = try JSONDecoder().decode(E2EEEnvelope.self, from: data)
            plaintext = try E2EECrypto.openAuthenticated(
                recipientPrivateKey: credentials.devicePrivateKey,
                expectedSenderPubkeyHex: credentials.vaultPubkeyHex,
                method: "GET",
                path: Self.canonicalPath,
                envelope: envelope
            )
        } catch {
            throw VaultTrendsError.invalidResponse
        }

        let decoded: VaultTrendsResponse
        do {
            decoded = try JSONDecoder().decode(VaultTrendsResponse.self, from: plaintext)
        } catch {
            throw VaultTrendsError.invalidResponse
        }

        guard VaultTrendsDateFormat.parseDayComponents(decoded.from) != nil,
              VaultTrendsDateFormat.parseDayComponents(decoded.through) != nil,
              decoded.days.allSatisfy({ VaultTrendsDateFormat.parseDayComponents($0.date) != nil }),
              decoded.baselines.map({
                  VaultTrendsDateFormat.parseDayComponents($0.from) != nil
                      && VaultTrendsDateFormat.parseDayComponents($0.through) != nil
              }) ?? true
        else {
            throw VaultTrendsError.invalidResponse
        }
        return decoded
    }

    private static func clampedTZOffsetMinutes(for date: Date, calendar: Calendar) -> Int {
        let minutes = calendar.timeZone.secondsFromGMT(for: date) / 60
        return min(max(minutes, -840), 840)
    }

    private static func formatSleepGoal(_ hours: Double) -> String {
        String(format: "%.2f", locale: Locale(identifier: "en_US_POSIX"), hours)
    }
}

// MARK: - Date Formatting Helpers (DST-safe Calendar Days)

enum VaultTrendsDateFormat {
    static func formatDay(_ date: Date, calendar: Calendar) -> String {
        let components = calendar.dateComponents([.year, .month, .day], from: date)
        return String(
            format: "%04d-%02d-%02d",
            components.year ?? 0,
            components.month ?? 0,
            components.day ?? 0
        )
    }

    static func parseDayComponents(_ raw: String) -> DateComponents? {
        let parts = raw.split(separator: "-", omittingEmptySubsequences: false)
        guard parts.count == 3,
              parts[0].count == 4, parts[1].count == 2, parts[2].count == 2,
              let year = Int(parts[0]),
              let month = Int(parts[1]),
              let day = Int(parts[2]),
              (1...12).contains(month),
              (1...31).contains(day)
        else {
            return nil
        }
        var utc = Calendar(identifier: .gregorian)
        utc.timeZone = TimeZone(secondsFromGMT: 0)!
        guard let checkDate = utc.date(from: DateComponents(year: year, month: month, day: day)) else {
            return nil
        }
        let check = utc.dateComponents([.year, .month, .day], from: checkDate)
        guard check.year == year, check.month == month, check.day == day else {
            return nil
        }
        return DateComponents(year: year, month: month, day: day)
    }

    static func parseDay(_ raw: String, calendar: Calendar) -> Date? {
        guard let components = parseDayComponents(raw),
              let date = calendar.date(from: components)
        else {
            return nil
        }
        return calendar.startOfDay(for: date)
    }

    static func chartLabel(for date: Date, calendar: Calendar) -> String {
        let formatter = DateFormatter()
        formatter.calendar = calendar
        formatter.timeZone = calendar.timeZone
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.dateFormat = "MMM d"
        return formatter.string(from: date)
    }
}

// MARK: - Shared Trends & Baseline Copy (Aligned Across iOS, Duo & Android)

enum HealthTrendsCopy {
    static let unpairedSubtitle = "Link your local vault to see 7D, 30D, and 90D trends"
    static let offlineSubtitle = "Can't reach your Mac vault"
    static let offlineSavedSubtitle = "Can't reach your Mac vault · showing saved history"
    static let baselinesReadySubtitle = "28-day baselines from local history on Mac"
    static let historyOnlySubtitle = "7D, 30D, and 90D history from your Mac vault"

    static func subtitle(
        connection: HealthV5ConnectionState,
        loadState: HealthV5TrendsLoadState,
        window: HealthV5TrendsWindow
    ) -> String {
        if connection == .notLinked || loadState == .unpaired {
            return unpairedSubtitle
        }
        if connection == .offline {
            return window.hasAnyData ? offlineSavedSubtitle : offlineSubtitle
        }
        if case .failed = loadState {
            return window.hasAnyData ? offlineSavedSubtitle : offlineSubtitle
        }
        return window.hasAnyBaseline ? baselinesReadySubtitle : historyOnlySubtitle
    }

    static func buildingBaselineLine(daysNeeded: Int) -> String {
        let count = max(1, daysNeeded)
        return "\(count) more \(count == 1 ? "day" : "days") needed for usual baseline"
    }

    static func formatCompactNumber(_ value: Double) -> String {
        let rounded = (value * 10.0).rounded() / 10.0
        let whole = rounded.rounded()
        if abs(rounded - whole) < 0.05 {
            return String(Int(whole))
        }
        return String(format: "%.1f", locale: Locale(identifier: "en_US_POSIX"), rounded)
    }

    static func formatOneDecimal(_ value: Double) -> String {
        let rounded = (value * 10.0).rounded() / 10.0
        return String(format: "%.1f", locale: Locale(identifier: "en_US_POSIX"), rounded)
    }

    static func readinessBaselineLine(median: Double) -> String {
        "Usual \(formatCompactNumber(median)) (28-day median)"
    }

    static func sleepBaselineLine(medianHours: Double) -> String {
        "Usual \(formatOneDecimal(medianHours))h (28-day median)"
    }

    static func activityLoadBaselineLine(median: Double) -> String {
        "Usual \(formatOneDecimal(median)) (28-day median)"
    }

    static func hrvBaselineLine(medianMs: Double) -> String {
        "Usual \(formatCompactNumber(medianMs)) ms (28-day median)"
    }

    static func rhrBaselineLine(medianBpm: Double) -> String {
        "Usual \(formatCompactNumber(medianBpm)) bpm (28-day median)"
    }
}

// MARK: - Immutable Vault-Backed 90-Day Trends Repository

/// Vault-backed 90-day trends repository for production and release builds.
/// Conforms to both `HealthV5TrendsRepository` (7D/30D/90D UI windows + §14(35) dated fallback)
/// and `VaultHealthRepository` (`dailyReadings` / `trends90` with `HealthDay` records).
///
/// Invariants:
/// - Uses only the Vault's §11 28-day median baselines (excluding today, min 7 prior days).
/// - Never invents usual ranges, local window medians, or synthetic numbers.
/// - Gaps stay `nil`; measured `0` stays `0` / `0.0`.
/// - Strictly separates HRV by `(device_id, method)` — never merges SDNN and RMSSD or devices.
struct VaultBackedHealthV5TrendsRepository: HealthV5TrendsRepository, VaultHealthRepository, Equatable, Sendable {
    let vaultRevision: Int64
    let fromDateString: String
    let throughDateString: String
    let tzOffsetMinutes: Int
    let sleepGoalHours: Double
    let calendar: Calendar
    let throughDate: Date
    let baselines: VaultTrendsBaselines?

    private let recordsByDay: [Date: VaultTrendsDayRecord]
    private let selectedSDNNDevice: SelectedHRVDevice?
    private let selectedRMSSDDevice: SelectedHRVDevice?

    private struct SelectedHRVDevice: Equatable, Sendable {
        let deviceId: String
        let sourceLabel: String
    }

    init(response: VaultTrendsResponse, calendar: Calendar = .autoupdatingCurrent) {
        self.vaultRevision = response.vaultRevision
        self.fromDateString = response.from
        self.throughDateString = response.through
        self.tzOffsetMinutes = response.tzOffsetMinutes
        self.sleepGoalHours = response.sleepGoalHours
        self.calendar = calendar
        self.baselines = response.baselines

        var indexed: [Date: VaultTrendsDayRecord] = [:]
        var latestDate: Date?
        for record in response.days {
            guard let day = VaultTrendsDateFormat.parseDay(record.date, calendar: calendar) else {
                continue
            }
            indexed[day] = record
            if let existing = latestDate {
                if day > existing { latestDate = day }
            } else {
                latestDate = day
            }
        }
        self.recordsByDay = indexed
        self.throughDate = VaultTrendsDateFormat.parseDay(response.through, calendar: calendar)
            ?? latestDate
            ?? calendar.startOfDay(for: Date())

        self.selectedSDNNDevice = Self.selectPrimaryHRVDevice(method: "sdnn", recordsByDay: indexed)
        self.selectedRMSSDDevice = Self.selectPrimaryHRVDevice(method: "rmssd", recordsByDay: indexed)
    }

    // MARK: VaultHealthRepository

    func dailyReadings(from start: Date, through end: Date) throws -> [Date: HealthDay] {
        let startDay = calendar.startOfDay(for: start)
        let endDay = calendar.startOfDay(for: end)
        guard startDay <= endDay else { return [:] }
        var result: [Date: HealthDay] = [:]
        for (day, record) in recordsByDay where day >= startDay && day <= endDay && !record.isEmpty {
            result[day] = record.toHealthDay()
        }
        return result
    }

    // MARK: HealthV5TrendsRepository

    func window(for range: HealthV5TrendRange) -> HealthV5TrendsWindow {
        let dayCount = range.dayCount
        let slots: [Date] = (-(dayCount - 1)...0).compactMap { offset in
            calendar.date(byAdding: .day, value: offset, to: throughDate).map {
                calendar.startOfDay(for: $0)
            }
        }
        guard !slots.isEmpty else {
            return .empty(range: range)
        }

        let slotMeta: [(day: Date, key: String, label: String, record: VaultTrendsDayRecord?)] = slots.map { day in
            (
                day: day,
                key: VaultTrendsDateFormat.formatDay(day, calendar: calendar),
                label: VaultTrendsDateFormat.chartLabel(for: day, calendar: calendar),
                record: recordsByDay[day]
            )
        }

        let readinessPoints = slotMeta.map { item in
            let value = item.record?.readiness.flatMap { (0...100).contains($0) ? Double($0) : nil }
            return HealthV5TrendPoint(id: "r-\(item.key)", label: item.label, value: value, day: item.day)
        }
        let readinessCount = readinessPoints.count { $0.value != nil }
        let readinessBaseline = Self.resolveBaseline(
            baselines?.readiness,
            validate: { $0.isFinite && (0.0...100.0).contains($0) },
            transform: { $0 },
            formatReady: HealthTrendsCopy.readinessBaselineLine(median:)
        )
        let readinessSeries = HealthV5TrendSeries(
            points: readinessPoints,
            usualRange: nil,
            usualMedian: readinessBaseline.median,
            summaryNote: readinessCount > 0 ? "\(readinessCount) \(readinessCount == 1 ? "day" : "days")" : nil,
            baselineNote: readinessBaseline.note
        )

        let sleepPoints = slotMeta.map { item in
            let value = item.record?.sleepMinutes.flatMap { $0 > 0 ? Double($0) / 60.0 : nil }
            return HealthV5TrendPoint(id: "s-\(item.key)", label: item.label, value: value, day: item.day)
        }
        let sleepCount = sleepPoints.count { $0.value != nil }
        let sleepBaseline = Self.resolveBaseline(
            baselines?.sleepMinutes,
            validate: { $0.isFinite && $0 > 0 },
            transform: { $0 / 60.0 },
            formatReady: HealthTrendsCopy.sleepBaselineLine(medianHours:)
        )
        let sleepSeries = HealthV5TrendSeries(
            points: sleepPoints,
            usualRange: nil,
            usualMedian: sleepBaseline.median,
            summaryNote: sleepCount > 0 ? "\(sleepCount) \(sleepCount == 1 ? "night" : "nights")" : nil,
            baselineNote: sleepBaseline.note
        )

        let loadPoints = slotMeta.map { item in
            let value = item.record?.strain.flatMap { ($0.isFinite && $0 >= 0) ? $0 : nil }
            return HealthV5TrendPoint(id: "l-\(item.key)", label: item.label, value: value, day: item.day)
        }
        let hasLoad = loadPoints.contains { $0.value != nil }
        let loadBaseline = Self.resolveBaseline(
            baselines?.strain,
            validate: { $0.isFinite && $0 >= 0 },
            transform: { $0 },
            formatReady: HealthTrendsCopy.activityLoadBaselineLine(median:)
        )
        let loadSeries = HealthV5TrendSeries(
            points: loadPoints,
            usualRange: nil,
            usualMedian: loadBaseline.median,
            summaryNote: hasLoad ? "Raw daily activity load" : nil,
            baselineNote: loadBaseline.note
        )

        let sdnnSeries = makeHRVSeries(
            prefix: "sdnn",
            method: "sdnn",
            displayMethod: "SDNN",
            selectedDevice: selectedSDNNDevice,
            slotMeta: slotMeta
        )

        let rmssdSeries = makeHRVSeries(
            prefix: "rmssd",
            method: "rmssd",
            displayMethod: "RMSSD",
            selectedDevice: selectedRMSSDDevice,
            slotMeta: slotMeta
        )

        let rhrPoints = slotMeta.map { item in
            let value = item.record?.restingBpm.flatMap { ($0.isFinite && $0 > 0) ? $0 : nil }
            return HealthV5TrendPoint(id: "rhr-\(item.key)", label: item.label, value: value, day: item.day)
        }
        let rhrCount = rhrPoints.count { $0.value != nil }
        let rhrBaseline = Self.resolveBaseline(
            baselines?.restingBpm,
            validate: { $0.isFinite && $0 > 0 },
            transform: { $0 },
            formatReady: HealthTrendsCopy.rhrBaselineLine(medianBpm:)
        )
        let rhrSeries = HealthV5TrendSeries(
            points: rhrPoints,
            usualRange: nil,
            usualMedian: rhrBaseline.median,
            summaryNote: rhrCount > 0 ? "\(rhrCount) \(rhrCount == 1 ? "night" : "nights")" : nil,
            baselineNote: rhrBaseline.note
        )

        return HealthV5TrendsWindow(
            range: range,
            readiness: readinessSeries,
            sleepHours: sleepSeries,
            activityLoad: loadSeries,
            hrvSDNN: sdnnSeries,
            hrvRMSSD: rmssdSeries,
            rhrBpm: rhrSeries
        )
    }

    private func makeHRVSeries(
        prefix: String,
        method: String,
        displayMethod: String,
        selectedDevice: SelectedHRVDevice?,
        slotMeta: [(day: Date, key: String, label: String, record: VaultTrendsDayRecord?)]
    ) -> HealthV5TrendSeries {
        guard let selectedDevice else { return .empty }
        let points = slotMeta.map { item -> HealthV5TrendPoint in
            let value = item.record?.hrv.first {
                $0.deviceId == selectedDevice.deviceId
                    && $0.method.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() == method
                    && $0.valueMs.isFinite
                    && $0.valueMs > 0
            }?.valueMs
            return HealthV5TrendPoint(id: "\(prefix)-\(item.key)", label: item.label, value: value, day: item.day)
        }
        guard points.contains(where: { $0.value != nil }) else {
            return .empty
        }
        let hrvScalarBaseline: VaultTrendsScalarBaseline? = baselines.map { baselines in
            if let matched = baselines.hrv.first(where: {
                $0.deviceId == selectedDevice.deviceId
                    && $0.method.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() == method
            }) {
                return matched.scalarBaseline
            }
            // Per contract-v2: device present only before through - 28 -> 0 prior days, 7 needed.
            return .empty(minDays: baselines.minDays)
        }
        let resolved = Self.resolveBaseline(
            hrvScalarBaseline,
            validate: { $0.isFinite && $0 > 0 },
            transform: { $0 },
            formatReady: HealthTrendsCopy.hrvBaselineLine(medianMs:)
        )
        let label = selectedDevice.sourceLabel.trimmingCharacters(in: .whitespacesAndNewlines)
        let note = label.isEmpty ? displayMethod : "\(label) · \(displayMethod)"
        return HealthV5TrendSeries(
            points: points,
            usualRange: nil,
            usualMedian: resolved.median,
            summaryNote: note,
            baselineNote: resolved.note
        )
    }

    private static func resolveBaseline(
        _ baseline: VaultTrendsScalarBaseline?,
        validate: (Double) -> Bool,
        transform: (Double) -> Double,
        formatReady: (Double) -> String
    ) -> (median: Double?, note: String?) {
        guard let baseline else {
            return (nil, nil)
        }
        let requiredDays = max(baseline.minDays, VaultTrendsScalarBaseline.defaultMinDays)
        if baseline.daysCount >= requiredDays,
           let rawMedian = baseline.median,
           validate(rawMedian) {
            let scaled = transform(rawMedian)
            guard scaled.isFinite else {
                return (nil, HealthTrendsCopy.buildingBaselineLine(daysNeeded: requiredDays))
            }
            return (scaled, formatReady(scaled))
        }
        let computedNeeded = max(0, requiredDays - max(0, baseline.daysCount))
        let needed = max(1, max(baseline.daysNeeded, computedNeeded))
        return (nil, HealthTrendsCopy.buildingBaselineLine(daysNeeded: needed))
    }

    /// Picks a single device per HRV method (most recently active day; deterministic tie-break
    /// by ascending `device_id`) so trends never merge different devices or methods.
    private static func selectPrimaryHRVDevice(
        method: String,
        recordsByDay: [Date: VaultTrendsDayRecord]
    ) -> SelectedHRVDevice? {
        var latestByDevice: [String: (day: Date, sourceLabel: String)] = [:]
        for (day, record) in recordsByDay {
            for entry in record.hrv {
                guard !entry.deviceId.isEmpty,
                      entry.method.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() == method,
                      entry.valueMs.isFinite,
                      entry.valueMs > 0
                else { continue }
                if let existing = latestByDevice[entry.deviceId] {
                    if day > existing.day {
                        latestByDevice[entry.deviceId] = (day, entry.sourceLabel)
                    }
                } else {
                    latestByDevice[entry.deviceId] = (day, entry.sourceLabel)
                }
            }
        }
        let best = latestByDevice.max { lhs, rhs in
            if lhs.value.day != rhs.value.day {
                return lhs.value.day < rhs.value.day
            }
            return lhs.key > rhs.key
        }
        return best.map { SelectedHRVDevice(deviceId: $0.key, sourceLabel: $0.value.sourceLabel) }
    }
}

// MARK: - Load State, Inline Empty Reasons & Release Wiring Policy

enum HealthV5TrendsLoadState: Equatable, Sendable {
    case unpaired
    case idle
    case loading
    case loaded(vaultRevision: Int64, throughDate: String)
    case failed(String)
}

struct HealthV5TrendsEmptyState: Equatable, Sendable {
    let title: String
    let detail: String
    let isLoading: Bool
    let canRetry: Bool

    static func resolve(
        connection: HealthV5ConnectionState,
        loadState: HealthV5TrendsLoadState
    ) -> Self {
        if connection == .notLinked || loadState == .unpaired {
            return Self(
                title: "Vault not paired",
                detail: "Link your local vault to see 7D, 30D, and 90D trends from your saved history.",
                isLoading: false,
                canRetry: false
            )
        }
        switch loadState {
        case .unpaired:
            return Self(
                title: "Vault not paired",
                detail: "Link your local vault to see 7D, 30D, and 90D trends from your saved history.",
                isLoading: false,
                canRetry: false
            )
        case .loading:
            return Self(
                title: "Loading trends",
                detail: "Fetching 90-day history from your paired local vault.",
                isLoading: true,
                canRetry: false
            )
        case .failed(let message):
            let trimmed = message.trimmingCharacters(in: .whitespacesAndNewlines)
            return Self(
                title: "Can't reach your Mac vault",
                detail: trimmed.isEmpty
                    ? "Connect to your local vault to refresh 90-day trends."
                    : trimmed,
                isLoading: false,
                canRetry: true
            )
        case .idle, .loaded:
            if connection == .offline {
                return Self(
                    title: HealthDetailEmptyReason.offline,
                    detail: "Connect to your local vault to refresh 90-day trends.",
                    isLoading: false,
                    canRetry: true
                )
            }
            return Self(
                title: "No trend history yet",
                detail: "7D, 30D, and 90D trends appear once your local vault records daily health history.",
                isLoading: false,
                canRetry: false
            )
        }
    }
}

/// Release-safe trends wiring resolver.
/// In Release builds, debug fixtures are compiled out completely; paired vaults always wire
/// `PairedVaultTrendsClient` and unpaired launches stay offline with zero invented numbers.
enum HealthV5TrendsWiring {
    enum Mode: Equatable, Sendable {
        case pairedVault
        case unpaired
        #if DEBUG
        case debugFixture
        #endif
    }

    static func resolveMode(
        hasPairedCredentials: Bool,
        isDebugFixtureActive: Bool = false
    ) -> Mode {
        #if DEBUG
        if isDebugFixtureActive {
            return .debugFixture
        }
        #endif
        return hasPairedCredentials ? .pairedVault : .unpaired
    }

    static func makeTrendsClient(
        credentials: SyncCredentials?,
        isDebugFixtureActive: Bool = false,
        send: @escaping PairedVaultTrendsClient.Transport = { try await URLSession.shared.data(for: $0) }
    ) -> (any VaultTrendsFetching)? {
        guard resolveMode(
            hasPairedCredentials: credentials != nil,
            isDebugFixtureActive: isDebugFixtureActive
        ) == .pairedVault,
        let credentials
        else {
            return nil
        }
        return PairedVaultTrendsClient(credentials: credentials, send: send)
    }
}
