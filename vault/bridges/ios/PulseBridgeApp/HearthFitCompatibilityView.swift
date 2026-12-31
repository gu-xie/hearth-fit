#if canImport(SwiftUI)
import PulseBridgeKit
import SwiftUI

public struct HearthFitCompatibilityView: View {
    public init() {}

    public var body: some View {
        NavigationStack {
            List {
                Section("Read-Only Health Sync & Review Links") {
                    Text("PulseBridge and Hearth Fit operate in strictly read-only health mode and never write to, update, or delete data in Apple Health or Health Connect. Existing mirror identity mappings and previously synced Apple Health workout UUIDs are preserved untouched so Hearth Fit workout review links stay intact and re-reads never create duplicates.")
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
