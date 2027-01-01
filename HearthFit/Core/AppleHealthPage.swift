import Foundation
import HealthKit

enum AppleImportError: Error { case invalidSample, interrupted, rejected }

struct AppleHealthPage: Sendable {
    func observations(for kind: AppleReadType) async throws -> [AppleObservation] {
        try samples.map { try AppleObservation(kind: kind, sample: $0) }
    }

    let samples: [HKSample]
    let removed: [UUID]
    let anchor: Data

    static func read(store: HKHealthStore, type: HKSampleType, since: Date, after: Data?, limit: Int = 250, until: Date? = nil, partitioned: Bool = false) async throws -> Self {
        let anchor = try after.flatMap {
            try NSKeyedUnarchiver.unarchivedObject(ofClass: HKQueryAnchor.self, from: $0)
        }
        let predicate = HKQuery.predicateForSamples(withStart: since, end: until, options: partitioned ? .strictStartDate : [])
        return try await withCheckedThrowingContinuation { continuation in
            let query = HKAnchoredObjectQuery(type: type, predicate: predicate, anchor: anchor, limit: limit) {
                _, additions, deletions, next, error in
                do {
                    if let error { throw error }
                    guard let next else { throw AppleImportError.interrupted }
                    let bytes = try NSKeyedArchiver.archivedData(withRootObject: next, requiringSecureCoding: true)
                    continuation.resume(returning: Self(samples: additions ?? [],
                                                        removed: deletions?.map(\.uuid) ?? [], anchor: bytes))
                } catch { continuation.resume(throwing: error) }
            }
            store.execute(query)
        }
    }
}

struct AppleCursor: Codable {
    static let currentCardioBackfillVersion = CardioWorkoutBackfill.currentVersion

    var since: Date
    var anchor: Data?
    var inventory = AppleInventory()
    var recount = false
    var sleep: AppleSleepIndex?
    var routeParents: [String: String]?
    var cardioBackfillVersion: Int?

    // Absent on legacy 91-day and local-only cursors. Keep progress in the
    // same atomic write as the HealthKit anchor, never in a second ledger.
    var history: HistoryProgress?

    static func fullHistory(bound: Date?, previous: Self?) -> Self {
        if let previous, previous.history != nil, previous.bound == bound { return previous }
        var cursor = Self(since: bound ?? .distantPast, bound: bound)
        // Keep aliases and route links so corrections to a pre-upgrade night
        // or route retain the same origin on replay.
        cursor.sleep = previous?.sleep
        cursor.routeParents = previous?.routeParents
        return cursor
    }

    mutating func acknowledge(anchor: Data, count: Int, kind: AppleReadType) {
        self.anchor = anchor
        if history?.finished == false {
            history?.acknowledge(count)
            if count == 0 { markCardioBackfillComplete(for: kind) }
        }
    }

    static func start(now: Date = Date(), bound: Date?, previous: Self?) -> Self {
        let initial = now.addingTimeInterval(-91 * 86400)
        // Anchors are only valid for a stable predicate. Replay on expanded access.
        let start = max(initial, bound ?? .distantPast)
        if let previous, previous.bound == bound { return previous }
        return Self(since: start, bound: bound)
    }

    static func requiresCardioBackfill(for kind: AppleReadType) -> Bool {
        switch kind {
        case .workout, .activeEnergyBurned, .basalEnergyBurned, .heartRate: true
        default: false
        }
    }

    /// Resets the HealthKit anchor once for pre-backfill cursors so already-imported
    /// workouts, calories, and heart-rate samples are re-read and pushed to the vault
    /// without manual re-import. Idempotent once `cardioBackfillVersion` is stamped.
    @discardableResult
    mutating func prepareOneTimeCardioBackfill(for kind: AppleReadType) -> Bool {
        guard history == nil, Self.requiresCardioBackfill(for: kind),
              (cardioBackfillVersion ?? 0) < Self.currentCardioBackfillVersion else {
            return false
        }
        anchor = nil
        recount = true
        return true
    }

    mutating func markCardioBackfillComplete(for kind: AppleReadType) {
        guard Self.requiresCardioBackfill(for: kind) else { return }
        cardioBackfillVersion = Self.currentCardioBackfillVersion
    }

    private var bound: Date?
}

struct HistoryProgress: Codable, Equatable, Sendable {
    private(set) var completed = 0
    private(set) var total: Int
    private(set) var finished = false
    private(set) var phase: HistoryPhase?
    private(set) var percent: Int?
    private(set) var etaSeconds: Int?

    static func windowed(ledgers: [AppleReadType: HistoryLedger], kinds: [AppleReadType],
                         phase: HistoryPhase, queueReady: Bool, pace: inout WindowPace, now: Date) -> Self? {
        guard !kinds.isEmpty else { return nil }
        let stages = BackfillLane.phases(kinds)
        let lanes = stages.flatMap(\.1)
        let receipts = lanes.compactMap { ledgers[$0.kind]?.windows[$0.window.rawValue]?.history }
        let count = receipts.reduce(0) { $0 + $1.completed }
        let done = receipts.filter(\.finished).count
        // Reaching the end of the scheduler does not prove that each lane
        // reached an empty anchored read. Failed or missing windows stay open.
        let unfinished = stages.first { _, lanes in
            lanes.contains { ledgers[$0.kind]?.windows[$0.window.rawValue]?.history?.finished != true }
        }?.0
        let current = phase == .finishing ? unfinished ?? .finishing : phase
        let finished = queueReady && done == lanes.count
        let eta = pace.estimate(done: done, total: lanes.count, now: now)
        return Self(completed: count, total: count, finished: finished,
                    phase: finished ? .complete : current,
                    percent: finished ? 100 : min(99, done * 100 / lanes.count),
                    etaSeconds: finished ? nil : eta)
    }

    mutating func acknowledge(_ count: Int) {
        guard !finished else { return }
        completed += count
        // The store can change between counting and reading. Only an empty
        // anchored page proves we have reached the current end of the stream.
        finished = count == 0
        total = finished ? completed : max(total, completed)
    }

    static func combine(_ active: [Self], expected: Int) -> Self? {
        guard !active.isEmpty else { return nil }
        return Self(completed: active.reduce(0) { $0 + $1.completed },
                    total: active.reduce(0) { $0 + $1.total },
                    finished: active.count == expected && active.allSatisfy(\.finished))
    }

    static func aggregate(_ streams: [AppleReadType: Self], kinds: [AppleReadType], queueReady: Bool = true) -> Self? {
        guard !kinds.isEmpty, kinds.allSatisfy({ streams[$0] != nil }) else { return nil }
        let active = kinds.compactMap { streams[$0] }
        return Self(completed: active.reduce(0) { $0 + $1.completed },
                    total: active.reduce(0) { $0 + $1.total },
                    finished: queueReady && active.allSatisfy(\.finished))
    }
}
