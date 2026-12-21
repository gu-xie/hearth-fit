#if canImport(ActivityKit)
import ActivityKit
import Foundation

enum RestActivityClientError: Error {
    case notFound
    case disabled
}

@MainActor
final class ActivityKitRestClient: RestActivityClient {
    var isSupported: Bool { true }

    var areActivitiesEnabled: Bool {
        ActivityAuthorizationInfo().areActivitiesEnabled
    }

    func existingActivities() -> [RestActivityRecord] {
        Activity<RestTimerAttributes>.activities
            .filter { $0.activityState == .active || $0.activityState == .stale }
            .map { activity in
            let state = activity.content.state
            let snapshot = TrainingGroup(rawValue: state.groupRawValue).map { group in
                RestActivitySnapshot(
                    sessionID: activity.attributes.sessionID,
                    restToken: state.restToken,
                    restStartedAt: state.restStartedAt,
                    restEndsAt: state.restEndsAt,
                    nextExerciseTitle: state.nextExerciseTitle,
                    nextSetLabel: state.nextSetLabel,
                    supersetRoundLabel: state.supersetRoundLabel,
                    completedSets: state.completedSets,
                    totalSets: state.totalSets,
                    group: group
                )
            }
            return RestActivityRecord(
                id: activity.id,
                sessionID: activity.attributes.sessionID,
                snapshot: snapshot
            )
        }
    }

    func start(_ snapshot: RestActivitySnapshot) async throws -> String {
        let attributes = RestTimerAttributes(sessionID: snapshot.sessionID)
        let content = ActivityContent(
            state: snapshot.contentState,
            staleDate: snapshot.restEndsAt
        )
        let activity = try Activity.request(
            attributes: attributes,
            content: content,
            pushType: nil
        )
        return activity.id
    }

    func update(id: String, snapshot: RestActivitySnapshot) async throws {
        try await Self.performUpdate(
            id: id,
            state: snapshot.contentState,
            staleDate: snapshot.restEndsAt
        )
    }

    func end(id: String) async {
        await Self.performEnd(id: id)
    }

    nonisolated private static func performUpdate(
        id: String,
        state: RestTimerAttributes.ContentState,
        staleDate: Date
    ) async throws {
        guard let activity = Activity<RestTimerAttributes>.activities.first(where: {
            $0.id == id && ($0.activityState == .active || $0.activityState == .stale)
        }) else {
            throw RestActivityClientError.notFound
        }
        await activity.update(ActivityContent(state: state, staleDate: staleDate))
    }

    nonisolated private static func performEnd(id: String) async {
        guard let activity = Activity<RestTimerAttributes>.activities.first(where: { $0.id == id }) else {
            return
        }
        await activity.end(nil, dismissalPolicy: .immediate)
    }
}

private extension RestActivitySnapshot {
    var contentState: RestTimerAttributes.ContentState {
        RestTimerAttributes.ContentState(
            restToken: restToken,
            restStartedAt: restStartedAt,
            restEndsAt: restEndsAt,
            nextExerciseTitle: nextExerciseTitle,
            nextSetLabel: nextSetLabel,
            supersetRoundLabel: supersetRoundLabel,
            completedSets: completedSets,
            totalSets: totalSets,
            groupRawValue: group.rawValue
        )
    }
}
#endif

#if DEBUG
@MainActor
final class DisabledRestActivityClient: RestActivityClient {
    var isSupported: Bool { true }
    var areActivitiesEnabled: Bool { false }
    func existingActivities() -> [RestActivityRecord] { [] }
    func start(_ snapshot: RestActivitySnapshot) async throws -> String {
        throw RestActivityClientError.disabled
    }
    func update(id: String, snapshot: RestActivitySnapshot) async throws {
        throw RestActivityClientError.disabled
    }
    func end(id: String) async {}
}
#endif
