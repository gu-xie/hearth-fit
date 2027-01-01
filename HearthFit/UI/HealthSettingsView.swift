import SwiftUI

struct HealthSettingsView: View {
    @Environment(AppleHealthImport.self) private var importer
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

                    Section("Mac vault · Read only") {
                        Text("Choose which types of Apple Health data to sync for recovery and trends. Hearth Fit sends the full available history of each type you allow to your Mac vault with end-to-end encryption. GPS workout routes require a separate one-time action. Hearth Fit never writes to Apple Health.")
                        Button(importer.enabled ? "Review Apple Health access" : "Connect Apple Health to vault") {
                            Task { await importer.connect() }
                        }
                        if importer.enabled {
                            HistorySyncStatus()
                            Button("Refresh vault data") { Task { await importer.refresh() } }
                            Button("Read and send GPS routes once") { Task { await importer.importRoutes() } }
                            Text("Keep Hearth Fit open while sending routes. They never sync in the background.")
                            NavigationLink("Data by type") {
                                List {
                                    Text("Apple Health may return no data when access is off. Check access in Health. Switch off any stream here to stop syncing it.")
                                    ForEach(AppleReadType.allCases, id: \.self) { kind in
                                        let off = importer.access.disabled.contains(kind) || importer.denied.contains(kind)
                                        VStack(alignment: .leading) {
                                            if kind == .route || kind.sampleType == nil {
                                                Text(kind.rawValue)
                                            } else {
                                                Toggle(kind.rawValue, isOn: Binding(
                                                    get: { !importer.access.disabled.contains(kind) },
                                                    set: { importer.setAllowed(kind, allowed: $0) }))
                                            }
                                            Text(kind.sampleType == nil ? "Unavailable on this version" :
                                                 off ? "Permission off" : importer.inventory[kind]?.summary ?? "No data")
                                                .font(.footnote)
                                            if importer.failed.contains(kind) { Text(importer.pendingMessage).font(.footnote) }
                                        }
                                    }
                                }
                                .navigationTitle("Data by type")
                            }
                            Button("Stop Apple Health sync") { importer.disconnect() }
                        }
                        if let message = importer.message { Text(message) }
                        ForEach(AppleReadType.allCases.filter { importer.denied.contains($0) || importer.failed.contains($0) }, id: \.self) { kind in
                            Text(kind.rawValue + (importer.denied.contains(kind) ? " · Permission off" : " · " + importer.pendingMessage))
                        }
                    }

                    importSettings

                    if settings.importWorkouts, let date = connection.lastRead {
                        historyStatus(lastRead: date)
                    }

                    Section("Privacy & access") {
                        Text("Journal import alone keeps workouts in memory. Vault sync stores permitted records on your paired Mac. Stopping sync leaves previously sent records there.")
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
                if connection.readPrompt == .needed {
                    Button("Review workout access") {
                        Task { await connection.set(.read, enabled: true, in: store) }
                    }
                    .disabled(connection.busy)
                    .accessibilityIdentifier("healthRequestAgain")
                }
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
                        Text("Use activity for muscle estimates. Training days you label in Journal also guide which workout comes next.")
                            .font(.footnote).foregroundStyle(Brand.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                .accessibilityIdentifier("healthRecovery")
            }
            if let issue = connection.readingIssue { issueLabel(issue) }
            if let issue = connection.metricsIssue { issueLabel(issue) }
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

/// Keep access optional. A successful request, or iOS having no further
/// questions, doesn't tell us whether there are any workouts we can read.
struct SetupHealthCheck: View {
    let method: TrainingMethod
    @Environment(WorkoutStore.self) private var store
    @Environment(\.scenePhase) private var scene
    @Environment(\.dynamicTypeSize) private var type
    private var connection: HealthSync { store.health }
    private var enabled: Bool { store.log.health?.importWorkouts == true }
    private var needsAction: Bool { !enabled || connection.readPrompt == .needed }

    var body: some View {
        if connection.available {
            VStack(alignment: .leading, spacing: 7) {
                HStack(spacing: 8) {
                    Image(systemName: "heart.fill").foregroundStyle(Brand.accent).accessibilityHidden(true)
                    Text("Apple Health").font(.headline)
                    Spacer(minLength: 0)
                    if connection.busy { ProgressView().controlSize(.small) }
                }
                Text(status)
                    .font(.subheadline.weight(.medium))
                    .accessibilityIdentifier("setup.healthStatus")
                if enabled, let first = connection.earliestReadDate, connection.readingIssue == nil {
                    Text("History starts \(first.formatted(date: .abbreviated, time: .omitted)).")
                        .accessibilityIdentifier("setup.healthLimit")
                }
                Text(detail).foregroundStyle(Brand.secondary)
                    .accessibilityIdentifier("setup.healthDetail")
                let layout = type.isAccessibilitySize
                    ? AnyLayout(VStackLayout(alignment: .leading, spacing: 0))
                    : AnyLayout(HStackLayout(spacing: 16))
                layout {
                    Button {
                        Task {
                            if needsAction {
                                await connection.set(.read, enabled: true, in: store)
                            } else {
                                await connection.checkSetupAccess(in: store)
                            }
                        }
                    } label: {
                        Label(needsAction ? (enabled ? "Review access" : "Connect") : "Check again",
                              systemImage: needsAction ? "plus.circle" : "arrow.clockwise")
                            .frame(minHeight: 44)
                    }
                    .disabled(connection.busy)
                    .accessibilityHint(needsAction ? "Allow read-only workout import" : "Refresh visible workouts")
                    .accessibilityIdentifier("setup.healthAction")
                    HealthButton(compact: true, showOptions: true)
                }
                .font(.subheadline.weight(.semibold))
                if let workout = store.setupStrengthWorkout {
                    Rule()
                    SetupStrengthReview(workout: workout, method: method)
                        .id(workout.id)
                }
            }
            .font(.footnote)
            .fixedSize(horizontal: false, vertical: true)
            .panel(padding: 14)
            .task(id: scene) {
                if scene == .active { await connection.checkSetupAccess(in: store) }
            }
        } else {
            Label("Apple Health is unavailable. You can still log every set.", systemImage: "info.circle")
                .font(.footnote).foregroundStyle(Brand.secondary)
                .accessibilityIdentifier("setup.healthUnavailable")
        }
    }

    private var status: String {
        if connection.busy { return "Checking workout access…" }
        if let issue = connection.readingIssue { return issue }
        if !enabled {
            switch connection.readPrompt {
            case .needed: return "Optional · iPhone will ask to read workouts"
            case .unnecessary: return "Import is off · No new prompt expected"
            default: return "Optional · Read workouts from Apple Fitness"
            }
        }
        if connection.readPrompt == .needed { return "Review workout access to resume import" }
        if connection.lastRead == nil { return "Workout access hasn’t been checked yet" }
        let count = connection.workouts.count
        if count == 0 { return "No workouts visible" }
        return "\(count) \(count == 1 ? "workout" : "workouts") visible · Read only"
    }

    private var detail: String {
        if enabled, !needsAction, !connection.busy, (connection.workouts.isEmpty || connection.readingIssue != nil) {
            return "Your history may be empty or access may be off. Check Health → profile → Apps and Services → Hearth Fit. You can finish setup either way."
        }
        if enabled, let issue = connection.reviewIssue { return issue }
        if enabled, !connection.workouts.isEmpty {
            return store.log.health?.useForRecovery == false
                ? "Review workouts in Journal. Using them for planning is off in Options."
                : "Use your training days to guide the plan. You can edit reviews in Journal."
        }
        return "Record in Fitness or on Apple Watch. Journal import reads workouts. You can connect later."
    }
}

struct HealthButton: View {
    @Environment(WorkoutStore.self) private var store
    @State private var showing = false
    var compact = false
    var showOptions = false

    var body: some View {
        Button { showing = true } label: {
            if compact {
                Label(showOptions ? "Options" : "Apple Health", systemImage: showOptions ? "slider.horizontal.3" : "heart.fill")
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
        .blocksWorkoutStart(showing)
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
