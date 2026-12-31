import Foundation

/// One candidate group, keyed independently of the order its sources arrived in.
struct UnifiedWorkout: Identifiable, Codable {
    struct Recording: Identifiable, Codable, Equatable {
        let id: String
        let source: String
        let summary: String
        var richness: Int
        var activeMinutes: Int? = nil
        var isWatch = false
        var isActiveWatch = false
        var start: Date? = nil

        /// The import supplies the score. Only ties need device and time metadata.
        func outranks(_ other: Self) -> Bool {
            if richness != other.richness { return richness > other.richness }
            if isWatch != other.isWatch { return isWatch }
            if isWatch && isActiveWatch != other.isActiveWatch { return isActiveWatch }
            let first = start ?? .distantFuture
            let second = other.start ?? .distantFuture
            return first == second ? id < other.id : first < second
        }
    }

    enum Decision: Codable, Equatable {
        case pending, separate, merged(primary: Recording.ID)
    }

    struct Choice: Codable, Equatable {
        let decision: Decision
        let label: String
    }

    struct Conflict: Codable, Equatable {
        let local: Choice
        let remote: Choice
    }

    private struct Review: Codable, Equatable {
        var decision: Decision = .pending
        var conflict: Conflict?
    }

    let id: String
    let title: String
    private(set) var recordings: [Recording]
    private var review = Review()
    private var history: [Review] = []

    init(id: String, title: String, recordings: [Recording]) {
        self.id = id
        self.title = title
        self.recordings = []
        updateSources(recordings)
    }

    var decision: Decision { review.decision }
    var conflict: Conflict? { review.conflict }
    var canUndo: Bool { !history.isEmpty && conflict == nil }

    var countedRecordings: [Recording] {
        if case .merged(let primary) = decision {
            return recordings.filter { $0.id == primary }
        }
        return recordings
    }

    /// A partial refresh can add or update a source without removing originals
    /// or overwriting a manual decision, a pending conflict, or the undo stack.
    func refreshed(with incoming: [Recording]) -> Self {
        var updated = self
        updated.updateSources(incoming)
        return updated
    }

    private mutating func updateSources(_ incoming: [Recording]) {
        for source in incoming {
            if let index = recordings.firstIndex(where: { $0.id == source.id }) {
                recordings[index] = source
            } else {
                recordings.append(source)
            }
        }
    }

    mutating func receiveConflict(local: Choice, remote: Choice) {
        guard conflict == nil, local.decision != remote.decision,
              isValid(local.decision), isValid(remote.decision) else { return }
        review = Review(conflict: Conflict(local: local, remote: remote))
        // Undo must never bypass the requirement to choose between both edits.
        history.removeAll()
    }

    private func isValid(_ choice: Decision) -> Bool {
        switch choice {
        case .pending: false
        case .separate: true
        case .merged(let primary): recordings.count > 1 && recordings.contains { $0.id == primary }
        }
    }

    mutating func resolveConflict(useLocal: Bool) {
        guard let conflict else { return }
        change(to: (useLocal ? conflict.local : conflict.remote).decision)
    }

    mutating func merge() {
        guard conflict == nil, decision == .pending, recordings.count > 1,
              let best = recordings.min(by: { $0.outranks($1) }) else { return }
        change(to: .merged(primary: best.id))
    }

    mutating func keepSeparate() {
        guard conflict == nil, decision == .pending else { return }
        change(to: .separate)
    }

    mutating func split() {
        guard case .merged = decision else { return }
        change(to: .separate)
    }

    mutating func pickPrimary(_ id: Recording.ID) {
        guard case .merged = decision, isValid(.merged(primary: id)) else { return }
        change(to: .merged(primary: id))
    }

    mutating func undo() {
        if canUndo, let previous = history.popLast() { review = previous }
    }

    private mutating func change(to next: Decision) {
        guard next != decision else { return }
        history.append(review)
        review = Review(decision: next)
    }
}

#if DEBUG || SWIFT_PACKAGE
extension UnifiedWorkout {
    static var conflictFixture: Self {
        var ride = Self(id: "cycling", title: "Indoor Cycling", recordings: [
            .init(id: "bike", source: "Peloton", summary: "07:12–07:42", richness: 6, activeMinutes: 30),
            .init(id: "watch", source: "Ultra 3", summary: "07:30–07:58", richness: 4,
                  activeMinutes: 28, isWatch: true)
        ])
        ride.receiveConflict(
            local: .init(decision: .merged(primary: "bike"), label: "iPhone · 08:10 CT · Merge with Peloton primary"),
            remote: .init(decision: .separate, label: "Pixel · 08:25 CT · Keep separate")
        )
        return ride
    }
}
#endif
