import SwiftUI

struct MusclesView: View {
    @Environment(HealthV5Store.self) private var health
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dynamicTypeSize) private var type
    @State private var showMap = false
    @State private var order = RecoveryOrder.group
    @State private var showMethod = false
    @State private var showTrends = false
    @State private var selected: Muscle?

    var body: some View {
        TimelineView(.periodic(from: .now, by: 60)) { clock in
            let now = health.resolvedLiveDate(timelineDate: clock.date)
            let levels = store.displayLog.recovery(at: now, including: store.recoveryActivities)
            let matches = HealthMatches(sessions: store.displayLog.history, imports: store.recoveryActivities)
            let activities = matches.standalone
                .filter { !$0.recoveryPoints(at: now).isEmpty }
            let imports = activities.count
            let feelings = store.displayLog.recentFeelings(at: now, including: store.recoveryActivities)
            let latest = latestActivity(at: now, including: activities, linked: matches.linked)
            let muscles = order.sorted(levels: levels, latest: latest)
            DuoSplitPane(spacing: 10, leadingFraction: 0.49) {
                PageHeader("Muscles") {
                    Button {
                        showMethod = true
                    } label: {
                        if type.isAccessibilitySize {
                            Label("How it works", systemImage: "info.circle")
                                .labelStyle(.iconOnly)
                                .font(.system(size: 28, weight: .medium))
                                .frame(width: 44, height: 44)
                        } else {
                            Label("How it works", systemImage: "info.circle")
                                .font(.footnote.weight(.medium)).frame(minHeight: 44)
                        }
                    }
                    .foregroundStyle(Brand.accent)
                }
            } leading: { wide in
                VStack(alignment: .leading, spacing: 10) {
                    RecoveryMap(levels: levels, select: { selected = $0 }, expand: { showMap = true })
                        .accessibilityHidden(showMap)
                    if imports > 0 {
                        Label(
                            "Includes \(imports) recent \(imports == 1 ? "workout" : "workouts") from Health",
                            systemImage: "heart.fill"
                        )
                        .font(.footnote.weight(.medium)).foregroundStyle(Brand.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityIdentifier("healthRecoveryNote")
                    }
                    if wide { strengthScores }
                }
            } trailing: { wide in
                VStack(alignment: .leading, spacing: 0) {
                    listHeader
                    ForEach(muscles) { muscle in
                        if order == .group && muscle == muscles.first(where: { $0.group == muscle.group }) {
                            HStack(spacing: 10) {
                                IndexLabel(muscle.group.rawValue, tint: Brand.color(for: muscle.group))
                                    .accessibilityAddTraits(.isHeader)
                                Rule()
                            }
                            .padding(.top, muscle == muscles.first ? 4 : 13)
                            .padding(.bottom, 3)
                        } else {
                            Rule()
                        }
                        RecoveryRow(
                            muscle: muscle, grouped: order == .group, level: levels[muscle],
                            last: latest[muscle].map { elapsed(since: $0, now: now) },
                            feeling: feelings[muscle],
                            isManual: store.log.activeRecoveryOverride(for: muscle, at: now) != nil
                        ) { selected = muscle }
                    }
                    if !wide { strengthScores.padding(.top, 16) }
                }
            }
        }
        .workoutStartPane()
        .blocksWorkoutStart(showMap || selected != nil || showMethod || showTrends)
        .sheet(isPresented: $showMap) { EnlargedRecoveryMap().presentationDetents([.large]) }
        .sheet(item: $selected) { muscle in
            MuscleHistory(muscle: muscle)
        }
        .sheet(isPresented: $showTrends) {
            StrengthTrendsSheet(scores: store.strengthScores, unit: store.log.gym?.unit ?? .lb)
        }
        .sheet(isPresented: $showMethod) {
            NavigationStack {
                List {
                    Section("Reading the map") {
                        Text("Tap a muscle on either figure or in the list to see its history and adjust its estimate.")
                        Text(
                            "Warmer colors show lower recovery. Blue shows higher recovery. Gray areas have no estimate."
                        )
                        Text(
                            "Tap the abs or obliques on the front view to see Core. The figure follows the Sex setting in your strength profile. Changing it keeps the same recovery estimates."
                        )
                        Text("This is a rough training estimate. It cannot measure readiness or diagnose an injury.")
                    }
                    Section("Work sets") {
                        Text(
                            "Each work set subtracts 10 points minus your reps in reserve from its primary muscle. We use 2 if you skip effort. The effect fades evenly over 48 hours. Warm-ups don’t count."
                        )
                        Text(
                            "Core exercises such as crunches, plank shoulder taps and leg raises count toward Core, whichever training day you do them on."
                        )
                    }
                    Section("Journal check-ins") {
                        Text(
                            "Your effort rating adjusts that workout’s effect. A 5 keeps the estimate unchanged. Each step above or below 5 changes its effect by 8%."
                        )
                        Text(
                            "Sore gives the muscle at least 40 points of fatigue from that workout. Fine removes just that workout’s effect. Both fade over 48 hours. The list shows your latest response."
                        )
                    }
                    if store.log.health?.importWorkouts == true {
                        Section("Apple Health") {
                            Text(
                                "Recent activity counts by duration and type. A one-hour run contributes 30 points to legs, a ride contributes 20 and a walk contributes 8. Each workout is capped at 40 points per affected muscle and fades over 48 hours."
                            )
                            Text(
                                "Core Training counts toward Core automatically. You can choose a different focus in Journal. Core Training and strength workouts with a focus start at 24 points per hour."
                            )
                            Text(
                                "For matching Fitness and Hearth Fit workouts, only your logged sets count. Turn off Use for recovery in Apple Health settings to keep imports in Journal only."
                            )
                        }
                    }
                    Section("Manual adjustments") {
                        Text(
                            "Your adjustment stays active for 48 hours or until you log a new work set for that muscle. Tap Reset to estimate to end it sooner."
                        )
                    }
                }
                .formSurface()
                .navigationTitle("Recovery estimates")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar { Button("Done") { showMethod = false } }
            }.presentationDetents([.medium, .large])
        }
    }

    private var strengthScores: some View {
        StrengthScoresCard(scores: store.strengthScores) { showTrends = true }
    }

    private var listHeader: some View {
        let layout =
            type > .xxLarge
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 0))
            : AnyLayout(HStackLayout(spacing: 8))
        return layout {
            SectionHeading("Muscle groups")
            if type <= .xxLarge { Spacer(minLength: 0) }
            Menu {
                Picker("Sort muscles", selection: $order) {
                    ForEach(RecoveryOrder.allCases, id: \.self) { order in
                        Text(order.rawValue).tag(order)
                    }
                }
            } label: {
                Label(order == .group ? "Sort" : order.rawValue, systemImage: "arrow.up.arrow.down")
                    .font(.footnote.weight(.medium))
                    .foregroundStyle(Brand.accent).frame(minHeight: 44).contentShape(Rectangle())
            }
            .accessibilityLabel("Sort muscles")
            .accessibilityValue(order.rawValue)
            .accessibilityIdentifier("sortMuscles")
        }
    }

    private func latestActivity(
        at date: Date, including activities: [HealthWorkout], linked: [UUID: HealthWorkout]
    ) -> [Muscle: Date] {
        var result: [Muscle: Date] = [:]
        for session in store.displayLog.history + [store.log.active].compactMap({ $0 }) {
            for set in session.workingSets where set.loggedAt <= date {
                let muscle = set.exercise.muscle
                result[muscle] = max(result[muscle] ?? .distantPast, set.loggedAt)
            }
        }
        for session in store.displayLog.history {
            guard let review = session.review ?? linked[session.id]?.review, let end = session.finishedAt,
                WorkoutReview.remaining(since: end, at: date) > 0
            else { continue }
            for muscle in review.feelings.keys { result[muscle] = max(result[muscle] ?? .distantPast, end) }
        }
        for workout in activities {
            for muscle in workout.muscles {
                result[muscle] = max(result[muscle] ?? .distantPast, workout.endedAt)
            }
        }
        return result
    }

    private func elapsed(since date: Date, now: Date) -> String {
        let minutes = Int(max(0, now.timeIntervalSince(date)) / 60)
        if minutes == 0 { return "Just now" }
        if minutes < 60 { return "\(minutes) min ago" }
        let hours = minutes / 60
        if hours < 24 { return "\(hours) hr ago" }
        return hours < 48 ? "1 day ago" : "\(hours / 24) days ago"
    }
}

private struct RecoveryRow: View {
    let muscle: Muscle
    let grouped: Bool
    let level: Int?
    let last: String?
    let feeling: WorkoutReview.Feeling?
    let isManual: Bool
    let showDetails: () -> Void
    @Environment(\.dynamicTypeSize) private var type

    private var activity: String? {
        last ?? (isManual ? nil : "No activity")
    }

    var body: some View {
        Button(action: showDetails) { content }
            .buttonStyle(.plain)
            .accessibilityIdentifier("muscle.\(muscle.rawValue)")
            .accessibilityLabel(muscle == .core ? "Core, abs and obliques" : muscle.rawValue)
            .accessibilityValue(
                [
                    level.map { "\($0)%" } ?? "No estimate", activity,
                    feeling?.rawValue, isManual ? "Manual" : nil
                ].compactMap { $0 }.joined(separator: ", "))
    }

    private var content: some View {
        let large = type > .xxLarge
        return HStack(spacing: 12) {
            if !large {
                MusclePortrait(muscle: muscle, level: level)
                    .frame(width: 45, height: 45)
            }
            VStack(alignment: .leading, spacing: 4) {
                Text(grouped && muscle == .core ? "Abs & obliques" : muscle.rawValue)
                    .font(.body.weight(.semibold))
                WrapLayout(spacing: 7, lineSpacing: 3) {
                    if let activity { Text(activity).foregroundStyle(Brand.secondary) }
                    if let feeling {
                        Text(feeling.rawValue)
                            .fontWeight(.semibold)
                            .foregroundStyle(feeling == .sore ? Brand.caution : Brand.success)
                    }
                    if isManual { Text("Manual").foregroundStyle(Brand.accent).fontWeight(.medium) }
                }.font(.footnote)
                if large { estimate }
            }
            .multilineTextAlignment(.leading)
            .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 0)
            if !large { estimate }
            Image(systemName: "chevron.right")
                .font(.caption.weight(.semibold)).foregroundStyle(Brand.secondary)
        }
        .padding(.vertical, 10)
        .contentShape(Rectangle())
    }

    private var estimate: some View {
        VStack(alignment: type > .xxLarge ? .leading : .trailing, spacing: 7) {
            if let level {
                Text("\(level)%").font(.headline.monospacedDigit())
                RecoveryMeter(level: level).frame(width: 68)
            } else {
                Text("—").font(.headline).foregroundStyle(Brand.secondary)
            }
        }
    }
}

extension Muscle: Identifiable {
    var id: String { rawValue }
}

struct MuscleHistory: View {
    @Environment(\.dynamicTypeSize) private var type
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dismiss) private var dismiss
    @State private var preview: MovementRoutine?
    @State private var adjustingRecovery = false
    @State private var sliderValue: Double = 50
    let muscle: Muscle

    var body: some View {
        TimelineView(.periodic(from: .now, by: 60)) { clock in
            history(at: max(clock.date, .now))
        }
        .presentationDetents([.large])
    }

    private func history(at now: Date) -> some View {
        let activeOverride = store.log.activeRecoveryOverride(for: muscle, at: now)
        let currentLevel = store.displayLog.recovery(at: now, including: store.recoveryActivities)[muscle]
        let sessions = ([store.log.active].compactMap { $0 } + store.displayLog.history).filter { session in
            session.workingSets.contains { $0.exercise.muscle == muscle }
        }
        return NavigationStack {
            List {
                Section {
                    HStack(spacing: 14) {
                        if !type.isAccessibilitySize {
                            MusclePortrait(muscle: muscle, level: currentLevel)
                                .frame(width: 82, height: 82)
                        }
                        VStack(alignment: .leading, spacing: 5) {
                            Text("Estimated recovery")
                                .font(.footnote.weight(.medium)).foregroundStyle(Brand.secondary)
                            Text(currentLevel.map { "\($0)%" } ?? "No estimate")
                                .font(currentLevel == nil ? .headline : .title.bold().monospacedDigit())
                            if let currentLevel {
                                RecoveryMeter(level: currentLevel).frame(maxWidth: 140)
                            }
                            if activeOverride != nil {
                                Text("Manual")
                                    .font(.footnote.weight(.semibold)).foregroundStyle(Brand.accent)
                                    .accessibilityIdentifier("manualRecoveryBadge")
                            }
                        }
                        .fixedSize(horizontal: false, vertical: true)
                    }
                    if let feeling = store.displayLog.recentFeelings(at: now, including: store.recoveryActivities)[muscle] {
                        LabeledContent("Latest Journal check-in", value: feeling.rawValue)
                            .accessibilityIdentifier("muscle.feeling")
                            .accessibilityValue(feeling.rawValue)
                    }
                    Button {
                        if !adjustingRecovery {
                            sliderValue = Double(activeOverride?.value ?? currentLevel ?? 50)
                        }
                        adjustingRecovery.toggle()
                    } label: {
                        Label(
                            adjustingRecovery ? "Cancel adjustment" : "Adjust recovery",
                            systemImage: adjustingRecovery ? "xmark.circle" : "slider.horizontal.3"
                        )
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Brand.accent)
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                    }
                    .accessibilityIdentifier("manualRecoveryToggle")
                    if adjustingRecovery {
                        VStack(alignment: .leading, spacing: 10) {
                            HStack {
                                Text("Set recovery")
                                    .font(.footnote)
                                    .foregroundStyle(Brand.secondary)
                                Spacer()
                                Text("\(Int(sliderValue))%")
                                    .font(.headline.monospacedDigit())
                                    .foregroundStyle(Brand.accent)
                            }
                            Slider(value: $sliderValue, in: 0...100, step: 5)
                                .tint(Brand.accent)
                                .accessibilityLabel("Manual recovery")
                                .accessibilityValue("\(Int(sliderValue))%")
                                .accessibilityIdentifier("manualRecoverySlider")
                            Button {
                                if store.setRecoveryOverride(Int(sliderValue), for: muscle) {
                                    adjustingRecovery = false
                                }
                            } label: {
                                Text("Apply")
                                    .font(.subheadline.weight(.semibold))
                                    .frame(maxWidth: .infinity, minHeight: 44)
                                    .foregroundStyle(Brand.onAccent)
                                    .background(Brand.accent, in: Plate(cut: 7))
                                    .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("applyManualRecovery")
                        }
                        .padding(.vertical, 4)
                    }
                    if activeOverride != nil {
                        Button {
                            store.setRecoveryOverride(nil, for: muscle)
                            adjustingRecovery = false
                        } label: {
                            Text("Reset to estimate")
                                .font(.subheadline.weight(.medium))
                                .foregroundStyle(Brand.danger)
                                .frame(minHeight: 44)
                                .contentShape(Rectangle())
                        }
                        .accessibilityIdentifier("resetManualRecovery")
                    }
                } footer: {
                    Text(
                        "Your adjustment lasts for 48 hours or until you log a new work set for \(muscle.rawValue.lowercased())."
                    )
                    .foregroundStyle(Brand.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                }
                let recent = HealthMatches(sessions: store.displayLog.history, imports: store.recoveryActivities)
                    .standalone.filter { $0.recoveryPoints(at: now)[muscle] != nil }
                if !recent.isEmpty {
                    Section {
                        ForEach(recent) { workout in
                            VStack(alignment: .leading, spacing: 4) {
                                Label(workout.review?.focusTitle ?? workout.title, systemImage: workout.activity.symbol)
                                Text(
                                    "\(workout.endedAt.formatted(date: .abbreviated, time: .shortened)) · \(duration(workout.duration))"
                                )
                                .font(.footnote).foregroundStyle(Brand.secondary)
                            }
                        }
                    } header: {
                        Text("Recent activity from Apple Health").foregroundStyle(Brand.secondary)
                    }
                }
                if sessions.isEmpty {
                    Section {
                        if let gym = store.log.gym {
                            let options = Exercise.allCases.filter {
                                $0.muscle == muscle && gym.supports($0) && store.log.preferences[$0] != .excluded
                            }
                            if options.isEmpty {
                                Text("No matching lifts for this gym and your preferences.")
                            }
                            ForEach(options) { exercise in
                                HStack(spacing: 12) {
                                    WatchExerciseButton(exercise: exercise) {
                                        preview = MovementRoutine(exercise: exercise)
                                    }
                                    Text(exercise.title)
                                }
                            }
                        }
                    } header: {
                        Text("Available here").foregroundStyle(Brand.secondary)
                    } footer: {
                        Text("No work sets logged yet.").foregroundStyle(Brand.secondary)
                    }
                }
                ForEach(sessions) { session in
                    Section {
                        ForEach(session.plan.lifts.filter { $0.exercise.muscle == muscle }) { lift in
                            let sets = session.workingSets.filter { $0.exercise == lift.exercise }
                            if !sets.isEmpty {
                                HStack(spacing: 12) {
                                    WatchExerciseButton(exercise: lift.exercise) {
                                        preview = MovementRoutine(exercise: lift.exercise)
                                    }
                                    VStack(alignment: .leading, spacing: 6) {
                                        Text(lift.exercise.title).font(.headline)
                                        Text(
                                            sets.map { set in
                                                (lift.exercise.offersAddedWeight
                                                    || (lift.exercise.allowsAddedWeight && set.actual.load > 1e-7))
                                                    ? "\(lift.exercise.loadDisplay(set.actual.load, unit: session.plan.gym.unit)) × \(set.actual.reps)"
                                                    : set.actual.description(unit: session.plan.gym.unit)
                                            }.joined(separator: "  ·  ")
                                        )
                                        .font(.footnote.monospacedDigit()).foregroundStyle(Brand.secondary)
                                    }
                                }
                            }
                        }
                    } header: {
                        Text(session.startedAt.formatted(date: .abbreviated, time: .shortened))
                            .foregroundStyle(Brand.secondary)
                    }
                }
            }
            .formSurface()
            .navigationTitle(muscle.rawValue)
            .fullScreenCover(item: $preview) { RoutinePreview(routine: $0) }
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("Done") { dismiss() } }
        }
    }
}

private struct StrengthScoresCard: View {
    let scores: StrengthScores
    let showTrends: () -> Void
    @Environment(\.dynamicTypeSize) private var type

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            let titleLayout =
                type > .xxLarge
                ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4))
                : AnyLayout(HStackLayout(alignment: .firstTextBaseline))
            titleLayout {
                SectionHeading("Strength scores")
                if type <= .xxLarge { Spacer(minLength: 6) }
                if scores.hasData {
                    Text("\(scores.overall)/100")
                        .font(.headline.monospacedDigit()).foregroundStyle(Brand.accent)
                        .accessibilityLabel("Overall \(scores.overall) out of 100")
                }
            }
            if scores.hasData {
                Text("Based on your estimated one-rep max, training history and recent progress.")
                    .font(.footnote).foregroundStyle(Brand.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                let layout =
                    type.isAccessibilitySize
                    ? AnyLayout(VStackLayout(spacing: 8))
                    : AnyLayout(HStackLayout(spacing: 10))
                // Older logs can contain weighted Core lifts. Include their
                // score whenever it contributes to the overall average.
                let groups =
                    scores.lifts.contains { $0.exercise.isCore } ? TrainingGroup.allCases : TrainingGroup.splitGroups
                layout {
                    ForEach(groups, id: \.self) { group in
                        let trained = scores.lifts.contains { $0.exercise.muscle.group == group }
                        VStack(alignment: .leading, spacing: 5) {
                            Capsule().fill(trained ? Brand.color(for: group) : Brand.separator).frame(height: 3)
                            Text(group.rawValue).foregroundStyle(Brand.secondary).font(.footnote)
                            Text(trained ? "\(scores.byGroup[group] ?? 0)" : "—")
                                .font(.headline.monospacedDigit())
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .accessibilityElement(children: .combine)
                    }
                }
                ForEach(scores.lifts.prefix(3)) { lift in
                    Rule()
                    VStack(alignment: .leading, spacing: 4) {
                        Text(lift.exercise.title)
                            .font(.subheadline.weight(.semibold))
                            .fixedSize(horizontal: false, vertical: true)
                        WrapLayout(spacing: 12, lineSpacing: 3) {
                            Text("Latest \(lift.latestOneRM.loadLabel) \(lift.unit.rawValue)")
                            if abs(lift.trendDelta) >= 0.05 {
                                Text(String(format: "%+.1f %@", lift.trendDelta, lift.unit.rawValue))
                                    .foregroundStyle(lift.trendDelta > 0 ? Brand.success : Brand.caution)
                            }
                            Text("PR \(lift.bestOneRM.loadLabel) \(lift.unit.rawValue)")
                        }
                        .font(.footnote.monospacedDigit())
                        .foregroundStyle(Brand.secondary)
                    }
                    .accessibilityElement(children: .combine)
                }
                Button(action: showTrends) {
                    Label("View all lifts", systemImage: "chart.line.uptrend.xyaxis")
                        .font(.subheadline.weight(.semibold)).foregroundStyle(Brand.accent)
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .background(Brand.raised, in: RoundedRectangle(cornerRadius: 11, style: .continuous))
                        .contentShape(Rectangle())
                }
                .accessibilityIdentifier("openStrengthTrends")
            } else {
                Text("Log a weighted work set to see your personal scores and best lifts.")
                    .font(.footnote).foregroundStyle(Brand.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Brand.surface, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("strengthScoresCard")
    }
}

private struct StrengthTrendsSheet: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var type
    let scores: StrengthScores
    let unit: WeightUnit

    var body: some View {
        NavigationStack {
            List {
                Section {
                    ForEach(scores.lifts) { lift in
                        VStack(alignment: .leading, spacing: 8) {
                            let titleLayout =
                                type > .xxLarge
                                ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4))
                                : AnyLayout(HStackLayout(alignment: .firstTextBaseline))
                            titleLayout {
                                Text(lift.exercise.title)
                                    .font(.headline)
                                    .foregroundStyle(Brand.text)
                                    .fixedSize(horizontal: false, vertical: true)
                                if type <= .xxLarge { Spacer(minLength: 4) }
                                Text("PR \(lift.bestOneRM.loadLabel) \(unit.rawValue)")
                                    .font(.subheadline.weight(.semibold).monospacedDigit())
                                    .foregroundStyle(Brand.accent)
                            }
                            WrapLayout(spacing: 10, lineSpacing: 4) {
                                Text("Latest \(lift.latestOneRM.loadLabel) \(unit.rawValue)")
                                    .font(.footnote.monospacedDigit())
                                    .foregroundStyle(Brand.text)
                                if abs(lift.trendDelta) >= 0.05 {
                                    Text(String(format: "(%+.1f %@)", lift.trendDelta, unit.rawValue))
                                        .font(.caption.weight(.semibold).monospacedDigit())
                                        .foregroundStyle(lift.trendDelta > 0 ? Brand.success : Brand.caution)
                                }
                                Text("Best set \(lift.bestSetLoad.loadLabel) \(unit.rawValue) × \(lift.bestSetReps)")
                                    .font(.caption.monospacedDigit())
                                    .foregroundStyle(Brand.secondary)
                            }
                            if lift.points.count >= 2 {
                                let maxRM = max(lift.points.map(\.oneRM).max() ?? 1, 1)
                                HStack(alignment: .bottom, spacing: 4) {
                                    ForEach(lift.points.suffix(12)) { point in
                                        Plate(cut: 2)
                                            .fill(Brand.color(for: lift.exercise.muscle.group))
                                            .frame(maxWidth: 16)
                                            .frame(height: max(6, CGFloat(point.oneRM / maxRM) * 28))
                                    }
                                    Spacer(minLength: 0)
                                    Text("\(lift.sessionCount) sessions")
                                        .font(.caption2)
                                        .foregroundStyle(Brand.secondary)
                                }
                                .accessibilityHidden(true)
                            } else {
                                Text("1 session · \(lift.bestSetDate.formatted(date: .abbreviated, time: .omitted))")
                                    .font(.caption2)
                                    .foregroundStyle(Brand.secondary)
                            }
                        }
                        .padding(.vertical, 4)
                        .listRowBackground(Brand.surface)
                    }
                } header: {
                    Text("Personal lift PRs & estimated 1RM").foregroundStyle(Brand.secondary)
                } footer: {
                    Text(
                        "Estimated 1RM uses your completed local working sets only. No imported Health workouts or population comparisons are included."
                    )
                    .foregroundStyle(Brand.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                }
            }
            .formSurface()
            .navigationTitle("Strength trends")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("Done") { dismiss() } }
        }
    }
}
