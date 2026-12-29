import Foundation

/// An explanation for a recommendation, never a second persisted schedule.
/// An import can disappear or be relabeled without changing the local log.
struct TrainingRotation: Equatable {
    enum Source: Equatable {
        case local(UUID)
        case imported(UUID)
    }

    let source: Source
    let completed: Split
    let next: Split
}

extension WorkoutReview {
    /// Only the lifter's choice of training focus counts. Cardio, soreness,
    /// ratings and the muscles inferred for recovery don't complete a day.
    var trainingFocus: Split? {
        if let split { return split }
        // A finisher can accompany any split and doesn't complete a day alone.
        let groups = Set(customMuscles.map(\.group)).subtracting([.core])
        if groups == [.push] { return .push }
        if groups == [.pull] { return .pull }
        if groups == [.legs] { return .legs }
        if groups == [.push, .pull] { return .upper }
        return nil
    }
}

extension TrainingMethod {
    func followingReview(_ focus: Split) -> Split? {
        guard self != .fullBody else { return nil }
        if days.contains(focus) { return after(focus) }
        switch (self, focus) {
        case (.upperLower, .push), (.upperLower, .pull): return .lower
        case (.upperLower, .legs): return .upper
        case (.pushPullLegs, .lower): return .push
        case (.pushPullLegs, .upper): return .legs
        default: return nil
        }
    }
}

extension TrainingLog {
    /// Start from the saved rotation. A more recent classification can
    /// supersede it, but the next locally logged work day takes over again.
    func reviewedRotation(
        for selection: TrainingMethod, at date: Date, including activities: [HealthWorkout]
    ) -> TrainingRotation? {
        guard selection != .fullBody else { return nil }
        let hasReviewedImport = activities.contains { $0.review?.trainingFocus != nil }
        guard hasReviewedImport || history.contains(where: { $0.review?.trainingFocus != nil }) else {
            return nil
        }

        let matches = HealthMatches(sessions: history, imports: hasReviewedImport ? activities : [])
        var latest = Date.distantPast
        var rotation: TrainingRotation?
        for session in history {
            guard let end = session.finishedAt, end <= date, end > latest,
                  session.plan.isReplay != true, session.plan.split.method == selection,
                  session.hasSplitWork else { continue }
            latest = end
            rotation = nil
            // Use the same single review Journal displays for a matched pair.
            let linked = matches.linked[session.id]
            guard let focus = (session.review ?? linked?.review)?.trainingFocus,
                  let next = selection.followingReview(focus) else { continue }
            let source: TrainingRotation.Source
            if session.review == nil, let linked { source = .imported(linked.id) }
            else { source = .local(session.id) }
            rotation = TrainingRotation(source: source, completed: focus, next: next)
        }
        for workout in matches.standalone {
            guard workout.endedAt <= date, workout.endedAt > latest,
                  let focus = workout.review?.trainingFocus,
                  let next = selection.followingReview(focus) else { continue }
            latest = workout.endedAt
            rotation = TrainingRotation(source: .imported(workout.id), completed: focus, next: next)
        }
        return rotation
    }
}
