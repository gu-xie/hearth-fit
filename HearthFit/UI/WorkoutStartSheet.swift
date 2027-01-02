import SwiftUI

struct WorkoutStartSheet: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(HealthV5Store.self) private var health
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let gym: Gym
    let close: () -> Void
    let startEmpty: () -> Void

    private enum Page { case initial, quick, weights }
    @State private var page: Page = .initial
    @State private var weights: [Exercise: String] = [:]
    @State private var atTop = true
    @State private var bodyHeight: CGFloat = .infinity
    @GestureState private var drag: CGFloat = 0

    private var plannedTitle: String? { store.plannedWorkoutTitle(for: health) }
    private var quick: Bool { page == .quick || (page == .initial && plannedTitle == nil) }

    private var title: String {
        switch page {
        case .weights: "Review weights"
        default: quick ? "Quick start" : "Start workout"
        }
    }

    var body: some View {
        VStack(spacing: 0) {
            header
            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    if quick {
                        quickStart
                    } else if page == .weights {
                        weightReview
                    } else {
                        planned
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .onGeometryChange(for: Bool.self) { $0.frame(in: .scrollView).minY >= -1 } action: { atTop = $0 }
                .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { bodyHeight = $0 }
            }
            .frame(maxHeight: bodyHeight)
            .scrollDismissesKeyboard(.interactively)
            .simultaneousGesture(DragGesture(minimumDistance: 12).onEnded { value in
                if atTop && value.translation.height > 60 { close() }
            })
            if !quick { footer }
        }
        .padding(.horizontal, 20)
        .padding(.bottom, 16)
        .foregroundStyle(Brand.text)
        .background {
            UnevenRoundedRectangle(topLeadingRadius: 24, topTrailingRadius: 24)
                .fill(Brand.surface).ignoresSafeArea(edges: .bottom)
        }
        .offset(y: reduceMotion ? 0 : drag)
        .accessibilityElement(children: .contain)
        .accessibilityAddTraits(.isModal)
        .accessibilityAction(.escape, close)
        .accessibilityIdentifier("workoutStart.sheet")
    }

    private var header: some View {
        VStack(spacing: 4) {
            Capsule().fill(Brand.secondary.opacity(0.5)).frame(width: 40, height: 4)
                .padding(.top, 10)
            HStack {
                Text(title).font(.headline.bold()).accessibilityAddTraits(.isHeader)
                Spacer(minLength: 4)
                Button(action: close) {
                    Image(systemName: "xmark")
                        .font(.system(size: 18, weight: .medium))
                        .foregroundStyle(Brand.secondary)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .accessibilityLabel("Close")
                .accessibilityIdentifier("workoutStart.close")
            }
        }
        .padding(.bottom, 8)
        .contentShape(Rectangle())
        .simultaneousGesture(DragGesture(minimumDistance: 8)
            .updating($drag) { value, offset, _ in offset = max(0, value.translation.height) }
            .onEnded { value in
                if value.translation.height > 36 || value.predictedEndTranslation.height > 120 { close() }
            })
    }

    private var planned: some View {
        let activity = WeekActivity(split: store.split)
        return VStack(alignment: .leading, spacing: 0) {
            Text(activity.glyph + " " + (plannedTitle ?? store.split.rawValue))
                .font(.headline).foregroundStyle(activity.tint)
                .padding(.horizontal, 12).padding(.vertical, 6)
                .background(activity.tint.opacity(0.13), in: Capsule())
            Text("\(store.exercises.count) exercises · \(store.minutes) min · \(gym.name)")
                .font(.subheadline).foregroundStyle(Brand.secondary)
                .padding(.vertical, 12)
            ForEach(store.exercises) { lift in
                Rule()
                HealthV5AdaptiveRow(spacing: 8) {
                    Text(lift.title).font(.body.weight(.medium))
                } trailing: {
                    Text(prescription(lift))
                        .font(.subheadline.monospacedDigit()).foregroundStyle(Brand.secondary)
                }
                .frame(minHeight: 56)
            }
        }
    }

    private func prescription(_ lift: Exercise) -> String {
        let preview = store.preview(lift) ?? gym.range(for: lift).flatMap {
            store.preview(lift, topLoad: store.suggestions[lift]?.load ?? $0.minimum)
        }
        let reps = preview?.sets.filter { !$0.isWarmup }.map(\.reps) ?? []
        guard let low = reps.min(), let high = reps.max() else { return "Review weights" }
        let target = low == high ? String(low) : "\(low)–\(high)"
        return "\(reps.count) × \(target)"
    }

    private var quickStart: some View {
        let next = store.nextDay
        let recent = store.log.history.prefix(3)
        return VStack(alignment: .leading, spacing: 0) {
            workoutRow(split: next, title: next.rawValue, recommended: true) {
                guard canStartStrength() else { return }
                if store.split != next || store.isReplay { store.resumeRotation() }
                if store.exercises.isEmpty { startEmpty() } else { startOrReview() }
            }
            .accessibilityIdentifier("workoutStart.recommended")
            if !recent.isEmpty {
                sectionLabel("Repeat")
                ForEach(recent) { session in
                    let replay = SessionReplay(session: session, gym: gym, preferences: store.log.preferences)
                    workoutRow(split: session.plan.split, title: session.plan.split.rawValue,
                               detail: relativeDay(session.startedAt)) {
                        guard canStartStrength(), store.replay(session) else { return }
                        startOrReview()
                    }
                    .disabled(replay.exercises.isEmpty)
                    .accessibilityIdentifier("workoutStart.recent.\(session.id)")
                }
            }
            workoutRow(split: nil, title: "Empty workout", action: startEmpty)
                .accessibilityIdentifier("workoutStart.empty")
            Text(HealthV5Copy.cardioRecordNotice)
                .font(.footnote).foregroundStyle(Brand.secondary)
                .padding(.vertical, 14)
        }
    }

    private func sectionLabel(_ title: String) -> some View {
        Text(title).font(.subheadline.weight(.semibold)).foregroundStyle(Brand.secondary)
            .accessibilityAddTraits(.isHeader)
            .padding(.top, 12).padding(.bottom, 4)
    }

    private func relativeDay(_ date: Date) -> String {
        let calendar = Calendar.current
        let days = calendar.dateComponents([.day], from: calendar.startOfDay(for: date),
                                           to: calendar.startOfDay(for: store.coachDate)).day ?? 0
        if days <= 0 { return "Today" }
        return days == 1 ? "Yesterday" : "\(days) days ago"
    }

    private func workoutRow(split: Split?, title: String, detail: String? = nil, recommended: Bool = false,
                            action: @escaping () -> Void) -> some View {
        let activity = split.map(WeekActivity.init(split:))
        return Button(action: action) {
            VStack(alignment: .leading, spacing: 4) {
                if recommended {
                    Text("Recommended").font(.footnote).foregroundStyle(Brand.secondary)
                }
                if let activity {
                    let name = Text(activity.glyph + " " + title).bold().foregroundStyle(activity.tint)
                    if let detail {
                        Text("\(name) · \(detail)").foregroundStyle(Brand.secondary)
                    } else {
                        name
                    }
                } else {
                    Label(title, systemImage: "plus").foregroundStyle(Brand.text)
                }
            }
            .multilineTextAlignment(.leading)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.vertical, 8)
            .frame(minHeight: 56)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .overlay(alignment: .bottom) { Rule() }
    }

    private var liftsToReview: [Exercise] {
        store.exercises.filter { gym.range(for: $0) != nil }
    }

    private var weightReview: some View {
        ForEach(liftsToReview) { lift in
            if let range = gym.range(for: lift) {
                Text(lift.title).font(.headline).padding(.top, 12)
                WeightInput(input: Binding(
                    get: { weights[lift] ?? "" }, set: { weights[lift] = $0 }
                ), range: range, unit: gym.unit, exercise: lift)
                .padding(.bottom, 12)
            }
        }
    }

    private var footer: some View {
        VStack(spacing: 0) {
            Button(action: startOrReview) {
                Text(store.needsWeights && page != .weights ? "Review weights" : "Start")
                    .font(.headline)
                    .frame(maxWidth: .infinity, minHeight: 52)
            }
            .buttonStyle(MainActionStyle())
            .disabled(page == .weights && !liftsToReview.allSatisfy {
                gym.allowsLoad(weights[$0]?.number ?? -1, for: $0)
            })
            .accessibilityIdentifier("workoutStart.confirm")
            if page != .weights {
                Button("Choose something else") {
                    page = .quick
                }
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(Brand.secondary)
                .frame(minHeight: 56)
                .accessibilityIdentifier("workoutStart.other")
            }
        }
        .padding(.top, 12)
        .fixedSize(horizontal: false, vertical: true)
        .layoutPriority(1)
    }

    private func canStartStrength() -> Bool {
        guard store.log.active == nil, store.log.gym == gym else { return false }
        return store.activeDayPlanOverride == nil || store.clearDayPlanOverride()
    }

    private func startOrReview() {
        guard store.log.active == nil else { return }
        if store.needsWeights && page != .weights {
            for lift in liftsToReview {
                let load = store.proposedLoad(for: lift) ?? store.suggestions[lift]?.load
                weights[lift] = load?.loadLabel
            }
            page = .weights
            return
        }
        guard canStartStrength() else { return }
        let entered = weights.compactMapValues(\.number)
        store.useWeights(entered)
        store.start()
    }
}

#if DEBUG && targetEnvironment(simulator)
extension TrainingLog {
    mutating func addWorkoutStartHistory(gym: Gym) throws {
        let workouts: [(Split, Exercise)] = [(.full, .crunch), (.push, .pushUp), (.legs, .squat), (.pull, .pullUp)]
        for (index, workout) in workouts.enumerated() {
            guard let date = Calendar.current.date(byAdding: .day, value: index * 2 - 9, to: Date.now) else { continue }
            let lift = try PlannedLift.build(workout.1, in: gym, topLoad: nil, light: false)
            try begin(WorkoutPlan(gym: gym, split: workout.0, minutes: 30, lifts: [lift], isCustom: true), at: date)
            if let next = active?.next {
                try record(next, load: 0, reps: 10, at: date.addingTimeInterval(30))
            }
            try end(at: date.addingTimeInterval(180))
        }
        defaultSplit = .push
    }
}
#endif
