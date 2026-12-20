import SwiftUI

struct MusclesView: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dynamicTypeSize) private var type
    @State private var showMethod = false
    @State private var selected: Muscle?

    var body: some View {
        TimelineView(.periodic(from: .now, by: 60)) { clock in
            let levels = store.log.recovery(at: clock.date, including: store.recoveryActivities)
            let imports = store.recoveryActivities.filter { $0.impact(at: clock.date) > 0 }.count
            let latest = latestSets(at: clock.date)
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
                            Button { selected = muscle } label: {
                                HStack {
                                    Plate(cut: 2).fill(Brand.color(for: muscle.group)).frame(width: 6, height: 12)
                                    let last = latest[muscle].map { elapsed(since: $0, now: clock.date) }
                                    let percentage = levels[muscle].map { "\($0)%" } ?? "–"
                                    if type > .xxLarge {
                                        VStack(alignment: .leading, spacing: 4) {
                                            Text(muscle.rawValue).font(.subheadline.weight(.medium))
                                            Text(last.map { "\($0) ago · \(percentage)" } ?? "No sets")
                                                .font(.footnote.monospacedDigit()).foregroundStyle(Brand.secondary)
                                        }
                                        .multilineTextAlignment(.leading).padding(.vertical, 8)
                                        Spacer(minLength: 4)
                                    } else {
                                        Text(muscle.rawValue).font(.subheadline.weight(.medium))
                                        Spacer(minLength: 4)
                                        Text(last ?? "No sets").font(.footnote).foregroundStyle(Brand.secondary)
                                        Text(percentage)
                                            .font(.subheadline.weight(.medium).monospacedDigit())
                                            .frame(minWidth: 61, alignment: .trailing)
                                    }
                                    Image(systemName: "chevron.right").font(.caption2).foregroundStyle(Brand.secondary)
                                }.frame(minHeight: 44).contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("muscle.\(muscle.rawValue)")
                            Rule()
                        }
                    }.frame(maxWidth: .infinity)
                }
            }
        }
        .sheet(item: $selected) { muscle in
            MuscleHistory(muscle: muscle)
        }
        .sheet(isPresented: $showMethod) {
            NavigationStack {
                List {
                    Text("The diagrams show the front and back together. Brighter blue means a higher estimate. Gray areas have no estimate.")
                    Text("Each work set subtracts 10 points minus your reps in reserve from its primary muscle. We use 2 if you skip effort. The effect fades evenly over 48 hours.")
                    if store.log.health?.importWorkouts == true {
                        Text("If you include Apple Health, recent activity also counts. The estimate uses duration and activity type. A one-hour run contributes 30 points to legs, a ride contributes 20 and a walk contributes 8. Each workout is capped at 40 points per affected muscle and fades over 48 hours.")
                        Text("Open an activity in Journal to see which muscles it affects. Turn off Use for recovery in Apple Health settings to keep imports in Journal only.")
                    }
                    Text("Warm-ups don’t count. This is a rough training estimate. It cannot measure readiness or diagnose an injury.")
                }
                .navigationTitle("Recovery estimates")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar { Button("Done") { showMethod = false } }
            }.presentationDetents([.medium, .large])
        }
    }

    private func latestSets(at date: Date) -> [Muscle: Date] {
        var result: [Muscle: Date] = [:]
        for session in store.log.history + [store.log.active].compactMap({ $0 }) {
            for set in session.workingSets {
                let muscle = set.exercise.muscle
                result[muscle] = max(result[muscle] ?? .distantPast, set.loggedAt)
            }
        }
        for workout in store.recoveryActivities where workout.impact(at: date) > 0 {
            for muscle in workout.activity.muscles {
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
    let muscle: Muscle

    var body: some View {
        let sessions = ([store.log.active].compactMap { $0 } + store.log.history).filter { session in
            session.workingSets.contains { $0.exercise.muscle == muscle }
        }
        NavigationStack {
            List {
                let recent = store.recoveryActivities.filter {
                    $0.activity.muscles.contains(muscle) && $0.impact(at: .now) > 0
                }
                if !recent.isEmpty {
                    Section("Recent activity from Apple Health") {
                        ForEach(recent) { workout in
                            VStack(alignment: .leading, spacing: 4) {
                                Label(workout.title, systemImage: workout.activity.symbol)
                                Text("\(workout.endedAt.formatted(date: .abbreviated, time: .shortened)) · \(duration(workout.duration))")
                                    .font(.footnote).foregroundStyle(Brand.secondary)
                            }
                        }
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
                    } header: { Text("Available here") } footer: {
                        Text("No work sets logged yet.")
                    }
                }
                ForEach(sessions) { session in
                    Section(session.startedAt.formatted(date: .abbreviated, time: .shortened)) {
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
                                            lift.exercise.allowsAddedWeight
                                                ? "\(lift.exercise.loadDisplay(set.actual.load, unit: session.plan.gym.unit)) × \(set.actual.reps)"
                                                : set.actual.description(unit: session.plan.gym.unit)
                                        }.joined(separator: "  ·  "))
                                            .font(.footnote.monospacedDigit()).foregroundStyle(.secondary)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            .navigationTitle(muscle.rawValue)
            .fullScreenCover(item: $preview) { RoutinePreview(routine: $0) }
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("Done") { dismiss() } }
        }.presentationDetents([.medium, .large])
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
