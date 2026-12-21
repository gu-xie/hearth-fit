import SwiftUI

struct MusclesView: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dynamicTypeSize) private var type
    @State private var showMethod = false
    @State private var showTrends = false
    @State private var selected: Muscle?

    var body: some View {
        TimelineView(.periodic(from: .now, by: 60)) { clock in
            let now = max(clock.date, .now)
            let levels = store.log.recovery(at: now, including: store.recoveryActivities)
            let activities = HealthMatches(sessions: store.log.history, imports: store.recoveryActivities).standalone
                .filter { !$0.recoveryPoints(at: now).isEmpty }
            let imports = activities.count
            let feelings = store.log.recentFeelings(at: now, including: store.recoveryActivities)
            let latest = latestSets(at: now, including: activities)
            TrainingPage(spacing: 9) { columns in
                PageHeader("Muscles") {
                    Button { showMethod = true } label: {
                        Label("How it works", systemImage: "info.circle")
                            .font(.footnote.weight(.medium)).frame(minHeight: 44)
                    }
                    .foregroundStyle(Brand.accent)
                }
                columns {
                    VStack(alignment: .leading, spacing: 7) {
                        SectionHeading("Estimated recovery")
                        HStack(spacing: 0) {
                            ForEach([false, true], id: \.self) { back in
                                VStack(spacing: 5) {
                                    RecoveryDiagram(back: back, levels: levels)
                                        .frame(height: 134)
                                        .accessibilityHidden(true)
                                    IndexLabel(back ? "Back" : "Front")
                                }
                                if !back { Rectangle().fill(Brand.separator).frame(width: 0.7, height: 122) }
                            }
                        }
                        .padding(.vertical, 6)
                        .background(Brand.surface, in: Plate(cut: 12))
                        if imports > 0 {
                            Label("Includes \(imports) recent \(imports == 1 ? "workout" : "workouts") from Health", systemImage: "heart.fill")
                                .font(.footnote.weight(.medium)).foregroundStyle(Brand.accent)
                                .accessibilityIdentifier("healthRecoveryNote")
                        }
                        if levels.isEmpty {
                            Text("Log a work set to start a muscle’s estimate.")
                                .font(.footnote).foregroundStyle(Brand.secondary)
                        } else {
                            HStack {
                                Text(type.isAccessibilitySize ? "Low" : "Less recovered")
                                LinearGradient(colors: [Brand.accent.opacity(0.2), Brand.accent], startPoint: .leading, endPoint: .trailing)
                                    .frame(height: 4)
                                Text(type.isAccessibilitySize ? "High" : "More recovered")
                            }.font(.caption).foregroundStyle(Brand.secondary)
                        }
                    }.frame(maxWidth: .infinity, alignment: .leading)
                    VStack(spacing: 0) {
                        if type <= .xxLarge {
                            HStack {
                                IndexLabel("Muscle")
                                Spacer()
                                IndexLabel(imports == 0 ? "Last set" : "Last activity")
                                IndexLabel("Est.").frame(width: 61, alignment: .trailing)
                                Color.clear.frame(width: 10)
                            }.padding(.vertical, 8)
                        }
                        Rule()
                        ForEach(Muscle.allCases) { muscle in
                            let isManual = store.log.activeRecoveryOverride(for: muscle, at: now) != nil
                            let last = latest[muscle].map { elapsed(since: $0, now: now) }
                            let feeling = feelings[muscle]
                            let percentage = levels[muscle].map { "\($0)%" } ?? "–"
                            Button { selected = muscle } label: {
                                HStack {
                                    Plate(cut: 2).fill(Brand.color(for: muscle.group)).frame(width: 6, height: 12)
                                    if type > .xxLarge {
                                        VStack(alignment: .leading, spacing: 4) {
                                            muscleTitle(muscle, feeling: feeling)
                                            let detail: String = {
                                                if let last {
                                                    return isManual ? "\(last) ago · Manual · \(percentage)" : "\(last) ago · \(percentage)"
                                                }
                                                return isManual ? "Manual · \(percentage)" : "No sets"
                                            }()
                                            Text(detail)
                                                .font(.footnote.monospacedDigit()).foregroundStyle(isManual ? Brand.accent : Brand.secondary)
                                        }
                                        .multilineTextAlignment(.leading).padding(.vertical, 8)
                                        Spacer(minLength: 4)
                                    } else {
                                        muscleTitle(muscle, feeling: feeling)
                                        if isManual {
                                            Text("Manual")
                                                .font(.caption2.weight(.semibold))
                                                .foregroundStyle(Brand.onAccent)
                                                .padding(.horizontal, 6)
                                                .padding(.vertical, 2)
                                                .background(Brand.accent, in: Plate(cut: 3))
                                        }
                                        Spacer(minLength: 4)
                                        if let last {
                                            Text(last).font(.footnote).foregroundStyle(Brand.secondary)
                                        } else if !isManual {
                                            Text("No sets").font(.footnote).foregroundStyle(Brand.secondary)
                                        }
                                        Text(percentage)
                                            .font(.subheadline.weight(.medium).monospacedDigit())
                                            .frame(minWidth: 61, alignment: .trailing)
                                    }
                                    Image(systemName: "chevron.right").font(.caption2).foregroundStyle(Brand.secondary)
                                }.frame(minHeight: 44).contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel(muscle.rawValue)
                            .accessibilityValue([percentage, feeling?.rawValue, isManual ? "Manual" : nil]
                                .compactMap { $0 }.joined(separator: " · "))
                            .accessibilityIdentifier("muscle.\(muscle.rawValue)")
                            Rule()
                        }
                    }.frame(maxWidth: .infinity)
                }
                strengthScoresCard
            }
        }
        .sheet(item: $selected) { muscle in
            MuscleHistory(muscle: muscle)
        }
        .sheet(isPresented: $showTrends) {
            StrengthTrendsSheet(scores: store.strengthScores, unit: store.log.gym?.unit ?? .lb)
        }
        .sheet(isPresented: $showMethod) {
            NavigationStack {
                List {
                    Text("The diagrams show the front and back together. Brighter blue means a higher estimate. Gray areas have no estimate.")
                    Text("Each work set subtracts 10 points minus your reps in reserve from its primary muscle. We use 2 if you skip effort. The effect fades evenly over 48 hours.")
                    Text("Your Journal effort rating adjusts that workout’s effect. A 5 keeps the estimate unchanged. Each step above or below 5 changes its effect by 8%.")
                    Text("Sore gives the muscle at least 40 points of fatigue from that workout. Fine removes just that workout’s effect on that muscle. Both fade over 48 hours. The most recent response is shown beside each muscle.")
                    if store.log.health?.importWorkouts == true {
                        Text("If you include Apple Health, recent activity also counts. The estimate uses duration and activity type. A one-hour run contributes 30 points to legs, a ride contributes 20 and a walk contributes 8. Each workout is capped at 40 points per affected muscle and fades over 48 hours.")
                        Text("Choose a strength day or specific muscles in Journal. A classified hour starts at 24 points. For matching Fitness and Hearth Fit workouts, only your logged sets count. Turn off Use for recovery in Apple Health settings to keep imports in Journal only.")
                    }
                    Text("Manual overrides stay active for 48 hours or until you log a new work set for that muscle.")
                    Text("Warm-ups don’t count. This is a rough training estimate. It cannot measure readiness or diagnose an injury.")
                }
                .navigationTitle("Recovery estimates")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar { Button("Done") { showMethod = false } }
            }.presentationDetents([.medium, .large])
        }
    }

    private var strengthScoresCard: some View {
        let scores = store.strengthScores
        let unit = store.log.gym?.unit ?? .lb
        return VStack(alignment: .leading, spacing: 10) {
            HStack(alignment: .firstTextBaseline) {
                SectionHeading("Strength scores")
                Spacer(minLength: 8)
                if scores.hasData {
                    Text("\(scores.overall)")
                        .font(.title2.bold().monospacedDigit())
                        .foregroundStyle(Brand.accent)
                } else {
                    Text("–")
                        .font(.title2.bold().monospacedDigit())
                        .foregroundStyle(Brand.secondary)
                }
            }
            Text("Personal estimated 1RM scores (0–100) from your completed sets only. No population comparison.")
                .font(.caption)
                .foregroundStyle(Brand.secondary)
                .fixedSize(horizontal: false, vertical: true)
            HStack(spacing: 8) {
                ForEach(TrainingGroup.allCases, id: \.self) { group in
                    let score = scores.byGroup[group] ?? 0
                    let trained = scores.lifts.contains { $0.exercise.muscle.group == group }
                    VStack(alignment: .leading, spacing: 3) {
                        IndexLabel(group.rawValue, tint: Brand.color(for: group))
                        Text(trained ? "\(score)" : "–")
                            .font(.headline.monospacedDigit())
                            .foregroundStyle(trained ? Brand.text : Brand.secondary)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.vertical, 8)
                    .padding(.horizontal, 10)
                    .background(Brand.raised, in: Plate(cut: 6))
                }
            }
            if scores.hasData {
                Rule()
                ForEach(scores.lifts.prefix(3)) { lift in
                    HStack(spacing: 6) {
                        Plate(cut: 2).fill(Brand.color(for: lift.exercise.muscle.group)).frame(width: 4, height: 14)
                        Text(lift.exercise.title)
                            .font(.subheadline.weight(.medium))
                            .foregroundStyle(Brand.text)
                            .lineLimit(1)
                        Spacer(minLength: 4)
                        VStack(alignment: .trailing, spacing: 1) {
                            HStack(spacing: 4) {
                                Text("Latest \(lift.latestOneRM.loadLabel) \(unit.rawValue)")
                                    .font(.footnote.monospacedDigit())
                                    .foregroundStyle(Brand.text)
                                if abs(lift.trendDelta) >= 0.05 {
                                    Text(String(format: "(%+.1f)", lift.trendDelta))
                                        .font(.caption2.weight(.semibold).monospacedDigit())
                                        .foregroundStyle(lift.trendDelta > 0 ? Brand.success : Brand.caution)
                                }
                            }
                            Text("PR \(lift.bestOneRM.loadLabel) \(unit.rawValue)")
                                .font(.caption2.monospacedDigit())
                                .foregroundStyle(Brand.secondary)
                        }
                    }
                }
                Button {
                    showTrends = true
                } label: {
                    Label("View all lifts", systemImage: "chart.line.uptrend.xyaxis")
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(Brand.accent)
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                }
                .accessibilityIdentifier("openStrengthTrends")
            } else {
                Text("Log a weighted work set to unlock your personal strength scores and PR trends.")
                    .font(.footnote)
                    .foregroundStyle(Brand.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .panel(padding: 14)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("strengthScoresCard")
    }

    private func muscleTitle(_ muscle: Muscle, feeling: WorkoutReview.Feeling?) -> some View {
        VStack(alignment: .leading, spacing: 1) {
            Text(muscle.rawValue).font(.subheadline.weight(.medium))
            if let feeling {
                Text(feeling.rawValue)
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(feeling == .sore ? Brand.caution : Brand.success)
            }
        }.multilineTextAlignment(.leading)
    }

    private func latestSets(at date: Date, including activities: [HealthWorkout]) -> [Muscle: Date] {
        var result: [Muscle: Date] = [:]
        for session in store.log.history + [store.log.active].compactMap({ $0 }) {
            for set in session.workingSets {
                let muscle = set.exercise.muscle
                result[muscle] = max(result[muscle] ?? .distantPast, set.loggedAt)
            }
        }
        for session in store.log.history {
            guard let review = session.review, let end = session.finishedAt,
                  WorkoutReview.remaining(since: end, at: date) > 0 else { continue }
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
        let hours = Int(max(0, now.timeIntervalSince(date)) / 3600)
        if hours < 1 { return "<1 hr" }
        if hours < 24 { return "\(hours) hr" }
        return hours < 48 ? "1 day" : "\(hours / 24) days"
    }
}

extension Muscle: Identifiable {
    var id: String { rawValue }
}

private struct MuscleHistory: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dismiss) private var dismiss
    @State private var preview: MovementRoutine?
    @State private var adjustingRecovery = false
    @State private var sliderValue: Double = 50
    let muscle: Muscle

    var body: some View {
        let now = Date.now
        let activeOverride = store.log.activeRecoveryOverride(for: muscle, at: now)
        let currentLevel = store.log.recovery(at: now, including: store.recoveryActivities)[muscle]
        let sessions = ([store.log.active].compactMap { $0 } + store.log.history).filter { session in
            session.workingSets.contains { $0.exercise.muscle == muscle }
        }
        NavigationStack {
            List {
                Section {
                    HStack(spacing: 8) {
                        Text("Estimated recovery")
                            .font(.subheadline.weight(.medium))
                            .foregroundStyle(Brand.text)
                        if activeOverride != nil {
                            Text("Manual")
                                .font(.caption2.weight(.semibold))
                                .foregroundStyle(Brand.onAccent)
                                .padding(.horizontal, 7)
                                .padding(.vertical, 3)
                                .background(Brand.accent, in: Plate(cut: 3))
                                .accessibilityIdentifier("manualRecoveryBadge")
                        }
                        Spacer(minLength: 4)
                        Text(currentLevel.map { "\($0)%" } ?? "–")
                            .font(.headline.monospacedDigit())
                            .foregroundStyle(currentLevel == nil ? Brand.secondary : Brand.accent)
                    }
                    if let feeling = store.log.recentFeelings(at: now, including: store.recoveryActivities)[muscle] {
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
                        Label("Adjust recovery", systemImage: "slider.horizontal.3")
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
                                .accessibilityLabel("Manual recovery percentage")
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
                } header: {
                    Text("Recovery").foregroundStyle(Brand.secondary)
                } footer: {
                    Text("Manual overrides guide workout planning for 48 hours or until you log a new work set for \(muscle.rawValue.lowercased()).")
                        .foregroundStyle(Brand.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                let recent = HealthMatches(sessions: store.log.history, imports: store.recoveryActivities)
                    .standalone.filter { $0.recoveryPoints(at: now)[muscle] != nil }
                if !recent.isEmpty {
                    Section {
                        ForEach(recent) { workout in
                            VStack(alignment: .leading, spacing: 4) {
                                Label(workout.review?.focusTitle ?? workout.title, systemImage: workout.activity.symbol)
                                Text("\(workout.endedAt.formatted(date: .abbreviated, time: .shortened)) · \(duration(workout.duration))")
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
                                        Text(sets.map { set in
                                            (lift.exercise.offersAddedWeight
                                                || (lift.exercise.allowsAddedWeight && set.actual.load > 1e-7))
                                                ? "\(lift.exercise.loadDisplay(set.actual.load, unit: session.plan.gym.unit)) × \(set.actual.reps)"
                                                : set.actual.description(unit: session.plan.gym.unit)
                                        }.joined(separator: "  ·  "))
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
        }.presentationDetents([.medium, .large])
    }
}

private struct StrengthTrendsSheet: View {
    @Environment(\.dismiss) private var dismiss
    let scores: StrengthScores
    let unit: WeightUnit

    var body: some View {
        NavigationStack {
            List {
                Section {
                    ForEach(scores.lifts) { lift in
                        VStack(alignment: .leading, spacing: 8) {
                            HStack(alignment: .firstTextBaseline) {
                                Text(lift.exercise.title)
                                    .font(.headline)
                                    .foregroundStyle(Brand.text)
                                Spacer(minLength: 4)
                                Text("PR \(lift.bestOneRM.loadLabel) \(unit.rawValue)")
                                    .font(.subheadline.weight(.semibold).monospacedDigit())
                                    .foregroundStyle(Brand.accent)
                            }
                            HStack(spacing: 6) {
                                Text("Latest \(lift.latestOneRM.loadLabel) \(unit.rawValue)")
                                    .font(.footnote.monospacedDigit())
                                    .foregroundStyle(Brand.text)
                                if abs(lift.trendDelta) >= 0.05 {
                                    Text(String(format: "(%+.1f %@)", lift.trendDelta, unit.rawValue))
                                        .font(.caption.weight(.semibold).monospacedDigit())
                                        .foregroundStyle(lift.trendDelta > 0 ? Brand.success : Brand.caution)
                                }
                                Spacer(minLength: 4)
                                Text("Best: \(lift.bestSetLoad.loadLabel)×\(lift.bestSetReps)")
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
                    Text("Estimated 1RM uses your completed local working sets only. No imported Health workouts or population comparisons are included.")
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

/// Original faceted illustration. Coordinates describe one half of a 300-unit
/// figure. Mirroring each region keeps both sides aligned at any Dynamic Type size.
struct RecoveryDiagram: View {
    let back: Bool
    let levels: [Muscle: Int]

    var body: some View {
        Canvas { context, size in
            let scale = min(size.height / 300, size.width / 160)
            context.translateBy(x: size.width / 2, y: 0)
            context.scaleBy(x: scale, y: scale)
            for direction: CGFloat in [-1, 1] {
                var side = context
                side.scaleBy(x: direction, y: 1)
                func region(_ muscle: Muscle?, _ points: [(Int, Int)]) {
                    let path = Path { path in
                        path.addLines(points.map { CGPoint(x: $0.0, y: $0.1) })
                        path.closeSubpath()
                    }
                    let value = muscle.flatMap { levels[$0] }
                    let color = value.map { Brand.accent.opacity(0.24 + 0.0076 * Double($0)) }
                    side.fill(path, with: .color(Brand.separator))
                    if let color { side.fill(path, with: .color(color)) }
                    side.stroke(path, with: .color(Brand.surface), style: StrokeStyle(lineWidth: 1.5, lineJoin: .round))
                }

                region(nil, [(0,29),(9,25),(10,36),(31,44),(29,65),(0,65)])
                region(.shoulders, [(29,43),(42,45),(49,53),(53,69),(39,75),(34,60),(24,51)])
                region(back ? .triceps : .biceps, [(40,74),(53,68),(57,83),(57,96),(48,104),(41,91)])
                region(nil, [(48,103),(58,94),(63,105),(69,132),(63,135),(52,119)])
                region(nil, [(63,134),(69,131),(76,141),(77,148),(74,146),(73,155),(69,156),(64,147)])
                region(nil, [(1,73),(31,71),(26,103),(29,122),(0,151)])
                if back {
                    region(.back, [(1,43),(12,38),(31,47),(37,68),(32,86),(23,99),(17,115),(1,102)])
                    region(.glutes, [(1,112),(24,107),(32,125),(34,143),(16,152),(1,146)])
                } else {
                    region(.chest, [(1,48),(19,45),(32,53),(36,68),(26,79),(11,78),(1,73)])
                    region(nil, [(2,79),(15,82),(24,96),(22,114),(2,132)])
                }
                region(back ? .hamstrings : .quads, [(10,back ? 151 : 132),(30,back ? 146 : 119),(36,153),(32,187),(26,204),(14,200),(8,176)])
                region(back ? .hamstrings : .quads, [(4,147),(10,132),(17,161),(14,194),(8,180)])
                region(nil, [(13,197),(28,201),(28,214),(14,219),(11,208)])
                region(back ? .calves : nil, [(14,214),(29,211),(33,231),(28,248),(23,276),(15,276),(11,245)])
                region(.calves, [(11,224),(16,213),(20,234),(16,252),(11,240)])
                region(nil, [(15,275),(23,274),(26,282),(37,293),(35,297),(13,296),(12,286)])
            }
            let head = Path(roundedRect: CGRect(x: -13, y: 1, width: 26, height: 34), cornerRadius: 12)
            context.fill(head, with: .color(Brand.separator))
            context.stroke(head, with: .color(Brand.surface), lineWidth: 1.5)
        }
    }
}
