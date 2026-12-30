#if canImport(SwiftUI)
import PulseBridgeKit
import SwiftUI

public struct HearthFitCompatibilityView: View {
    public init() {}

    public var body: some View {
        NavigationStack {
            List {
                Section("UUID-Preserving Strength Sync") {
                    Text("Workouts synced from Pixel / Fitbit Air are written atomically with HKMetadataKeySyncIdentifier before finishWorkout(). Stage-2 GPS routes attach via an independent HKWorkoutRouteBuilder so parent HKWorkout.uuid never changes.")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                }

                Section("Mapped Subtypes") {
                    LabeledContent("Weightlifting", value: HearthFitActivityMapper.canonicalStrengthSubtype(for: "EXERCISE_TYPE_WEIGHTLIFTING"))
                    LabeledContent("Calisthenics / HIIT", value: HearthFitActivityMapper.canonicalStrengthSubtype(for: "EXERCISE_TYPE_CALISTHENICS"))
                    LabeledContent("Pilates / Core", value: HearthFitActivityMapper.canonicalStrengthSubtype(for: "EXERCISE_TYPE_PILATES"))
                }
            }
            .navigationTitle("Hearth Fit Link")
        }
    }
}
#endif
