import SwiftUI
import UIKit
import UniformTypeIdentifiers

struct SettingsView: View {
    @Environment(AppleHealthImport.self) private var healthImport
    @Environment(AccountVaultController.self) private var accountVault
    @Environment(OnboardingV2Store.self) private var onboarding
    @Environment(WorkoutStore.self) private var store
    @Environment(LiveAccess.self) private var liveAccess
    @Environment(AppAppearanceStore.self) private var appearanceStore
    @Environment(\.dismiss) private var dismiss
    @State private var methodPicker = false
    @State private var openAccountVault = false
    @State private var showCustomizeTraining = false
    @State private var pendingDays: Int?
    @State private var importing = false
    @State private var pendingImport: PendingImport?
    @State private var importError: String?
    @State private var confirmResetAll = false

    private var liveCoachStatusText: String {
        if liveAccess.isCacheExpired {
            return "Reconnect vault"
        }
        if liveAccess.configured {
            if let last4 = liveAccess.metadata.last4, !last4.isEmpty {
                return "Set · ••••\(last4)"
            }
            return "Key saved"
        }
        return "Off"
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Picker("Appearance", selection: Binding(
                        get: { appearanceStore.appearance },
                        set: { appearanceStore.setAppearance($0) }
                    )) {
                        ForEach(AppAppearance.allCases) { option in
                            Text(option.label).tag(option)
                        }
                    }
                    .pickerStyle(.segmented)
                    .accessibilityIdentifier("appearancePicker")
                } header: {
                    Text("Appearance").foregroundStyle(Brand.secondary)
                } footer: {
                    Text("System follows your iPhone appearance automatically. Light and Dark apply right away without restarting.")
                        .foregroundStyle(Brand.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                Section {
                    Button { methodPicker = true } label: {
                        HStack(spacing: 11) {
                            SplitMark(method: store.log.method)
                            VStack(alignment: .leading, spacing: 4) {
                                Text(store.log.method.rawValue).foregroundStyle(Brand.text)
                                Text("Training split · Next up is \(store.nextDay.shortTitle.lowercased())")
                                    .font(.footnote).foregroundStyle(Brand.secondary)
                            }
                            Spacer()
                            Image(systemName: "chevron.right").font(.caption.bold()).foregroundStyle(Brand.secondary)
                        }
                    }
                    .accessibilityIdentifier("settingsMethod")
                    .sheet(isPresented: $methodPicker) { MethodPickerView() }
                    Picker("Days per week", selection: Binding(
                        get: { store.log.trainingDaysPerWeek ?? store.log.method.days.count },
                        set: { days in
                            if store.hasCustomizedDraft && TrainingSetup.method(for: days) != store.log.method {
                                pendingDays = days
                            } else {
                                store.setTrainingDays(days)
                            }
                        }
                    )) {
                        ForEach(TrainingSetup.dayOptions, id: \.self) { days in
                            Text("\(days) · \(TrainingSetup.method(for: days).rawValue)").tag(days)
                        }
                    }
                    .disabled(store.log.active != nil)
                    .accessibilityIdentifier("trainingDays")
                    .confirmDraftReplacement($pendingDays, title: { days in
                        "Switch to \(TrainingSetup.method(for: days).rawValue)"
                    }) { store.setTrainingDays($0) }
                    StrengthProfileLink()
                    NavigationLink {
                        PreferencesView { dismiss() }
                    } label: {
                        HStack(spacing: 11) {
                            Image(systemName: "hand.thumbsup")
                                .foregroundStyle(Brand.accent)
                                .accessibilityHidden(true)
                            Text("Exercise preferences")
                                .fixedSize(horizontal: false, vertical: true)
                            Spacer(minLength: 0)
                        }
                        .frame(minHeight: 44)
                    }
                    Picker("Training goal", selection: Binding(
                        get: { store.log.effectiveGoal },
                        set: { store.setGoal($0) }
                    )) {
                        ForEach(TrainingGoal.allCases) { goal in
                            Text(goal.label).tag(goal)
                        }
                    }
                    .accessibilityIdentifier("goalPicker")
                    Picker("Workout variety", selection: Binding(
                        get: { store.log.variability ?? .balanced },
                        set: { store.setVariability($0) }
                    )) {
                        ForEach(GenerationVariability.allCases) { option in
                            Text(option.label).tag(option)
                        }
                    }
                    .accessibilityIdentifier("variabilityPicker")
                    Toggle("Start with shown weights", isOn: Binding(
                        get: { store.log.startWithSuggestions == true },
                        set: { value in store.save { $0.startWithSuggestions = value } }
                    ))
                    .accessibilityIdentifier("startWithSuggestions")
                    Toggle("Anchor heavy barbell first", isOn: Binding(
                        get: { store.log.effectiveAnchorHeavyBarbellFirst },
                        set: { store.setAnchorHeavyBarbellFirst($0) }
                    ))
                    .accessibilityIdentifier("anchorHeavyBarbellFirst")
                } header: {
                    Text("Training").foregroundStyle(Brand.secondary)
                } footer: {
                    let anchorNote = store.log.effectiveAnchorHeavyBarbellFirst
                        ? "Regular sessions start with a heavy barbell lift when your gym, exclusions and time allow."
                        : "Barbell anchor is off — plans order lifts by preferences and muscle recovery."
                    Text("\(store.log.effectiveGoal.summary). \((store.log.variability ?? .balanced).summary). \(anchorNote)")
                        .foregroundStyle(Brand.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                Section {
                    NavigationLink {
                        AccountVaultView()
                    } label: {
                        Label {
                            VStack(alignment: .leading, spacing: 4) {
                                Text("Account & Mac Vault")
                                Text(accountVault.settingsSummary(vaultSeparator: "\n"))
                                    .font(.footnote)
                                    .foregroundStyle(Brand.secondary)
                                    .lineLimit(nil)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                            .multilineTextAlignment(.leading)
                        } icon: {
                            Image(systemName: "person.badge.key")
                        }
                        .frame(minHeight: 44)
                    }
                    .accessibilityIdentifier("settingsAccountVault")
                    if !accountVault.isSignedIn {
                        Button {
                            openAccountVault = true
                            Task { _ = await accountVault.signInWithGoogle() }
                        } label: {
                            Label("Sign in with Google", systemImage: "arrow.up.forward.app")
                                .frame(minHeight: 44)
                        }
                        .disabled(accountVault.isBusy)
                        .accessibilityIdentifier("settingsSignInWithGoogle")
                    }
                } header: {
                    Text("Account & sync").foregroundStyle(Brand.secondary)
                } footer: {
                    Text("Use the same Google account on this phone and your Mac to connect automatically. Offline workout logging always works without signing in.")
                        .foregroundStyle(Brand.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                Section {
                    Toggle("Block screenshots", isOn: Binding(
                        get: { appearanceStore.shieldScreenCapture },
                        set: { appearanceStore.shieldScreenCapture = $0 }
                    ))
                    .accessibilityIdentifier("settings.blockScreenshots")
                } header: {
                    Text("Privacy").foregroundStyle(Brand.secondary)
                } footer: {
                    Text("Hides Hearth Fit during screen recording or mirroring. iOS still allows individual screenshots.")
                        .foregroundStyle(Brand.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                Section {
                    NavigationLink {
                        LiveSettingsView()
                    } label: {
                        HStack {
                            Label("Live Coach", systemImage: "waveform")
                            Spacer()
                            Text(liveCoachStatusText).foregroundStyle(Brand.secondary)
                        }
                    }
                    .accessibilityIdentifier("liveSettings")
                } footer: {
                    Text("Optional voice controls with your own Google Gemini key.")
                        .foregroundStyle(Brand.secondary)
                }
                Section {
                    ForEach(store.log.gyms) { gym in
                        NavigationLink {
                            EditGymView(gym: gym)
                        } label: {
                            HStack {
                                Text(gym.name)
                                if gym.id == store.log.selectedGymID {
                                    Image(systemName: "checkmark").foregroundStyle(Brand.accent)
                                }
                            }
                        }
                    }
                    NavigationLink("Add gym") { EditGymView(gym: Gym(name: "", equipment: [])) }
                } header: {
                    Text("Gym profiles").foregroundStyle(Brand.secondary)
                }
                Section {
                    Toggle("Rest completion alert", isOn: Binding(
                        get: { store.log.effectiveRestAlertsEnabled },
                        set: { store.setRestAlertsEnabled($0) }
                    ))
                    .accessibilityIdentifier("restAlertsToggle")
                    if store.canRequestRestNotifications {
                        Button {
                            store.requestRestNotifications()
                        } label: {
                            Label("Allow rest notifications", systemImage: "bell")
                        }
                        .accessibilityIdentifier("allowRestNotifications")
                    }
                    if store.restActivity.status == .disabledByUser {
                        VStack(alignment: .leading, spacing: 6) {
                            Text("Live Activities are turned off for Hearth Fit in iOS Settings.")
                                .font(.footnote)
                                .foregroundStyle(Brand.secondary)
                            if let settingsURL = URL(string: UIApplication.openSettingsURLString) {
                                Link("Open Settings", destination: settingsURL)
                                    .font(.footnote.weight(.semibold))
                                    .foregroundStyle(Brand.accent)
                            }
                        }
                    }
                    if store.log.effectiveRestAlertsEnabled && store.restAlerts.status == .denied {
                        VStack(alignment: .leading, spacing: 6) {
                            Text("Notifications are turned off for Hearth Fit in iOS Settings.")
                                .font(.footnote)
                                .foregroundStyle(Brand.secondary)
                            if let settingsURL = URL(string: UIApplication.openSettingsURLString) {
                                Link("Open Settings", destination: settingsURL)
                                    .font(.footnote.weight(.semibold))
                                    .foregroundStyle(Brand.accent)
                            }
                        }
                    }
                } header: {
                    Text("Rest timer").foregroundStyle(Brand.secondary)
                } footer: {
                    Text("Get a tap when rest ends in the app. Allow notifications for an alert when your phone is locked or you’re in another app.")
                        .foregroundStyle(Brand.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                Section {
                    HealthButton(compact: true)
                    Label("Saved on this iPhone", systemImage: "lock.fill")
                    if FileManager.default.fileExists(atPath: store.logURL.path) {
                        ShareLink(item: store.logURL) {
                            Label("Export training log as JSON", systemImage: "square.and.arrow.up")
                        }
                        .accessibilityIdentifier("exportJSON")
                    }
                    ShareLink(
                        item: CSVTransferDocument(csv: store.csvExport),
                        preview: SharePreview("Hearth Fit Sets.csv")
                    ) {
                        Label("Export sets (CSV)", systemImage: "tablecells")
                    }
                    .accessibilityIdentifier("exportCSV")
                    Button {
                        importing = true
                    } label: {
                        Label("Import training log (JSON)", systemImage: "square.and.arrow.down")
                    }
                    .disabled(store.log.active != nil)
                    .accessibilityIdentifier("importJSON")
                } header: {
                    Text("Your data").foregroundStyle(Brand.secondary)
                } footer: {
                    Text(store.log.active != nil
                         ? "Finish your active workout before importing. CSV exports include local sets only."
                         : "Exports exclude Health workouts and their private reviews.")
                        .foregroundStyle(Brand.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                Section {
                    Button {
                        showCustomizeTraining = true
                    } label: {
                        Label("Customize training", systemImage: "slider.horizontal.3")
                    }
                    .disabled(store.log.active != nil)
                    .accessibilityIdentifier("customizeTraining")
                    Button(role: .destructive) {
                        confirmResetAll = true
                    } label: {
                        Label("Reset app & clear local data", systemImage: "trash")
                            .foregroundStyle(Brand.danger)
                    }
                    .disabled(store.log.active != nil)
                    .accessibilityIdentifier("resetAllData")
                } header: {
                    Text("Training setup & reset").foregroundStyle(Brand.secondary)
                } footer: {
                    Text("Customize training edits your profile, schedule, gym, and strength benchmarks while keeping your workouts and account state. Resetting erases all local data on this iPhone.")
                        .foregroundStyle(Brand.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .sheet(isPresented: $showCustomizeTraining) {
                NavigationStack {
                    WelcomeView(log: store.log) { showCustomizeTraining = false }
                        .toolbar {
                            ToolbarItem(placement: .cancellationAction) {
                                Button("Close") { showCustomizeTraining = false }
                            }
                        }
                }
            }
            .confirmationDialog("Reset app & clear local data?", isPresented: $confirmResetAll, titleVisibility: .visible) {
                Button("Reset everything", role: .destructive) {
                    guard liveAccess.forget() else {
                        store.message = "Couldn’t remove your Live key. Unlock this iPhone and try again."
                        return
                    }
                    if store.resetAllLocalData() {
                        healthImport.resetLocalData()
                        accountVault.clearLocalCredentialsForAppReset()
                        onboarding.resetForAppReset()
                        dismiss()
                    }
                }
                .accessibilityIdentifier("confirmResetAllData")
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("This erases local workouts, reviews, gyms, routines, settings and the Live Coach key on this iPhone. Apple Health stays unchanged.")
            }
            .formSurface()
            .navigationTitle("Training settings")
            .navigationBarTitleDisplayMode(.inline)
            .navigationDestination(isPresented: $openAccountVault) {
                AccountVaultView()
            }
            .toolbarBackground(Brand.canvas, for: .navigationBar)
            .toolbarBackground(.visible, for: .navigationBar)
            .toolbar { Button("Done") { dismiss() } }
            .fileImporter(isPresented: $importing, allowedContentTypes: [.json]) { result in
                switch result {
                case .success(let url):
                    do {
                        let preview = try store.inspectImport(from: url)
                        pendingImport = PendingImport(preview: preview)
                    } catch {
                        importError = error.localizedDescription
                    }
                case .failure(let error):
                    if (error as? CocoaError)?.code != .userCancelled {
                        importError = error.localizedDescription
                    }
                }
            }
            .sheet(item: $pendingImport) { pending in
                ImportPreviewSheet(preview: pending.preview)
            }
            .alert("Couldn’t import log", isPresented: Binding(
                get: { importError != nil },
                set: { if !$0 { importError = nil } }
            )) {
                Button("OK") { importError = nil }
            } message: {
                Text(importError ?? "")
            }
        }
    }
}

private struct CSVTransferDocument: Transferable {
    let csv: String

    static var transferRepresentation: some TransferRepresentation {
        DataRepresentation(exportedContentType: .commaSeparatedText) { document in
            Data(document.csv.utf8)
        }
        .suggestedFileName("Hearth Fit Sets.csv")
    }
}

private struct PendingImport: Identifiable {
    let id = UUID()
    let preview: LogImportPreview
}

private struct ImportPreviewSheet: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dismiss) private var dismiss
    let preview: LogImportPreview
    @State private var replaceError: String?

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    summaryRow("Gyms", value: String(preview.gymCount))
                    summaryRow("Workouts", value: String(preview.workoutCount))
                    summaryRow("Logged sets", value: String(preview.setCount))
                    summaryRow("Saved routines", value: String(preview.routineCount))
                    summaryRow("Preferences", value: String(preview.preferenceCount))
                    summaryRow("Strength profile", value: preview.hasStrengthProfile ? "Included" : "None")
                    if preview.hasActiveWorkout {
                        Label("Includes an active workout that will resume on Today.", systemImage: "figure.strengthtraining.traditional")
                            .font(.footnote)
                            .foregroundStyle(Brand.secondary)
                    }
                } header: {
                    Text("Backup summary").foregroundStyle(Brand.secondary)
                } footer: {
                    Text("Importing replaces your current local log. Export a backup first if you want to keep your current data. Import clears private reviews of Apple Health workouts and turns off Health access in Hearth Fit.")
                        .foregroundStyle(Brand.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }

                Section {
                    Button(role: .destructive) {
                        if store.applyImport(preview) {
                            dismiss()
                        } else {
                            replaceError = store.message ?? "Couldn’t replace your local log."
                        }
                    } label: {
                        Text("Replace local log")
                            .frame(maxWidth: .infinity, minHeight: 44)
                            .contentShape(Rectangle())
                    }
                    .accessibilityIdentifier("confirmImport")
                }
            }
            .formSurface()
            .navigationTitle("Import training log")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                        .accessibilityIdentifier("cancelImport")
                }
            }
            .alert("Couldn’t import log", isPresented: Binding(
                get: { replaceError != nil },
                set: { if !$0 { replaceError = nil } }
            )) {
                Button("OK") { replaceError = nil }
            } message: {
                Text(replaceError ?? "")
            }
        }
    }

    private func summaryRow(_ title: String, value: String) -> some View {
        LabeledContent(title) {
            Text(value)
                .monospacedDigit()
                .foregroundStyle(Brand.secondary)
        }
        .accessibilityValue(value)
    }
}

struct PreferencesView: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dynamicTypeSize) private var type
    @State private var search = ""
    @State private var selected: Exercise?
    @State private var preview: MovementRoutine?
    @State private var filter: Preference?
    let closeSettings: () -> Void

    private var matches: [Exercise] {
        Exercise.allCases.filter { lift in
            let preference = store.log.preferences[lift] ?? .neutral
            return (filter == nil || filter == preference) && lift.matchesLibrarySearch(search)
        }
    }

    var body: some View {
        List {
            Section {
                Picker("Show", selection: $filter) {
                    Text("All exercises").tag(nil as Preference?)
                    ForEach([Preference.preferred, .less, .excluded, .neutral], id: \.self) { preference in
                        Text(preference == .excluded ? "Excluded" : preference.label).tag(Optional(preference))
                    }
                }.accessibilityIdentifier("filterRatings")
            } footer: {
                Text("Tap a picture to watch a rep. Thumbs change how often a lift appears. Tap the name to add a note or exclude it.")
            }
            if matches.isEmpty {
                Text("No exercises match this search or filter.").foregroundStyle(.secondary)
            }
            ForEach(TrainingGroup.allCases, id: \.self) { group in
                let lifts = matches.filter { $0.muscle.group == group }
                if !lifts.isEmpty {
                    Section(group.rawValue) {
                        ForEach(lifts) { lift in
                            row(lift)
                        }
                    }
                }
            }
        }
        .formSurface()
        .searchable(text: $search, prompt: "Exercise, muscle or equipment")
        .navigationTitle("Exercise preferences")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar { Button("Done", action: closeSettings) }
        .sheet(item: $selected) { PreferenceEditor(exercise: $0) }
        .fullScreenCover(item: $preview) { RoutinePreview(routine: $0) }
    }

    private func row(_ lift: Exercise) -> some View {
        let current = store.log.preferences[lift] ?? .neutral
        let layout = type > .xxLarge
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 0))
            : AnyLayout(HStackLayout(spacing: 6))
        return layout {
            WatchExerciseButton(exercise: lift) {
                preview = MovementRoutine(exercise: lift)
            }
            Button { selected = lift } label: {
                VStack(alignment: .leading, spacing: 4) {
                    HStack(spacing: 6) {
                        Text(lift.title).font(.subheadline.weight(.medium))
                        if lift.isCore {
                            let tint = Brand.color(for: lift.muscle.group)
                            Text("Core")
                                .font(.caption2.weight(.semibold))
                                .foregroundStyle(tint)
                                .padding(.horizontal, 5)
                                .padding(.vertical, 2)
                                .background(tint.opacity(0.14), in: Plate(cut: 3))
                        }
                    }
                    if let note = store.log.preferenceNotes?[lift] {
                        Text(note).font(.footnote).foregroundStyle(.secondary)
                    }
                }
                .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                .multilineTextAlignment(.leading)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("preferenceEditor.\(lift.rawValue)")
            .accessibilityValue(current.label)
            if current == .excluded {
                Button("Restore") { store.setPreference(.neutral, for: lift) }
                    .font(.subheadline.weight(.semibold))
                    .buttonStyle(.borderless)
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("restore.\(lift.rawValue)")
            } else {
                RatingControls(exercise: lift, current: current) { preference in
                    store.setPreference(preference, for: lift)
                }
            }
        }
    }
}

private struct PreferenceEditor: View {
    @Environment(\.dismiss) private var dismiss
    let exercise: Exercise

    var body: some View {
        NavigationStack {
            Form { ExercisePreferenceSection(exercise: exercise) { dismiss() } }
                .formSurface()
                .navigationTitle(exercise.title)
                .navigationBarTitleDisplayMode(.inline)
                .scrollDismissesKeyboard(.interactively)
                .toolbar { Button("Close") { dismiss() } }
        }
        .presentationDetents([.medium, .large])
    }
}
