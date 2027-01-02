import CryptoKit
import Foundation
import Observation
import PulseBridgeKit

/// Keep only the canonical winners and session summaries. Do not persist
/// attached reviews, route points, stage segments, or high-frequency samples.
struct HistoryWorkout: Codable, Equatable, Identifiable, Sendable {
    let id: String
    let title: String?
    let subtype: String
    let startMs: Int64
    let durationMs: Int64
    let primarySourceLabel: String

    var start: Date { Date(timeIntervalSince1970: Double(startMs) / 1000) }
}

struct HistorySleep: Codable, Equatable, Sendable {
    let startMs: Int64
    let endMs: Int64
    let asleepDurationMs: Int64
}

struct HistoryDay: Codable, Equatable, Identifiable, Sendable {
    let date: Date
    let summary: VaultTrendsDayRecord
    let mainSleep: HistorySleep?
    let naps: [HistorySleep]
    let workouts: [HistoryWorkout]
    var id: String { summary.date }
}

struct VaultHistory: Codable, Equatable, Sendable {
    let revision: Int64?
    let through: String
    let timeZone: String
    let days: [HistoryDay]
}

struct VaultHistoryReader: Sendable {
    let transport: AppleVaultTransport
    var calendar = Calendar(identifier: .gregorian)
    var reports: VaultReportRefresh?

    private struct Feed: Decodable {
        let vaultRevision: Int64
        let readOnlyHealth: Bool
        let canonicalWorkouts: [HistoryWorkout]
        let earliestHistoryDate: String?
    }

    private struct SleepPage: Decodable {
        struct Day: Decodable {
            let date: String
            let mainSleep: HistorySleep?
            let naps: [HistorySleep]
        }
        let vaultRevision: Int64
        let readOnlyHealth: Bool
        let from: String
        let through: String
        let days: [Day]
    }

    private func day(_ date: Date) -> String {
        VaultTrendsDateFormat.formatDay(date, calendar: calendar)
    }

    func read(through now: Date, cached: VaultHistory? = nil) async throws -> VaultHistory {
        let today = calendar.startOfDay(for: now)
        let decoder = JSONDecoder()
        decoder.keyDecodingStrategy = .convertFromSnakeCase
        let feedData = try await transport.perform(path: "/api/v1/sync/canonical/feed", query: [
            URLQueryItem(name: "date", value: day(today)),
            URLQueryItem(name: "tz_offset_minutes", value: String(calendar.timeZone.secondsFromGMT(for: today) / 60))
        ])
        let feed = try decoder.decode(Feed.self, from: feedData)
        guard feed.readOnlyHealth else { throw VaultTrendsError.invalidResponse }
        if let cached, cached.revision == feed.vaultRevision, cached.through == day(today),
           cached.timeZone == calendar.timeZone.identifier { return cached }

        // The feed's health summary is daily, but canonical_workouts already
        // covers every date. Never union it with local HealthKit workouts.
        var seen = Set<String>()
        let workouts = Dictionary(grouping: feed.canonicalWorkouts.filter { seen.insert($0.id).inserted }) {
            day($0.start)
        }
        var first = today
        if let raw = feed.earliestHistoryDate {
            guard let date = VaultTrendsDateFormat.parseDay(raw, calendar: calendar) else {
                throw VaultTrendsError.invalidResponse
            }
            first = min(first, date)
        } else {
            // Older vaults lack a cross-device lower bound. Preserve the full
            // known window and at least the existing 90-day trends view.
            first = min(cached?.days.last?.date ?? today, calendar.date(byAdding: .day, value: -89, to: today)!)
        }
        if let oldest = feed.canonicalWorkouts.map(\.start).min() {
            first = min(first, calendar.startOfDay(for: oldest))
        }

        var result: [HistoryDay] = []
        var revision: Int64? = feed.vaultRevision
        var end = today
        while end >= first {
            try Task.checkCancellation()
            let start = max(first, calendar.date(byAdding: .day, value: -89, to: end)!)
            let query = [
                URLQueryItem(name: "from", value: day(start)),
                URLQueryItem(name: "through", value: day(end)),
                URLQueryItem(name: "tz_offset_minutes", value: String(calendar.timeZone.secondsFromGMT(for: end) / 60))
            ]
            try await reports?.checkIdle()
            let trendsData = try await transport.perform(path: PairedVaultTrendsClient.canonicalPath, query: query)
            let trends = try JSONDecoder().decode(VaultTrendsResponse.self, from: trendsData)
            try await reports?.checkIdle()
            let sleepData = try await transport.perform(path: "/api/v1/sync/canonical/health/sleep", query: query)
            let sleep = try decoder.decode(SleepPage.self, from: sleepData)
            let count = (calendar.dateComponents([.day], from: start, to: end).day ?? 0) + 1
            guard trends.readOnlyHealth, sleep.readOnlyHealth,
                  trends.from == day(start), trends.through == day(end),
                  sleep.from == trends.from, sleep.through == trends.through,
                  trends.days.count == count, sleep.days.count == count else { throw VaultTrendsError.invalidResponse }
            // Another device can write during paging. Don't reuse such a
            // snapshot on the next refresh, even if the feed hasn't changed.
            if trends.vaultRevision != revision || sleep.vaultRevision != revision { revision = nil }
            for index in trends.days.indices.reversed() {
                let date = calendar.date(byAdding: .day, value: index, to: start)!
                let summary = trends.days[index]
                let sessions = sleep.days[index]
                guard summary.date == day(date), sessions.date == summary.date else {
                    throw VaultTrendsError.invalidResponse
                }
                let items = (workouts[summary.date] ?? []).sorted { $0.startMs > $1.startMs }
                guard !summary.isEmpty || sessions.mainSleep != nil || !sessions.naps.isEmpty || !items.isEmpty else { continue }
                result.append(HistoryDay(date: date, summary: summary, mainSleep: sessions.mainSleep,
                                         naps: sessions.naps, workouts: items))
            }
            end = calendar.date(byAdding: .day, value: -1, to: start)!
        }
        return VaultHistory(revision: revision, through: day(today), timeZone: calendar.timeZone.identifier, days: result)
    }
}

/// The device's ThisDeviceOnly Keychain secret never leaves the phone.
/// Use a domain-separated key bound to the pairing, independent of token rotation.
struct VaultHistoryCache {
    let file: URL
    static let application = Self(file: URL.applicationSupportDirectory.appending(path: "MergedHistory/v1.sealed"))

    private func key(_ credentials: SyncCredentials) -> SymmetricKey {
        HKDF<SHA256>.deriveKey(inputKeyMaterial: SymmetricKey(data: credentials.devicePrivateKey.rawRepresentation),
                              salt: Data(credentials.vaultPubkeyHex.lowercased().utf8),
                              info: Data(("hearthfit.history.v1:" + credentials.deviceId).utf8), outputByteCount: 32)
    }

    func load(using credentials: SyncCredentials) throws -> VaultHistory {
        let box = try AES.GCM.SealedBox(combined: Data(contentsOf: file))
        let bytes = try AES.GCM.open(box, using: key(credentials))
        return try JSONDecoder().decode(VaultHistory.self, from: bytes)
    }

    func save(_ history: VaultHistory, using credentials: SyncCredentials) throws {
        var directory = file.deletingLastPathComponent()
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        var flags = URLResourceValues()
        flags.isExcludedFromBackup = true
        try directory.setResourceValues(flags)
        let box = try AES.GCM.seal(JSONEncoder().encode(history), using: key(credentials))
        guard let bytes = box.combined else { throw CocoaError(.coderInvalidValue) }
        try bytes.write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }

    func clear() { try? FileManager.default.removeItem(at: file) }
}

@Observable @MainActor
final class VaultHistoryStore {
    private let cache: VaultHistoryCache
    private(set) var snapshot: VaultHistory?
    private(set) var unavailable = false
    private(set) var refreshing = false
    private var generation = UUID()
    private var scope: String?
    private let reports: VaultReportRefresh
    var onRevoked: (() -> Void)?

    init(cache: VaultHistoryCache = .application, reports: VaultReportRefresh = VaultReportRefresh()) {
        self.cache = cache
        self.reports = reports
    }

    func restore(using credentials: SyncCredentials) {
        let next = credentials.vaultPubkeyHex + ":" + credentials.deviceId + ":" +
            E2EECrypto.hexEncode(credentials.devicePrivateKey.publicKey.rawRepresentation)
        guard next != scope else { return }
        if scope != nil { clear() }
        scope = next
        snapshot = try? cache.load(using: credentials)
    }

    func clear() {
        generation = UUID()
        scope = nil
        reports.reset(.history)
        refreshing = false
        unavailable = false
        snapshot = nil
        cache.clear()
    }

    @discardableResult
    func refresh(using transport: AppleVaultTransport) -> Task<Bool, Never> {
        restore(using: transport.credentials)
        let token = generation
        let date = reports.now()
        let reader = VaultHistoryReader(transport: transport, reports: reports)
        let request = VaultReportRefresh.Request(scope: scope, date: date, calendar: reader.calendar)
        return reports.refresh(.history, request: request) { [self] in
            refreshing = true
            defer { if generation == token { refreshing = false } }
            do {
                let history = try await reader.read(through: date, cached: snapshot)
                try Task.checkCancellation()
                if snapshot != history {
                    try cache.save(history, using: transport.credentials)
                    snapshot = history
                }
                unavailable = false
            } catch {
                try Task.checkCancellation()
                if case SyncClientError.deviceRevoked = error {
                    clear()
                    onRevoked?()
                } else if !(error is CancellationError) {
                    unavailable = true
                }
                throw error
            }
        }
    }
}
