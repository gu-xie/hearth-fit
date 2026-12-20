import SwiftUI

struct HealthSettingsView: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dismiss) private var dismiss
    private var connection: HealthSync { store.health }
    private var settings: HealthSettings { store.log.health ?? HealthSettings() }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    if !settings.importWorkouts && !settings.saveWorkouts && connection.available {
                        Button {
                            Task { await connection.set(.both, enabled: true, in: store) }
                        } label: {
                            Label("Connect both ways", systemImage: "heart.fill")
                                .font(.body.weight(.semibold))
                                .frame(minHeight: 36)
                        }
                        .disabled(connection.busy)
                        .accessibilityIdentifier("healthBoth")
                        Text("Choose both Workouts switches in Apple Health, or use either option below on its own.")
                            .font(.footnote).foregroundStyle(Brand.secondary)
                    } else {
                        Label("To import and save, keep both Workouts switches on when Apple asks for access.", systemImage: "heart.fill")
                            .font(.subheadline)
                    }
                }
                if connection.available {
                    Section {
                        Toggle("Import workout history", isOn: permission(.read, settings.importWorkouts))
                            .accessibilityIdentifier("healthImport")
                        if settings.importWorkouts {
                            Toggle("Use for recovery", isOn: Binding(
                                get: { settings.useForRecovery },
                                set: { connection.setRecovery($0, in: store) }
                            )).accessibilityIdentifier("healthRecovery")
                            if let date = connection.lastRead {
                                LabeledContent("Imported", value: "\(connection.workouts.count) " + (connection.workouts.count == 1 ? "workout" : "workouts"))
                                    .accessibilityIdentifier("healthImportedCount")
                                LabeledContent("Last checked", value: date.formatted(date: .abbreviated, time: .shortened))
                                if let first = connection.earliestReadDate {
                                    Text("Health is sharing workouts since \(first.formatted(date: .abbreviated, time: .omitted)). Choose all recorded data in Health to see earlier workouts.")
                                        .font(.footnote).foregroundStyle(Brand.secondary)
                                        .accessibilityIdentifier("healthReadLimit")
                                }
                                if connection.workouts.isEmpty {
                                    Text("No workouts are visible. Check that you have workouts in Health and that Hearth Fit can read them.")
                                        .font(.footnote).foregroundStyle(Brand.secondary)
                                }
                            }
                        }
                        if let issue = connection.readingIssue { issueLabel(issue) }
                    } header: { Text("From Apple Health") } footer: {
                        Text("Journal updates when you open it or return to Hearth Fit. Turning import off hides these workouts here and keeps them in Health.")
                    }
                    .disabled(connection.busy)

                    Section {
                        Toggle("Save new workouts", isOn: permission(.write, settings.saveWorkouts))
                            .accessibilityIdentifier("healthSave")
                        if settings.saveWorkouts {
                            LabeledContent("Sent to Health", value: "\(settings.saved.count)")
                                .accessibilityIdentifier("healthSentCount")
                                .accessibilityValue("\(settings.saved.count)")
                            if !settings.pending.isEmpty {
                                Label("\(settings.pending.count) waiting to sync", systemImage: "clock")
                                    .font(.footnote).foregroundStyle(Brand.caution)
                                    .accessibilityIdentifier("healthPendingCount")
                            }
                            #if DEBUG && targetEnvironment(simulator)
                            if let summary = connection.nativeMatchSummary,
                               ProcessInfo.processInfo.environment["HEARTH_TEST_HEALTH"] == "simulator",
                               let key = ProcessInfo.processInfo.environment["HEARTH_UI_TEST_STORE"],
                               UUID(uuidString: key) != nil {
                                LabeledContent("HealthKit matches", value: summary)
                                    .accessibilityIdentifier("healthNativeMatchCount")
                                    .accessibilityValue(summary)
                            }
                            #endif
                        }
                        if let issue = connection.writingIssue { issueLabel(issue) }
                    } header: { Text("To Apple Health") } footer: {
                        Text("Save new sessions with logged sets as strength training with start and end times. Turning this off cancels pending writes.")
                    }
                    .disabled(connection.busy)

                    Section("Privacy & access") {
                        Text("Hearth Fit keeps imported workouts in memory. They stay out of your training log export. Gym names, weights, individual sets and notes stay out of Health.")
                        Text("To change permission, open Health, tap your profile, then Apps and Services → Hearth Fit.")
                    }.font(.footnote).foregroundStyle(Brand.secondary)
                } else {
                    Label("Apple Health is unavailable on this device. You can still log every set in Hearth Fit.", systemImage: "info.circle")
                }
            }
            .formSurface()
            .navigationTitle("Apple Health")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    if connection.available && (settings.importWorkouts || settings.saveWorkouts) {
                        Button {
                            Task { await connection.refresh(in: store) }
                        } label: {
                            if connection.busy { ProgressView() }
                            else { Label("Sync now", systemImage: "arrow.triangle.2.circlepath") }
                        }
                        .disabled(connection.busy)
                        .accessibilityLabel("Sync now")
                        .accessibilityIdentifier("syncHealth")
                    }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }.accessibilityIdentifier("closeHealth")
                }
            }
        }
    }

    private func permission(_ direction: HealthDirection, _ value: Bool) -> Binding<Bool> {
        Binding(get: { value }, set: { enabled in
            Task { await connection.set(direction, enabled: enabled, in: store) }
        })
    }

    private func issueLabel(_ message: String) -> some View {
        Label(message, systemImage: "exclamationmark.circle").font(.footnote).foregroundStyle(Brand.caution)
    }
}

struct HealthButton: View {
    @Environment(WorkoutStore.self) private var store
    @State private var showing = false
    var compact = false

    var body: some View {
        Button { showing = true } label: {
            if compact {
                Label("Apple Health", systemImage: "heart.fill")
                    .font(.subheadline.weight(.semibold)).frame(minHeight: 44)
            } else {
                HStack(spacing: 12) {
                    Image(systemName: "heart.fill")
                        .foregroundStyle(Brand.accent)
                        .frame(width: 38, height: 38)
                        .background(Brand.accent.opacity(0.12), in: Plate())
                    VStack(alignment: .leading, spacing: 3) {
                        Text("Apple Health").font(.subheadline.weight(.semibold))
                        Text(subtitle).font(.footnote).foregroundStyle(Brand.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    Spacer(minLength: 0)
                    if store.health.busy { ProgressView() }
                    else { Image(systemName: "chevron.right").font(.caption.bold()).foregroundStyle(Brand.secondary) }
                }
                .foregroundStyle(Brand.text)
                .multilineTextAlignment(.leading)
                .panel()
            }
        }
        .accessibilityIdentifier("appleHealth")
        .sheet(isPresented: $showing) { HealthSettingsView() }
    }

    private var subtitle: String {
        let settings = store.log.health ?? HealthSettings()
        if store.health.readingIssue != nil || store.health.writingIssue != nil { return "Check sync and permissions" }
        if !settings.pending.isEmpty { return "\(settings.pending.count) waiting to sync" }
        if settings.importWorkouts {
            let count = store.health.workouts.count
            let label = count == 0 ? "No workouts visible" : "\(count) imported"
            return settings.saveWorkouts ? "\(label) · Saving new workouts" : label
        }
        return settings.saveWorkouts ? "Saving new workouts" : "Import your history and save new workouts"
    }
}
