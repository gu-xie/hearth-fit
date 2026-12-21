#if canImport(ActivityKit)
import ActivityKit
import Foundation

/// Shared Live Activity contract compiled by both HearthFit and HearthFitWidgets.
/// Privacy rule: never add user name, strength profile, gym name, Apple Health
/// data, preference notes, or workout review notes to these fields.
struct RestTimerAttributes: ActivityAttributes {
    struct ContentState: Codable, Hashable {
        var restToken: String
        var restStartedAt: Date
        var restEndsAt: Date
        var nextExerciseTitle: String
        var nextSetLabel: String
        var supersetRoundLabel: String?
        var completedSets: Int
        var totalSets: Int
        var groupRawValue: String
    }

    let sessionID: UUID
}
#endif
