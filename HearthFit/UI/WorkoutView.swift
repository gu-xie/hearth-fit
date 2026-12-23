import SwiftUI

struct WorkoutView: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dynamicTypeSize) private var type
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var sheet: WorkoutSheet?
    @State private var draftSheetOpen = false
    @State private var expanded: Exercise?
    @State private var rating = false
    @State private var preview: MovementRoutine?
    @State private var spotlight: Exercise?
    @State private var spotlightPlayback: MovementPlaybackState?
    @State private var spotlightPreviewPlayback: MovementPlaybackState?
    @State private var previewFromSpotlight = false
    let gym: Gym

    private var method: TrainingMethod { store.log.method }
    private var oneOff: Bool { store.isReplay || store.split.method == nil }
    private var upcoming: Split { store.upcomingDays.dropFirst().first ?? store.nextDay }
    private var spotlightLift: Exercise? {
        if let spotlight, store.exercises.contains(spotlight) { return spotlight }
        return store.exercises.first
    }
    private var targetMuscles: [Muscle] {
        var seen = Set<Muscle>()
        let fromLineup = store.exercises.map(\.muscle).filter { seen.insert($0).inserted }
        if !fromLineup.isEmpty { return fromLineup }
        let allowed = Set(store.split.groups)
        return Muscle.allCases.filter { allowed.contains($0.group) }
    }

    var body: some View {
        DuoSplitPane(spacing: 8, leadingFraction: 0.45) {
            header
        } leading: { wide in
            VStack(alignment: .leading, spacing: 12) {
                VStack(alignment: .leading, spacing: 3) {
                    ViewThatFits(in: .horizontal) {
                        HStack(spacing: 10) {
                            MethodButton { sheet = .method }.fixedSize()
                            Spacer(minLength: 2)
                            modeMenu.fixedSize()
                        }
                        VStack(alignment: .leading, spacing: 0) {
                            MethodButton { sheet = .method }
                            modeMenu
                        }
                    }
                    if oneOff {
                        HStack(spacing: 10) {
                            if let routineName = store.activeRoutineName {
                                Text("Routine · \(routineName)")
                                    .font(.subheadline.weight(.semibold))
                                    .accessibilityIdentifier("routineProvenance")
                            } else {
                                Text(store.isReplay ? "\(store.split.rawValue) · From journal" : store.split.rawValue)
                                    .font(.subheadline.weight(.semibold))
                            }
                            Spacer()
                            Button("Back to \(store.nextDay.shortTitle)") {
                                store.resumeRotation()
                            }
                            .font(.footnote.weight(.semibold))
                            .frame(minHeight: 44)
                            .accessibilityIdentifier("returnToPlan")
                        }
                        .padding(.horizontal, 12)
                        .background(Brand.surface, in: Plate())
                    } else if method.days.count > 1 {
                        DayTrack()
                        if let rotation = store.rotation(for: method) {
                            Label(rotation.reason, systemImage: "book.closed")
                                .font(.footnote).foregroundStyle(Brand.secondary)
                                .fixedSize(horizontal: false, vertical: true)
                                .padding(.vertical, 4)
                                .accessibilityIdentifier("today.rotation")
                        }
                    }
                    ViewThatFits(in: .horizontal) {
                        HStack(spacing: 10) {
                            gymMenu.fixedSize()
                            Spacer(minLength: 0)
                            equipmentButton.fixedSize()
                            Spacer(minLength: 0)
                            durationMenu.fixedSize()
                        }
                        VStack(alignment: .leading, spacing: 0) {
                            gymMenu
                            ViewThatFits(in: .horizontal) {
                                HStack { equipmentButton.fixedSize(); Spacer(); durationMenu.fixedSize() }
                                VStack(alignment: .leading) { equipmentButton; durationMenu }
                            }
                        }
                    }
                    if let timing = store.timing {
                        TimeSummary(timing: timing) { sheet = .timing }
                    }
                }
                .animation(reduceMotion ? nil : .easeInOut(duration: 0.22), value: method)
                .frame(maxWidth: .infinity, alignment: .leading)

                if wide && !store.exercises.isEmpty {
                    targetReadinessStrip
                    if let lift = spotlightLift {
                        spotlightCard(lift)
                    }
                }
            }
        } trailing: { wide in
            if store.exercises.isEmpty {
                ContentUnavailableView {
                    Label("No matching exercises", systemImage: "dumbbell")
                } description: {
                    Text("Try another training day or review your equipment and exclusions.")
                } actions: {
                    if !store.eligibleDraftAdditions.isEmpty {
                        Button("Add exercise") { sheet = .addExercise }
                            .accessibilityIdentifier("addDraftExercise")
                    }
                    Button("Review settings") { sheet = .settings }
                }
            } else {
                lineup(wide: wide)
            }
        }
        .safeAreaInset(edge: .bottom, spacing: 0) {
            if !store.exercises.isEmpty {
                ActionBar {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(store.split.rawValue).font(.subheadline.weight(.semibold))
                        if type < .accessibility3 {
                            Text(subtotal).font(.caption).foregroundStyle(Brand.secondary)
                                .accessibilityIdentifier("nextDay")
                        }
                    }
                } action: {
                    Button {
                        if store.needsWeights { sheet = .weights } else { store.start() }
                    } label: {
                        HStack(spacing: 10) {
                            Text(store.needsWeights ? "Review weights" : "Start workout")
                            if !type.isAccessibilitySize { Image(systemName: "arrow.right").font(.footnote.bold()) }
                        }
                    }.accessibilityIdentifier("start")
                }
            }
        }
        .sheet(item: $sheet) { selected in
            switch selected {
            case .settings: SettingsView()
            case .equipment: GymEditorSheet(gym: gym)
            case .newGym: GymEditorSheet(gym: Gym(name: "", equipment: [], unit: gym.unit))
            case .method: MethodPickerView()
            case .weights: WeightSetupView(gym: gym)
            case .timing: if let timing = store.timing { TimingView(timing: timing) }
            case .routines: RoutinesView()
            case .saveRoutine:
                SaveRoutineSheet(
                    initialName: "\(store.split.shortTitle) routine",
                    lifts: store.exercises,
                    initialPinned: store.held
                ) { name, pinned, mode in
                    store.saveCurrentDraftAsRoutine(name: name, pinned: pinned, defaultMode: mode)
                }
            case .addExercise:
                AddExerciseSheet(
                    exercises: Exercise.allCases.filter {
                        gym.supports($0)
                            && store.log.preferences[$0] != .excluded
                            && !(store.split == .light && $0.heavy)
                    },
                    selected: Set(store.exercises),
                    gym: gym,
                    light: store.split == .light,
                    canRemoveLast: false,
                    onAdd: { store.addDraftExercise($0) },
                    onRemove: { store.removeDraftExercise($0) }
                )
            case .exercise(let lift): ExerciseView(gym: gym, exercise: lift)
            }
        }
        .fullScreenCover(item: $preview) { routine in
            // Starting replaces Today. The guide owns its lock so it also
            // releases it when the presenting view has already disappeared.
            RoutinePreview(
                routine: routine,
                initialPlayback: previewFromSpotlight ? spotlightPreviewPlayback : nil,
                firstLift: firstLift(in: routine),
                onStart: store.needsWeights ? nil : { store.start() },
                onClose: { state in
                    if previewFromSpotlight {
                        spotlightPreviewPlayback = nil
                        previewFromSpotlight = false
                        if let current = spotlightLift, state.exercise == current {
                            spotlightPlayback = state
                        }
                    }
                    store.endDraftSheet()
                }
            )
        }
        .onChange(of: isDraftSheet) { _, open in updateDraftSheet(open) }
        .onChange(of: store.exercises) { _, next in
            expanded = nil
            if let current = spotlight, !next.contains(current) {
                spotlight = next.first
            } else if spotlight == nil {
                spotlight = next.first
            }
        }
        .onChange(of: store.split) { rating = false }
        .onDisappear { updateDraftSheet(false) }
    }

    private func firstLift(in routine: MovementRoutine) -> Exercise? {
        guard !store.needsWeights, !store.draftSupersets.isEmpty else { return nil }
        let lifts = routine.items.compactMap { item -> PlannedLift? in
            guard let targets = item.targets else { return nil }
            return PlannedLift(exercise: item.id, sets: targets, supersetID: store.draftSupersets[item.id])
        }
        let plan = WorkoutPlan(gym: gym, split: store.split, minutes: store.minutes, lifts: lifts)
        return plan.firstGuidedLift
    }

    private var isDraftSheet: Bool {
        switch sheet {
        case .weights, .exercise, .routines, .saveRoutine, .addExercise: true
        default: false
        }
    }

    private func updateDraftSheet(_ open: Bool) {
        guard open != draftSheetOpen else { return }
        draftSheetOpen = open
        if open { store.beginDraftSheet() } else { store.endDraftSheet() }
    }

    private var header: some View {
        HStack(spacing: 4) {
            VStack(alignment: .leading, spacing: 4) {
                HearthSignature(scale: 0.77)
                if let name = store.log.strengthProfile?.preferredName {
                    Text("Hi, \(name)").font(.subheadline.weight(.medium))
                        .foregroundStyle(Brand.secondary)
                        .lineLimit(1)
                        .accessibilityIdentifier("today.greeting")
                }
            }
            Spacer(minLength: 0)
            Button { sheet = .routines } label: {
                HStack(spacing: 6) {
                    Image(systemName: store.savedRoutines.isEmpty ? "bookmark" : "bookmark.fill")
                    if type <= .xLarge { Text("Routines") }
                }
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(Brand.accent)
                .frame(minWidth: 44, minHeight: 44).contentShape(Rectangle())
            }
            .accessibilityLabel("Routines")
            .accessibilityHint("Choose a training day or a saved routine")
            .accessibilityIdentifier("openRoutines")
            Button { sheet = .settings } label: {
                Image(systemName: "slider.horizontal.3").font(.body.weight(.medium))
                    .frame(width: 44, height: 44).contentShape(Rectangle())
            }
            .accessibilityLabel("Training settings")
            .accessibilityIdentifier("settings")
        }
    }

    private var subtotal: String {
        if oneOff { return "Then \(upcoming.shortTitle)" }
        if method.days.count > 1 { return "Next · \(upcoming.shortTitle)" }
        if let n = store.timing?.warmups, n > 0 {
            return "\(n) warm-up\(n == 1 ? "" : "s") included"
        }
        return "\(store.exercises.count) lifts · \(store.minutes) min"
    }

    private var modeMenu: some View {
        Menu {
            Section("This workout only") {
                Button("Standard", systemImage: "dumbbell") { store.resumeRotation() }
                Button("Fresh muscles", systemImage: "sparkle") { store.switchTo(.fresh) }
                Button("Light day", systemImage: "leaf") { store.switchTo(.light) }
            }
        } label: {
            HStack(spacing: 5) {
                Text(oneOff ? "One-off" : "Standard").font(.subheadline.weight(.medium))
                Image(systemName: "chevron.down").font(.caption2.bold())
            }
            .foregroundStyle(Brand.secondary).frame(minHeight: 44)
        }
        .accessibilityIdentifier("sessionMode")
        .accessibilityLabel("Today's mode")
    }

    private var durationMenu: some View {
        Menu {
            ForEach([20, 30, 45, 60], id: \.self) { minutes in
                Button("\(minutes) min") { store.setDuration(minutes) }
            }
        } label: { control("\(store.minutes) min", symbol: "clock") }
        .accessibilityIdentifier("duration")
    }

    private var gymMenu: some View {
        Menu {
            ForEach(store.log.gyms) { gym in
                Button(gym.name) { store.choose(gym) }
            }
            Divider()
            Button("Edit equipment", systemImage: "slider.horizontal.3") { sheet = .equipment }
            Button("Add gym", systemImage: "plus") { sheet = .newGym }
        } label: { control(gym.name, symbol: "location") }
        .accessibilityIdentifier("gym")
    }

    private var equipmentButton: some View {
        Button { sheet = .equipment } label: {
            Label("Equipment", systemImage: "dumbbell")
                .font(.footnote.weight(.semibold))
                .frame(minHeight: 44).contentShape(Rectangle())
        }
        .accessibilityIdentifier("editEquipment")
    }

    private func control(_ title: String, symbol: String) -> some View {
        HStack(spacing: 7) {
            Image(systemName: symbol).foregroundStyle(Brand.accent)
            Text(title).multilineTextAlignment(.leading)
            Image(systemName: "chevron.down").font(.caption2.bold()).foregroundStyle(Brand.secondary)
        }
        .font(.subheadline.weight(.medium)).foregroundStyle(Brand.text)
        .frame(minHeight: 44).contentShape(Rectangle())
    }

    private var guideControls: some View {
        let layout = type.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 2))
            : AnyLayout(HStackLayout(spacing: 16))
        return layout {
            if rating {
                SectionHeading("Today’s lifts")
            } else {
                Button {
                    if preview == nil, let routine = store.movementRoutine() {
                        store.beginDraftSheet()
                        preview = routine
                    }
                } label: {
                    Label("Guide", systemImage: "play.circle.fill")
                        .frame(minHeight: 44)
                }
                .accessibilityLabel("Preview routine")
                .accessibilityIdentifier("previewRoutine")
                if !store.needsWeights, store.exercises.contains(where: { gym.range(for: $0) != nil }) {
                    Button { sheet = .weights } label: {
                        Text("Weights").frame(minHeight: 44)
                    }
                    .accessibilityLabel("Edit weights")
                    .accessibilityIdentifier("editDraftWeights")
                }
            }
        }
    }

    private var lineupActions: some View {
        let layout = type > .accessibility1
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 2))
            : AnyLayout(HStackLayout(spacing: 14))
        return layout {
            Button { rating.toggle() } label: {
                Label(rating ? "Done" : "Rate", systemImage: rating ? "checkmark" : "hand.thumbsup")
                    .frame(minHeight: 44)
            }
            .accessibilityIdentifier("rateLifts")
            if !rating {
                Button { sheet = .addExercise } label: {
                    Label("Add", systemImage: "plus")
                        .frame(minHeight: 44)
                }
                .accessibilityIdentifier("addDraftExercise")
                .disabled(store.eligibleDraftAdditions.isEmpty)
                Button { store.shuffle() } label: {
                    Label(store.held.isEmpty ? "Mix" : "Mix rest", systemImage: "shuffle")
                        .frame(minWidth: 52, minHeight: 44)
                }
                .accessibilityIdentifier("shuffle")
                .disabled(store.held.count == store.exercises.count)
            }
        }
    }

    private var targetReadinessStrip: some View {
        let levels = store.log.recovery(at: .now, including: store.recoveryActivities)
        return VStack(alignment: .leading, spacing: 4) {
            IndexLabel("Target muscles", tint: Brand.secondary)
            WrapLayout(spacing: 5, lineSpacing: 5) {
                ForEach(targetMuscles) { muscle in
                    let pct = levels[muscle]
                    let tint: Color = {
                        guard let pct else { return Brand.secondary }
                        if pct >= 80 { return Brand.success }
                        if pct >= 50 { return Brand.caution }
                        return Brand.danger
                    }()
                    HStack(spacing: 4) {
                        Circle()
                            .fill(tint)
                            .frame(width: 6, height: 6)
                            .accessibilityHidden(true)
                        Text(muscle.rawValue)
                            .foregroundStyle(Brand.text)
                        Text(pct.map { "\($0)%" } ?? "–")
                            .monospacedDigit()
                            .foregroundStyle(tint)
                    }
                    .font(.caption.weight(.semibold))
                    .padding(.horizontal, 8)
                    .padding(.vertical, 4)
                    .background(Brand.surface, in: Plate(cut: 5))
                    .overlay {
                        Plate(cut: 5).stroke(tint.opacity(0.35), lineWidth: 0.7)
                    }
                    .accessibilityElement(children: .combine)
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func spotlightCard(_ lift: Exercise) -> some View {
        let index = store.exercises.firstIndex(of: lift) ?? 0
        let count = store.exercises.count
        let tint = Brand.color(for: lift.muscle.group)
        let plan = store.preview(lift)
        return VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 6) {
                IndexLabel(String(format: "%02d", index + 1), tint: tint)
                Text(lift.title)
                    .font(.subheadline.weight(.semibold)).tracking(-0.2)
                    .foregroundStyle(Brand.text)
                    .lineLimit(1)
                    .multilineTextAlignment(.leading)
                Spacer(minLength: 4)
                if count > 1 {
                    Button {
                        let prev = (index - 1 + count) % count
                        spotlight = store.exercises[prev]
                    } label: {
                        Image(systemName: "chevron.left")
                            .font(.caption.bold())
                            .frame(width: 44, height: 44)
                            .background(Brand.raised, in: Plate(cut: 6))
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .foregroundStyle(Brand.accent)
                    .accessibilityLabel("Previous movement")
                    .accessibilityIdentifier("spotlightPrev")

                    Button {
                        let next = (index + 1) % count
                        spotlight = store.exercises[next]
                    } label: {
                        Image(systemName: "chevron.right")
                            .font(.caption.bold())
                            .frame(width: 44, height: 44)
                            .background(Brand.raised, in: Plate(cut: 6))
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .foregroundStyle(Brand.accent)
                    .accessibilityLabel("Next movement")
                    .accessibilityIdentifier("spotlightNext")
                }
            }

            ActiveMovement(
                exercise: lift,
                covered: sheet != nil || preview != nil,
                syncedPlayback: $spotlightPlayback,
                maxStageWidth: 320,
                expandIdentifier: "spotlightExpand",
                onDisappearState: { state in
                    if preview == nil {
                        spotlightPlayback = state
                    }
                }
            ) { playback in
                previewFromSpotlight = true
                spotlightPreviewPlayback = playback
                store.beginDraftSheet()
                preview = store.movementRoutine(focus: lift) ?? MovementRoutine(exercise: lift)
            }

            WrapLayout(spacing: 6, lineSpacing: 6) {
                spotlightChip(lift.muscle.rawValue, tint: tint)
                spotlightChip(lift.tier.rawValue, tint: Brand.accent)
                spotlightChip(lift.equipmentLabel, tint: Brand.secondary)
            }

            HStack(spacing: 8) {
                Text(subtitle(lift, plan: plan))
                    .font(.footnote.weight(.medium).monospacedDigit())
                    .foregroundStyle(Brand.secondary)
                    .lineLimit(2)
                Spacer(minLength: 4)
                Button {
                    sheet = .exercise(lift)
                } label: {
                    Text("Customize")
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(Brand.accent)
                        .padding(.horizontal, 10)
                        .frame(minHeight: 44)
                        .background(Brand.raised, in: Plate(cut: 6))
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("spotlightCustomize")
            }
        }
        .padding(10)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Brand.surface, in: Plate(cut: 10))
    }

    private func spotlightChip(_ text: String, tint: Color) -> some View {
        Text(text)
            .font(.caption.weight(.semibold))
            .foregroundStyle(Brand.text)
            .padding(.horizontal, 8)
            .padding(.vertical, 4)
            .background(Brand.raised, in: Plate(cut: 4))
            .overlay {
                Plate(cut: 4).stroke(tint.opacity(0.45), lineWidth: 0.7)
            }
    }

    private func lineup(wide: Bool) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 8) {
                    guideControls.fixedSize()
                    Spacer(minLength: 0)
                    lineupActions.fixedSize()
                }
                VStack(alignment: .leading, spacing: 2) {
                    guideControls
                    lineupActions
                }
            }
            .font(.subheadline.weight(.semibold))
            .foregroundStyle(Brand.accent)
            if rating {
                Text("More often or less often. Tap again to clear. Changes apply the next time you mix or plan.")
                    .font(.footnote).foregroundStyle(Brand.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.bottom, 10)
            }
            Rule()
            ForEach(Array(store.exercises.enumerated()), id: \.element) { index, lift in
                VStack(spacing: 0) {
                    exerciseRow(lift, number: index + 1, wide: wide)
                    Rule()
                }
                .transition(reduceMotion ? .identity : .opacity.combined(with: .offset(y: 7)))
            }
            if !rating {
                Label(reason, systemImage: store.held.isEmpty ? "lightbulb" : "pin.fill")
                    .font(.caption).foregroundStyle(Brand.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.top, 13)
                Button { sheet = .saveRoutine } label: {
                    Label("Save routine", systemImage: "bookmark.badge.plus")
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(Brand.accent)
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                }
                .disabled(!store.canSaveCurrentDraftAsRoutine)
                .accessibilityIdentifier("saveRoutine")
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .animation(reduceMotion ? nil : .easeInOut(duration: 0.24), value: store.exercises)
        .animation(reduceMotion ? nil : .spring(duration: 0.28, bounce: 0.08), value: rating)
    }

    private var reason: String {
        guard let first = store.exercises.first else { return "" }
        if !store.held.isEmpty { return "Pinned lifts stay in place when you mix. Tap a pin to release it." }
        if store.split == .light { return "Two shorter sets per lift today. Your rotation stays in place." }
        if store.log.preferences[first] == .preferred { return "\(first.title) leads because you gave it a thumbs-up." }
        if let level = store.log.recovery(at: .now, including: store.recoveryActivities)[first.muscle] {
            return "\(first.title) first. Your \(first.muscle.rawValue.lowercased()) recovery estimate is \(level)%."
        }
        if store.split != .light && store.log.effectiveAnchorHeavyBarbellFirst && first.heavy {
            return "\(first.title) anchors today’s workout as your primary barbell lift."
        }
        if store.split == .fresh { return "Your least recently trained muscles get priority today." }
        return "Pin a lift to keep it when you mix. Tap a lift to swap it."
    }

    private func exerciseRow(_ exercise: Exercise, number: Int, wide: Bool) -> some View {
        let plan = store.preview(exercise)
        let held = store.held.contains(exercise)
        let preference = store.log.preferences[exercise] ?? .neutral
        let tint = Brand.color(for: exercise.muscle.group)
        let showsRamp = exercise.heavy && (expanded ?? store.exercises.first(where: { $0.heavy })) == exercise
        let isSpotlighted = wide && !rating && spotlightLift == exercise
        return HStack(spacing: 0) {
            if isSpotlighted {
                Plate(cut: 1).fill(tint)
                    .frame(width: 3)
                    .padding(.vertical, 6)
                    .padding(.trailing, 8)
            }
            VStack(alignment: .leading, spacing: 5) {
                let layout = type.isAccessibilitySize
                    ? AnyLayout(VStackLayout(alignment: .leading, spacing: 1))
                    : AnyLayout(HStackLayout(spacing: 7))
                layout {
                    Button {
                        spotlight = exercise
                        sheet = .exercise(exercise)
                    } label: {
                        HStack(alignment: .firstTextBaseline, spacing: 10) {
                            IndexLabel(String(format: "%02d", number), tint: tint)
                            VStack(alignment: .leading, spacing: 4) {
                                HStack(spacing: 5) {
                                    Text(exercise.title).font(.subheadline.weight(.semibold)).tracking(-0.2)
                                    if !rating && preference != .neutral {
                                        Image(systemName: preference.symbol + ".fill")
                                            .font(.caption2).foregroundStyle(preference == .less ? Brand.caution : tint)
                                            .accessibilityLabel(preference.label)
                                    }
                                }
                                Text(subtitle(exercise, plan: plan))
                                    .font(.footnote.monospacedDigit()).foregroundStyle(Brand.secondary)
                                if let note = progressNote(for: exercise) {
                                    Label(note, systemImage: "arrow.up.right")
                                        .font(.caption.weight(.medium))
                                        .foregroundStyle(Brand.success)
                                        .fixedSize(horizontal: false, vertical: true)
                                }
                            }.multilineTextAlignment(.leading)
                            Spacer(minLength: 0)
                            if !rating { Image(systemName: "chevron.right").font(.caption2.bold()).foregroundStyle(Brand.secondary) }
                        }
                        .frame(maxWidth: .infinity, minHeight: 46)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("exercise.\(exercise.rawValue)")
                    if rating {
                        RatingControls(exercise: exercise, current: preference) { value in
                            store.setPreference(value, for: exercise, keepOrder: true)
                        }
                    } else {
                        Button { store.toggleHold(exercise) } label: {
                            Image(systemName: held ? "pin.fill" : "pin")
                                .rotationEffect(.degrees(held ? 0 : 25))
                                .animation(reduceMotion ? nil : .spring(duration: 0.27, bounce: 0.28), value: held)
                                .font(.subheadline.weight(.medium)).foregroundStyle(held ? Brand.accent : Brand.secondary)
                                .frame(width: 44, height: 44).contentShape(Rectangle())
                        }
                        .accessibilityLabel((held ? "Release " : "Hold ") + exercise.title)
                        .accessibilityIdentifier("hold.\(exercise.rawValue)")
                        .sensoryFeedback(.selection, trigger: held)
                    }
                }
                if let plan, exercise.heavy && !rating {
                    if showsRamp {
                        SetDiagram(sets: plan.sets, unit: gym.unit, tint: tint)
                            .padding(.vertical, 5)
                    } else {
                        Button { expanded = exercise } label: {
                            Label("Show ramp", systemImage: "chart.bar.fill")
                                .font(.footnote.weight(.medium)).frame(minHeight: 44)
                        }.foregroundStyle(tint).padding(.leading, 26)
                    }
                }
            }
            .padding(.vertical, 7)
        }
        .padding(.horizontal, isSpotlighted ? 6 : 0)
        .background(isSpotlighted ? Brand.surface.opacity(0.65) : Color.clear, in: Plate(cut: 6))
    }

    private func progressNote(for exercise: Exercise) -> String? {
        guard !store.isReplay, store.loads[exercise] == nil, gym.range(for: exercise) != nil,
              let suggestion = store.suggestions[exercise], suggestion.change == .progress,
              case let .history(previous, _) = suggestion.basis,
              let load = suggestion.load, load > previous.load, previous.unit == gym.unit else { return nil }
        let each = exercise.perHand ? " each" : ""
        return "Up from \(previous.load.loadLabel) \(gym.unit.rawValue)\(each) after two full sessions."
    }

    private func subtitle(_ lift: Exercise, plan: PlannedLift?) -> String {
        let unit = gym.unit.rawValue + (lift.perHand ? " each" : "")
        let muscleLabel = lift.isCore ? "Core" : lift.muscle.rawValue
        let scheme = store.log.loadingScheme(for: lift)
        let schemeSuffix = scheme != lift.defaultScheme ? " · \(scheme.label)" : ""
        if let plan {
            let working = plan.sets.filter { !$0.isWarmup }
            let workReps = working.map(\.reps)
            let workLoads = working.map(\.load)
            let isStandardHeavy: Bool = {
                guard lift.heavy, workReps == [5, 4, 3], let top = workLoads.last,
                      let standard = try? PlannedLift.build(lift, in: gym, topLoad: top, light: false) else {
                    return false
                }
                return standard.sets.filter { !$0.isWarmup } == working
            }()
            let sets = setsLabel(for: lift, working: working, isStandardHeavy: isStandardHeavy)
            let warmupPrefix = (!lift.heavy && plan.warmups > 0) ? "\(plan.warmups) warm-up\(plan.warmups == 1 ? "" : "s") · " : ""
            if let maxLoad = workLoads.max(), maxLoad == 0 {
                return "\(warmupPrefix)\(muscleLabel) · \(sets)\(schemeSuffix)"
            }
            if lift.allowsAddedWeight, let maxLoad = workLoads.max(), maxLoad > 0 {
                return "\(warmupPrefix)\(sets) · \(lift.loadDisplay(maxLoad, unit: gym.unit))\(schemeSuffix)"
            }
            if !isStandardHeavy,
               let firstLoad = workLoads.first,
               workLoads.count > 1,
               !workLoads.allSatisfy({ abs($0 - firstLoad) < 1e-6 }) {
                let loadSequence = workLoads.map(\.loadLabel).joined(separator: ", ")
                return "\(warmupPrefix)\(sets) · \(loadSequence) \(unit)\(schemeSuffix)"
            }
            let weight = workLoads.last ?? plan.sets.last?.load
            guard let weight else { return "\(warmupPrefix)\(sets) · Choose weight\(schemeSuffix)" }
            if weight == 0 { return "\(warmupPrefix)\(muscleLabel) · \(sets)\(schemeSuffix)" }
            let prefix = lift.heavy ? "Up to " : ""
            return "\(warmupPrefix)\(sets) · \(prefix)\(weight.loadLabel) \(unit)\(schemeSuffix)"
        }
        let previewTop = store.suggestions[lift]?.load ?? gym.range(for: lift)?.minimum ?? 0
        let estimated = store.preview(lift, topLoad: previewTop)
        let estWorking = estimated?.sets.filter { !$0.isWarmup } ?? []
        let estWarmupPrefix = (!lift.heavy && (estimated?.warmups ?? 0) > 0)
            ? "\(estimated!.warmups) warm-up\(estimated!.warmups == 1 ? "" : "s") · "
            : ""
        let estStandardHeavy: Bool = {
            guard lift.heavy, estWorking.map(\.reps) == [5, 4, 3], let top = estWorking.last?.load,
                  let standard = try? PlannedLift.build(lift, in: gym, topLoad: top, light: false) else {
                return false
            }
            return standard.sets.filter { !$0.isWarmup } == estWorking
        }()
        let sets = setsLabel(for: lift, working: estWorking, isStandardHeavy: estStandardHeavy)
        guard let weight = store.suggestions[lift]?.load else { return "\(estWarmupPrefix)\(sets) · Choose weight\(schemeSuffix)" }
        if weight == 0 { return "\(estWarmupPrefix)\(muscleLabel) · \(sets)\(schemeSuffix)" }
        return "\(estWarmupPrefix)\(sets) · Try \(weight.loadLabel) \(unit)\(schemeSuffix)"
    }

    private func setsLabel(for lift: Exercise, working: [SetTarget], isStandardHeavy: Bool) -> String {
        let workReps = working.map(\.reps)
        if isStandardHeavy {
            return "3 sets"
        } else if let first = workReps.first, workReps.allSatisfy({ $0 == first }) {
            return "\(workReps.count) × \(first)"
        } else if !workReps.isEmpty {
            return "\(workReps.map(String.init).joined(separator: ", ")) reps"
        } else {
            return lift.heavy ? "3 sets" : (store.split == .light ? "2 × 6" : "3 × 10")
        }
    }
}

private enum WorkoutSheet: Identifiable {
    case settings, method, timing, weights, equipment, newGym, routines, saveRoutine, addExercise, exercise(Exercise)
    var id: String {
        switch self {
        case .settings: "settings"
        case .equipment: "equipment"
        case .newGym: "newGym"
        case .method: "method"
        case .timing: "timing"
        case .weights: "weights"
        case .routines: "routines"
        case .saveRoutine: "saveRoutine"
        case .addExercise: "addExercise"
        case .exercise(let lift): lift.rawValue
        }
    }
}
