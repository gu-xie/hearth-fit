import SwiftUI

struct HealthSettingsView: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dismiss) private var dismiss
    private var connection: HealthSync { store.health }
    private var settings: HealthSettings { store.log.health ?? HealthSettings() }

    var body: some View {
        NavigationStack {
            Form {
                if connection.available {
                    Section {
                        VStack(alignment: .leading, spacing: 6) {
                            Label("Track with Apple Fitness", systemImage: "figure.strengthtraining.traditional")
                                .font(.headline)
                            Text("Record your workout in Fitness or in Workout on Apple Watch. Log your sets here. Hearth Fit never writes to Apple Health.")
                                .font(.subheadline)
                                .foregroundStyle(Brand.secondary)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                        Toggle("Remind me to track", isOn: Binding(
                            get: { settings.remindToTrack != false },
                            set: { connection.setReminder($0, in: store) }
                        ))
                        .accessibilityHint("Show a reminder when starting a strength workout.")
                        .accessibilityIdentifier("healthReminder")
                    }

                    importSettings

                    if settings.importWorkouts, let date = connection.lastRead {
                        historyStatus(lastRead: date)
                    }

                    Section("Privacy & access") {
                        Text("Health workouts stay in memory. Your reviews of imported workouts stay on this iPhone. Both are excluded from exports.")
                        Text("To change access, open Health, tap your profile, then Apps and Services → Hearth Fit.")
                    }
                    .font(.footnote).foregroundStyle(Brand.secondary)
                } else {
                    Label("Apple Health is unavailable on this device. You can still log every set in Hearth Fit.", systemImage: "info.circle")
                }
            }
            .formSurface()
            .navigationTitle("Apple Health")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    if connection.available && settings.importWorkouts {
                        Button {
                            Task { await connection.refresh(in: store) }
                        } label: {
                            if connection.busy { ProgressView() }
                            else { Label("Refresh", systemImage: "arrow.clockwise") }
                        }
                        .disabled(connection.busy)
                        .accessibilityLabel("Refresh workouts")
                        .accessibilityIdentifier("syncHealth")
                    }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }.accessibilityIdentifier("closeHealth")
                }
            }
        }
    }

    private var importSettings: some View {
        Section {
            Toggle("Import workout history", isOn: Binding(
                get: { settings.importWorkouts },
                set: { enabled in Task { await connection.set(.read, enabled: enabled, in: store) } }
            ))
            .disabled(connection.busy && !settings.importWorkouts)
            .accessibilityIdentifier("healthImport")
            if settings.importWorkouts {
                Toggle(isOn: Binding(
                    get: { settings.includeMetrics == true },
                    set: { enabled in Task { await connection.set(.metrics, enabled: enabled, in: store) } }
                )) {
                    VStack(alignment: .leading, spacing: 3) {
                        Text("Workout metrics")
                        Text(metricsDescription).font(.footnote).foregroundStyle(Brand.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                .disabled(connection.busy && settings.includeMetrics != true)
                .accessibilityIdentifier("healthMetrics")
                Toggle(isOn: Binding(
                    get: { settings.useForRecovery },
                    set: { connection.setRecovery($0, in: store) }
                )) {
                    VStack(alignment: .leading, spacing: 3) {
                        Text("Use for recovery")
                        Text("Include recent activity and your reviews in muscle estimates and upcoming plans.")
                            .font(.footnote).foregroundStyle(Brand.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                .accessibilityIdentifier("healthRecovery")
            }
            if let issue = connection.readingIssue { issueLabel(issue) }
            if let issue = connection.reviewIssue { issueLabel(issue) }
        } header: {
            Text("From Apple Health")
        } footer: {
            Text(settings.importWorkouts
                 ? "Journal refreshes when you open it. Turning import off hides Health workouts and their reviews."
                 : "Bring your workouts into Journal to add a training day, rate effort and mark sore muscles.")
        }
    }

    private var metricsDescription: String {
        if #available(iOS 18, *) {
            "Show heart rate, active energy and effort when shared."
        } else {
            "Show heart rate and active energy when shared."
        }
    }

    private func historyStatus(lastRead: Date) -> some View {
        Section("Workout history") {
            let count = connection.workouts.count
            LabeledContent("Imported", value: "\(count) " + (count == 1 ? "workout" : "workouts"))
                .accessibilityIdentifier("healthImportedCount")
            LabeledContent("Last checked", value: lastRead.formatted(date: .abbreviated, time: .shortened))
            if let first = connection.earliestReadDate {
                Text("Health is sharing workouts since \(first.formatted(date: .abbreviated, time: .omitted)). Choose All Recorded Data in Health to see earlier workouts.")
                    .font(.footnote).foregroundStyle(Brand.secondary)
                    .accessibilityIdentifier("healthReadLimit")
            }
            if connection.workouts.isEmpty {
                Text("No workouts are visible. Check that you have workouts in Health and that Hearth Fit can read them.")
                    .font(.footnote).foregroundStyle(Brand.secondary)
                    .accessibilityIdentifier("healthNoWorkouts")
            }
        }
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
        if !store.health.available { return "Unavailable on this device" }
        if store.health.readingIssue != nil || store.health.reviewIssue != nil { return "Check workout history" }
        if store.log.health?.importWorkouts == true {
            let count = store.health.workouts.count
            return count == 0 ? "No workouts visible" : "\(count) imported · Read only"
        }
        return "Import workouts to review in Journal"
    }
}
