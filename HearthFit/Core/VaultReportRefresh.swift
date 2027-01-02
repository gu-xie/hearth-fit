import Foundation

/// Share an in-flight read only. A later request always contacts the vault.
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

    let now: () -> Date
    private var flights: [Report: Flight] = [:]
    init(now: @escaping () -> Date = { .now }) { self.now = now }

    func reset(_ report: Report) {
        flights[report]?.task.cancel()
    }

    func wait(for report: Report) async {
        _ = await flights[report]?.task.value
    }

    @discardableResult
    func refresh(_ report: Report, request: Request,
                 fetch: @escaping @MainActor () async throws -> Void) -> Task<Bool, Never> {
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
            do {
                try await fetch()
                try Task.checkCancellation()
                return true
            } catch { return false }
        }
        flights[report] = Flight(id: id, request: request, task: task)
        return task
    }
}
