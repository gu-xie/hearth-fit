import Foundation

/// Keep Apple Fitness telemetry alongside the local lifts when the two records
/// clearly describe one workout. Never mutate a session or invent logged sets.
struct HealthMatches {
    let linked: [UUID: HealthWorkout]
    let standalone: [HealthWorkout]

    init(sessions: [TrainingSession], imports: [HealthWorkout]) {
        if imports.contains(where: { $0.canonicalID != nil || $0.pendingSource != nil }) {
            let sessionIDs = Set(sessions.map(\.id))
            let pairs = imports.compactMap { workout -> (UUID, HealthWorkout)? in
                guard let key = workout.linkedSessionID, sessionIDs.contains(key) else { return nil }
                return (key, workout)
            }
            linked = Dictionary(pairs, uniquingKeysWith: { first, _ in first })
            let paired = Set(pairs.map { $0.1.id })
            standalone = imports.filter { !paired.contains($0.id) }
            return
        }
        guard !sessions.isEmpty, !imports.isEmpty else {
            linked = [:]
            standalone = imports
            return
        }
        let sessions = sessions.filter { !$0.completed.isEmpty && $0.elapsed > 0 }
            .sorted { $0.startedAt < $1.startedAt }
        let strength = imports.filter { ($0.activity == .strength || $0.activity == .core) && $0.endedAt > $0.startedAt }
            .sorted { $0.startedAt < $1.startedAt }
        var candidates: [UUID: [HealthWorkout]] = [:]
        var counts: [UUID: Int] = [:]
        var first = 0
        for workout in strength {
            while first < sessions.count, let end = sessions[first].finishedAt, end <= workout.startedAt {
                first += 1
            }
            for local in sessions[first...] {
                guard local.startedAt < workout.endedAt else { break }
                guard let end = local.finishedAt else { continue }
                let overlap = min(end, workout.endedAt).timeIntervalSince(max(local.startedAt, workout.startedAt))
                let longest = max(local.elapsed, workout.endedAt.timeIntervalSince(workout.startedAt))
                guard overlap >= longest * 0.60 else { continue }
                // A timed Core Training workout cannot stand in for unrelated
                // lifting. Only suppress its contribution if we logged Core work.
                if workout.activity == .core && !local.workingSets.contains(where: { $0.exercise.isCore }) { continue }
                candidates[local.id, default: []].append(workout)
                counts[workout.id, default: 0] += 1
            }
        }
        // A tie on either side is ambiguous. Keep both sources visible.
        let matches = candidates.compactMapValues { values -> HealthWorkout? in
            guard values.count == 1, let match = values.first, counts[match.id] == 1 else { return nil }
            return match
        }
        let ids = Set(matches.values.map(\.id))
        linked = matches
        standalone = imports.filter { !ids.contains($0.id) }
    }
}
