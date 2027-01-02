import SwiftUI

struct HealthSettingsView: View {
    @Environment(AppleHealthImport.self) private var importer
    @Environment(AccountVaultController.self) private var account
    @Environment(HealthV5Store.self) private var health
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dismiss) private var dismiss
    private var connection: HealthSync { store.health }
    private var appleCount: Int {
        guard let history = store.pairedHistory else { return connection.workouts.count }
        return history.projection?.counts["apple_health"] ?? 0
    }
    private var settings: HealthSettings { store.log.health ?? HealthSettings() }

    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var confirm = false
    @State private var history = false
    @State private var access = false
    @State private var details = false

    var body: some View {
        NavigationStack {
            GeometryReader { bounds in
                let wide = bounds.size.width >= 640 && typeSize <= .xxLarge
                HStack(spacing: 0) {
                    Form {
                        if connection.available {
                            if importer.enabled || account.isPaired {
                                Section { HistorySyncStatus() }.listRowBackground(HealthV5Colors.surface)
                            }
                            if importer.enabled {
                                actions.listRowBackground(HealthV5Colors.surface)
                            } else {
                                connect
                            }
                            if !wide && importer.hasSource { inventory }
                            preferences
                            diagnostics
                        } else {
                            Label(SyncCopy.unavailable, systemImage: "info.circle")
                        }
                    }
                    .formSurface()
                    .listSectionSpacing(14)
                    .frame(maxWidth: .infinity)
                    if wide && importer.hasSource {
                        Divider()
                        Form { inventory }.formSurface()
                    }
                }
                .font(.subheadline)
                .foregroundStyle(HealthV5Colors.text)
                .background(HealthV5Colors.canvas)
                .accessibilityHidden(confirm)
                .overlay {
                    if confirm { confirmation.transition(.opacity) }
                }
            }
            #if DEBUG
            .onAppear {
                confirm = SyncFixture.current?.state == "refresh-confirm"
                details = SyncFixture.current?.state == "details"
            }
            #endif
            .navigationTitle(SyncCopy.source)
            .navigationBarTitleDisplayMode(.large)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }.accessibilityIdentifier("closeHealth")
                        .disabled(confirm)
                }
            }
            .navigationDestination(isPresented: $access) {
                let available = AppleReadType.standard
                Form {
                    Section {
                        Text("These are the types enabled in Hearth Fit. Apple Health may return no data when access is off. Check read permissions in Health.")
                        Button("Review Apple Health access") { Task { await importer.connect() } }
                    }
                    ForEach(available, id: \.self) { kind in
                        Toggle(kind.onboardingDisplayTitle, isOn: Binding(
                            get: { !importer.access.disabled.contains(kind) },
                            set: { importer.setAllowed(kind, allowed: $0) }))
                    }
                }.formSurface().navigationTitle(SyncCopy.access)
            }
            .sheet(isPresented: $history) { VaultHistoryView() }
        }
    }

    private func showConfirmation(_ visible: Bool) {
        withAnimation(reduceMotion ? nil : .easeOut(duration: 0.18)) { confirm = visible }
    }

    private var confirmation: some View {
        ZStack(alignment: .bottom) {
            Color.black.opacity(0.48).ignoresSafeArea().onTapGesture { showConfirmation(false) }
            VStack(alignment: .leading, spacing: 12) {
                Text(SyncCopy.refreshConfirm).font(.headline)
                Text(SyncCopy.refreshBody).font(.subheadline).fixedSize(horizontal: false, vertical: true)
                HStack(spacing: 10) {
                    Button { showConfirmation(false) } label: {
                        Text(SyncCopy.cancel).frame(maxWidth: .infinity, minHeight: 44)
                            .background(HealthV5Colors.raised, in: RoundedRectangle(cornerRadius: 10))
                    }
                    Button {
                        showConfirmation(false)
                        Task { await importer.refreshVault() }
                    } label: {
                        Text(SyncCopy.refresh).frame(maxWidth: .infinity, minHeight: 44)
                            .foregroundStyle(HealthV5Colors.onAccent)
                            .background(HealthV5Colors.accent, in: RoundedRectangle(cornerRadius: 10))
                    }
                    .accessibilityIdentifier("sync.confirm")
                }
                .buttonStyle(.plain).font(.subheadline.weight(.semibold))
            }
            .padding(20)
            .frame(maxWidth: 520)
            .foregroundStyle(HealthV5Colors.text)
            .background(HealthV5Colors.surface, in: RoundedRectangle(cornerRadius: 16))
            .padding(12)
            .accessibilityAddTraits(.isModal)
        }
    }

    private var actions: some View {
        Section {
            Button { showConfirmation(true) } label: {
                HStack {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(SyncCopy.refreshAction).fontWeight(.semibold)
                        Text(SyncCopy.refreshHint).font(.footnote).foregroundStyle(Brand.secondary)
                    }
                    Spacer()
                    Image(systemName: "chevron.right").font(.caption).foregroundStyle(Brand.secondary)
                }
                .frame(minHeight: 44).contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .disabled(importer.refreshing)
            .accessibilityIdentifier("sync.refresh")
            let available = AppleReadType.standard
            let allowed = available.filter { !importer.access.disabled.contains($0) && !importer.denied.contains($0) }
            HStack {
                VStack(alignment: .leading, spacing: 3) {
                    Text(SyncCopy.access).fontWeight(.semibold)
                    Text(SyncCopy.allowed(count: String(allowed.count), total: String(available.count)))
                        .font(.footnote).foregroundStyle(Brand.secondary)
                }
                Spacer()
                Button { access = true } label: { Text(SyncCopy.review).frame(minWidth: 44, minHeight: 44) }
                    .foregroundStyle(Brand.accent)
            }
        }
    }

    private var connect: some View {
        Section {
            Text(SyncCopy.firstRunTitle).font(.headline)
            Text(SyncCopy.firstRunBody)
            Text("If paired, Hearth Fit sends the full available history of each type you allow to your Mac vault with end-to-end encryption. GPS workout routes require separate foreground consent.")
                .font(.footnote).foregroundStyle(Brand.secondary)
            Button(SyncCopy.continueAction) { Task { await importer.connect() } }
            Button(SyncCopy.notNow) { dismiss() }
            if let message = importer.message { Text(message) }
        }
    }

    private var types: [AppleReadType] {
        let first: [AppleReadType] = [.workout, .sleepAnalysis, .heartRate, .heartRateVariabilitySDNN,
                                      .restingHeartRate, .stepCount, .activeEnergyBurned, .distanceWalkingRunning]
        return first + AppleReadType.allCases.filter { !first.contains($0) }
    }

    private var inventory: some View {
        Section {
            ForEach(types, id: \.self) { kind in
                let status = importer.typeStatus(kind, at: .now)
                let synced = status == SyncCopy.upToDate
                let off = status == SyncCopy.permissionOff
                let icon = synced ? "checkmark" : off ? "lock" : status == SyncCopy.syncing
                    ? "arrow.triangle.2.circlepath" : status == SyncCopy.waiting ? "clock" : "minus"
                HealthV5AdaptiveRow(spacing: 4) {
                    VStack(alignment: .leading, spacing: 3) {
                        Text(inventoryTitle(kind)).fontWeight(.medium)
                        if !off, let value = importer.inventory[kind], let last = value.last {
                            let date = Calendar.current.isDateInToday(last) ? SyncCopy.today
                                : last.formatted(date: .abbreviated, time: .omitted)
                            Text(SyncCopy.recordsThrough(count: SyncStatus.count(value.count), date: date))
                                .font(.caption).foregroundStyle(Brand.secondary).monospacedDigit()
                        } else {
                            Text(SyncCopy.missing).font(.caption).foregroundStyle(Brand.secondary)
                        }
                    }
                } trailing: {
                    HStack(spacing: 4) {
                        Image(systemName: icon)
                        Text(status)
                    }.font(.caption.weight(.medium))
                        .foregroundStyle(synced ? HealthV5Colors.success : off ? HealthV5Colors.caution : Brand.secondary)
                }
                .fixedSize(horizontal: false, vertical: true)
                .frame(minHeight: 44)
                .accessibilityElement(children: .combine)
                .listRowInsets(EdgeInsets(top: 6, leading: 14, bottom: 6, trailing: 14))
                .listRowBackground(HealthV5Colors.surface)
            }
        } header: {
            Text(SyncCopy.dataByType).font(.headline).textCase(nil)
        } footer: {
            Color.clear.frame(height: HealthV5Layout.bottomClearanceTarget)
        }
    }

    private func inventoryTitle(_ kind: AppleReadType) -> String {
        // Use the shared summary labels. Access keeps the full HealthKit names.
        switch kind {
        case .heartRateVariabilitySDNN: SyncCopy.hrv
        case .distanceWalkingRunning: SyncCopy.distance
        default: kind.onboardingDisplayTitle
        }
    }

    @ViewBuilder private var preferences: some View {
        if importer.enabled {
            Section {
                Button("Health history") { history = true }
                Button("Read and send GPS routes once") { Task { await importer.importRoutes() } }
                Text("Keep Hearth Fit open while sending routes. They never sync in the background.")
                    .font(.footnote).foregroundStyle(Brand.secondary)
                Button(SyncCopy.stop) { importer.disconnect() }
                if let message = importer.message { Text(message) }
            }
        }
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
            Text("Journal import alone keeps workouts in memory. Vault sync stores permitted records on your paired Mac. Stopping sync leaves previously sent records there.")
            Text("To change access, open Health, tap your profile, then Apps and Services → Hearth Fit.")
        }
        .font(.footnote).foregroundStyle(Brand.secondary)
    }

    @ViewBuilder private var diagnostics: some View {
        if importer.lastImportEnd != nil || importer.run != nil || importer.failure?.visible(at: .now) == true || importer.keptLatestEdit
            || !health.snapshot.openReplicaTriageItems.isEmpty {
            Section {
                DisclosureGroup(SyncCopy.details, isExpanded: $details) {
                    if let reason = importer.lastImportEnd { Text(reason) }
                    if let failure = importer.failure, failure.visible(at: .now) {
                        Text(failure.cause == .vault ? SyncCopy.vault : SyncCopy.relay)
                        Text("Retries: \(failure.retries)")
                    }
                    if importer.run != nil { Text("Phase: \(importer.phase.title)") }
                    if importer.keptLatestEdit { Text(SyncCopy.latestEdit) }
                    ForEach(health.snapshot.openReplicaTriageItems) { item in
                        Text("The private iCloud copy differs from your Mac vault.")
                        Button("Recheck vault") { Task { await health.recheckReplicaTriageItem(itemID: item.id) } }
                            .disabled(health.replicaActionBusy)
                        Button("Use Mac vault copy") { Task { await health.confirmAuthoritativeVaultForReplica(itemID: item.id) } }
                            .disabled(health.replicaActionBusy)
                    }
                }.font(.footnote.monospaced())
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
                Button("Refresh workouts") { Task { await connection.refresh(in: store) } }
                    .disabled(connection.busy)
                    .accessibilityIdentifier("syncHealth")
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
            let count = appleCount
            LabeledContent("Imported", value: "\(count) " + (count == 1 ? "workout" : "workouts"))
                .accessibilityIdentifier("healthImportedCount")
            LabeledContent("Last checked", value: lastRead.formatted(date: .abbreviated, time: .shortened))
            if let first = connection.earliestReadDate {
                Text("Health is sharing workouts since \(first.formatted(date: .abbreviated, time: .omitted)). Choose All Recorded Data in Health to see earlier workouts.")
                    .font(.footnote).foregroundStyle(Brand.secondary)
                    .accessibilityIdentifier("healthReadLimit")
            }
            if appleCount == 0 {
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
    private var appleCount: Int {
        guard let history = store.pairedHistory else { return connection.workouts.count }
        return history.projection?.counts["apple_health"] ?? 0
    }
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
        let count = appleCount
        if count == 0 { return "No workouts visible" }
        return "\(count) \(count == 1 ? "workout" : "workouts") visible · Read only"
    }

    private var detail: String {
        if enabled, !needsAction, !connection.busy, (appleCount == 0 || connection.readingIssue != nil) {
            return "Your history may be empty or access may be off. Check Health → profile → Apps and Services → Hearth Fit. You can finish setup either way."
        }
        if enabled, let issue = connection.reviewIssue { return issue }
        if enabled, appleCount > 0 {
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
                        Text(store.pairedHistory == nil ? "Apple Health" : "Workout sources").font(.subheadline.weight(.semibold))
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
        .fullScreenCover(isPresented: $showing) { HealthSettingsView() }
    }

    private var subtitle: String {
        if let history = store.pairedHistory {
            guard let counts = history.projection?.counts else { return "No synced workouts yet" }
            return counts.keys.sorted().map { "\(ReplicaSources.label($0)) \(counts[$0, default: 0].formatted())" }
                .joined(separator: " · ")
        }
        if !store.health.available { return "Unavailable on this device" }
        if store.health.readingIssue != nil || store.health.reviewIssue != nil { return "Check workout history" }
        if store.log.health?.importWorkouts == true {
            let count = store.health.workouts.count
            return count == 0 ? "No workouts visible" : "\(count) imported · Read only"
        }
        return "Import workouts to review in Journal"
    }
}
