import Foundation

enum HistoryPhase: String, Codable, Sendable {
    case recent, history, samples, finishing, complete

    var title: String {
        switch self {
        case .recent: "Last 90 days"
        case .history: "Older history"
        case .samples: "Detailed samples"
        case .finishing: "Finishing sync"
        case .complete: "History synced"
        }
    }
}

struct BackfillLane: Hashable, Sendable {
    enum Window: String, Codable, Sendable {
        case all, recent, older, year, previous, archive
        func bounds(pivot: Date) -> (start: Date?, end: Date?) {
            func ago(_ days: Int) -> Date { pivot.addingTimeInterval(-Double(days) * 86400) }
            switch self {
            case .all: return (nil, nil)
            case .recent: return (ago(90), nil)
            case .older: return (nil, ago(90))
            case .year: return (ago(365), ago(90))
            case .previous: return (ago(1095), ago(365))
            case .archive: return (nil, ago(1095))
            }
        }
    }
    let kind: AppleReadType
    let window: Window

    static func raw(_ kind: AppleReadType) -> Bool {
        kind == .heartRate || kind.family == "activity_samples"
    }

    static func phases(_ kinds: [AppleReadType]) -> [(HistoryPhase, [BackfillLane])] {
        let priority: [AppleReadType] = [.workout, .sleepAnalysis, .restingHeartRate,
                                        .heartRateVariabilitySDNN, .heartRateVariabilityRMSSD]
        let first = priority.filter(kinds.contains) + kinds.filter { !priority.contains($0) && !raw($0) }
        let rawKinds = kinds.filter(raw)
        return [(.recent, first.map { Self(kind: $0, window: .recent) }),
                (.history, first.map { Self(kind: $0, window: .older) }),
                (.samples, rawKinds.map { Self(kind: $0, window: .recent) }),
                (.samples, [Window.year, .previous, .archive].flatMap { window in
                    rawKinds.map { Self(kind: $0, window: window) }
                })]
    }

    static func pageSize(_ kind: AppleReadType) -> Int {
        // Route geometry keeps its separate foreground-only protocol.
        if kind == .route { return 250 }
        return raw(kind) ? 4000 : 2000
    }
}

/// One protected replacement per receipt, including both sleep windows' shared aliases.
/// Each lane is ordered. Other lanes may finish while this one awaits a response.
struct HistoryLedger: Codable, Sendable {
    let pivot: Date
    let bound: Date?
    var windows: [String: AppleCursor] = [:]
    var sleep: AppleSleepIndex?
    var indexFinalized: Bool?

    func cursor(_ window: BackfillLane.Window) -> AppleCursor {
        var cursor = windows[window.rawValue] ?? AppleCursor.fullHistory(bound: bound, previous: nil)
        if let lower = window.bounds(pivot: pivot).start { cursor.since = max(lower, cursor.since) }
        cursor.sleep = sleep
        return cursor
    }

    mutating func commit(_ cursor: AppleCursor, for window: BackfillLane.Window) {
        var stored = cursor
        sleep = stored.sleep
        stored.sleep = nil
        windows[window.rawValue] = stored
    }

    func progress(for kind: AppleReadType) -> HistoryProgress? {
        let expected = BackfillLane.raw(kind) ? 4 : 2
        return HistoryProgress.combine(windows.values.compactMap(\.history), expected: expected)
    }

    var inventory: AppleInventory {
        windows.values.reduce(into: AppleInventory()) { $0.merge($1.inventory) }
    }
}

/// Progress is measured in complete, non-overlapping HealthKit query windows.
/// This does not require a second scan or assume an exact HealthKit row count.
struct WindowPace {
    private var start: Date?
    private var initial = 0

    mutating func estimate(done: Int, total: Int, now: Date) -> Int? {
        guard let start, done >= initial else {
            self.start = now
            initial = done
            return nil
        }
        let elapsed = now.timeIntervalSince(start)
        guard done > initial, total > done, elapsed >= 5 else { return nil }
        let remaining = elapsed * Double(total - done) / Double(done - initial)
        guard remaining.isFinite, remaining <= 604800 else { return nil }
        return max(1, Int(remaining.rounded(.up)))
    }
}

// Coalesce failures from concurrent lanes into one foreground retry. Keep
// probing at a bounded rate even when an outage outlasts the page retries.
struct BackfillRetry {
    private(set) var interrupted = false
    private var seconds = 5
    private var unavailable = false

    var message: String? {
        interrupted || unavailable ? "Relay unavailable, will retry" : nil
    }

    mutating func reportUnavailable(_ value: Bool) { unavailable = value }

    // Equal jitter spreads retries across the upper half of each interval,
    // including at the cap. Supply a fixed draw in deterministic tests.
    static func delay(milliseconds: Int, draw: Double = .random(in: 0...1)) -> Duration {
        .milliseconds(Int(Double(milliseconds) * (0.5 + draw / 2)))
    }

    mutating func interrupt() { interrupted = true }
    mutating func beginPass() { interrupted = false; unavailable = false }

    mutating func nextDelay(draw: Double = .random(in: 0...1)) -> Duration? {
        guard interrupted else {
            seconds = 5
            return nil
        }
        defer { seconds = min(120, seconds * 2) }
        return Self.delay(milliseconds: seconds * 1000, draw: draw)
    }
}

enum BackfillScheduler {
    static let foregroundLimit = 4
    static func capacity(active: Bool) -> Int { active ? foregroundLimit : 1 }

    @MainActor
    static func run(_ lanes: [BackfillLane], foreground: () -> Bool,
                    canStart: () -> Bool = { true },
                    perform: @escaping @Sendable (BackfillLane) async -> Void) async {
        await withTaskGroup(of: Void.self) { group in
            var pending = lanes.makeIterator()
            var active = 0
            while !Task.isCancelled {
                while canStart(), active < capacity(active: foreground()), let lane = pending.next() {
                    active += 1
                    group.addTask { await perform(lane) }
                }
                guard active > 0 else { break }
                await group.next()
                active -= 1
            }
            group.cancelAll()
        }
    }
}

/// Opt-in debug timing. The API accepts no labels, dates, identifiers or payloads.
enum ImportTiming: String {
    case query, convert, encode, seal, roundTrip, checkpoint

    func record(since start: ContinuousClock.Instant, count: Int) {
        #if DEBUG
        guard Self.enabled else { return }
        let elapsed = start.duration(to: .now).components
        let us = elapsed.seconds * 1_000_000 + elapsed.attoseconds / 1_000_000_000_000
        print("ImportTiming \(rawValue) count=\(count) us=\(us)")
        #endif
    }

    #if DEBUG
    private static let enabled = ProcessInfo.processInfo.environment["HEARTH_BACKFILL_TIMING"] == "1"
    #endif
}
