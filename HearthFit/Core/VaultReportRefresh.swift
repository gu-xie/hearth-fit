import Foundation

/// Shared by all phone views. A merged-history refresh pages both endpoints
/// with explicit ranges, unlike the goal-specific 90-day dashboard requests.
@MainActor
final class VaultReportRefresh {
    enum Report { case trends, sleep, history }

    struct Request: Equatable {
        let scope: String?
        let day: String
        let offsetMinutes: Int
        let goalMinutes: Int?

        init(scope: String?, date: Date, calendar: Calendar, goalMinutes: Int? = nil) {
            self.scope = scope
            day = VaultTrendsDateFormat.formatDay(date, calendar: calendar)
            offsetMinutes = calendar.timeZone.secondsFromGMT(for: date) / 60
            self.goalMinutes = goalMinutes
        }
    }

    private struct Flight {
        let id: UUID
        let request: Request
        let task: Task<Bool, Never>
    }

    private struct Cooldown {
        let request: Request
        let until: Date
        let failures: Int
    }

    static let interval: TimeInterval = 300
    let now: () -> Date
    private var flights: [Report: Flight] = [:]
    private var cooldowns: [Report: Cooldown] = [:]
    var importing: () -> Bool = { false }
    var importingWorkouts = false
    var busy: Bool { importingWorkouts || importing() }

    init(now: @escaping () -> Date = { .now }) { self.now = now }

    func checkIdle() throws {
        try Task.checkCancellation()
        if busy { throw CancellationError() }
    }

    func reset(_ report: Report) {
        flights[report]?.task.cancel()
        cooldowns[report] = nil
    }

    func wait(for report: Report) async {
        _ = await flights[report]?.task.value
    }

    /// The importer requests fresh reports once it becomes idle. Never queue
    /// a second pass for identical callers, even while the first is suspended.
    @discardableResult
    func refresh(_ report: Report, request: Request,
                 fetch: @escaping @MainActor () async throws -> Void) -> Task<Bool, Never> {
        if busy { return Task { false } }
        let previous = flights[report]
        if let previous, !previous.task.isCancelled, previous.request == request { return previous.task }
        // Serialize a changed day/goal behind the old transport, even if it
        // ignores cancellation. The obsolete result must not update the UI.
        previous?.task.cancel()
        let id = UUID()
        let task = Task { @MainActor in
            defer { if flights[report]?.id == id { flights[report] = nil } }
            _ = await previous?.task.value
            guard !Task.isCancelled else { return false }
            let last = cooldowns[report]
            if let last, last.request.scope == request.scope, now() < last.until,
               last.failures > 0 || last.request == request {
                return last.failures == 0
            }
            do {
                try checkIdle()
                try await fetch()
                try Task.checkCancellation()
                cooldowns[report] = Cooldown(request: request, until: now().addingTimeInterval(Self.interval), failures: 0)
                return true
            } catch is CancellationError {
                return false
            } catch {
                guard !Task.isCancelled else { return false }
                // Do not wake training sync or disturb the upload retry timer.
                let failures = last?.request.scope == request.scope ? (last?.failures ?? 0) + 1 : 1
                let delay = min(1800, Self.interval * Double(1 << min(failures - 1, 3)))
                cooldowns[report] = Cooldown(request: request, until: now().addingTimeInterval(delay), failures: failures)
                return false
            }
        }
        flights[report] = Flight(id: id, request: request, task: task)
        return task
    }
}
