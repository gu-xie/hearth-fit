import SwiftUI

struct SessionRecapCard: View {
    @Environment(\.dynamicTypeSize) private var type
    let session: TrainingSession
    let recap: SessionRecap
    @State private var showsSets = false
    @State private var showsGoals = false

    private var visibleMilestones: [SessionMilestone] { Array(recap.milestones.prefix(5)) }
    private var visibleGrowth: [SessionLiftGrowth] { Array(recap.liftGrowth.prefix(4)) }

    private var lifts: [Exercise] {
        let performed = Set(session.completed.map(\.exercise))
        return session.plan.lifts.map(\.exercise).filter(performed.contains)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            loggedWork
            if recap.strengthScoreAfter > 0 { strength }
            if !recap.groupProgress.isEmpty { weeklyTargetsSection }
            DisclosureGroup {
                VStack(alignment: .leading, spacing: 14) {
                    if let change = recap.volumeDeltaPercent, change.isFinite {
                        Text("Work volume \(change > 0 ? "+" : "")\(change.formatted(.number.precision(.fractionLength(0))))% vs last \(session.plan.split.shortTitle) workout.")
                            .font(.footnote)
                    }
                    if !visibleMilestones.isEmpty { milestonesSection }
                    if !visibleGrowth.isEmpty { growthSection }
                    scienceNote
                }
                .padding(.vertical, 10)
            } label: {
                Text(recap.headlineReward)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(Brand.accent)
                    .frame(minHeight: 44)
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("sessionRecap")
    }

    private var loggedWork: some View {
        let warmups = session.completed.count - recap.workingSets
        let count = "\(recap.workingSets) work set\(recap.workingSets == 1 ? "" : "s")"
        let total = session.completed.count
        return VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 12) {
                if let first = lifts.first, !type.isAccessibilitySize {
                    MovementThumbnail(exercise: first)
                        .frame(width: 60, height: 50)
                        .clipShape(Plate(cut: 7))
                }
                VStack(alignment: .leading, spacing: 3) {
                    Text(lifts.count == 1 ? lifts[0].title : "\(lifts.count) lifts")
                        .font(.title3.bold()).tracking(-0.4)
                    Text(warmups == 0 ? count : "\(warmups) warm-up\(warmups == 1 ? "" : "s") · \(count)")
                        .font(.footnote).foregroundStyle(Brand.secondary)
                }
            }
            Rule()
            let layout = type > .xxLarge
                ? AnyLayout(VStackLayout(alignment: .leading, spacing: 10))
                : AnyLayout(HStackLayout(alignment: .top, spacing: 12))
            layout {
                if recap.workingSets == 1, let entry = session.workingSets.first {
                    metric("Work set", entry.actual.description(for: entry.exercise, unit: recap.unit))
                } else {
                    metric("Work reps", "\(recap.totalReps)")
                }
                if recap.totalVolume > 0 && recap.totalVolume.isFinite {
                    if type <= .xxLarge { Spacer(minLength: 0) }
                    metric("Work volume", "\(recap.totalVolume.formatted(.number.precision(.fractionLength(0...2)))) \(recap.unit.rawValue)")
                }
            }
            Button {
                showsSets.toggle()
            } label: {
                HStack {
                    Text(showsSets ? "Hide sets" : (total == 1 ? "View set" : "View all \(total) sets"))
                    Image(systemName: showsSets ? "chevron.up" : "chevron.down").font(.caption.bold())
                }
                .font(.subheadline.weight(.semibold)).frame(minHeight: 44)
            }
            .foregroundStyle(Brand.accent)
            .accessibilityIdentifier("recapSets")
            if showsSets {
                ForEach(Array(session.completed.enumerated()), id: \.offset) { index, entry in
                    Rule()
                    layout {
                        VStack(alignment: .leading, spacing: 3) {
                            if lifts.count > 1 { Text(entry.exercise.title).fontWeight(.medium) }
                            Text("\(index + 1) · \(entry.actual.isWarmup ? "Warm-up" : "Work set")")
                                .foregroundStyle(Brand.secondary)
                        }
                        if type <= .xxLarge { Spacer(minLength: 0) }
                        Text(entry.actual.description(for: entry.exercise, unit: recap.unit))
                            .fontWeight(.semibold).monospacedDigit()
                    }
                    .font(.subheadline)
                    .accessibilityElement(children: .combine)
                    .accessibilityIdentifier("loggedSet.\(index)")
                }
            }
        }
        .panel(padding: 16)
    }

    private func metric(_ label: String, _ value: String) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            IndexLabel(label)
            Text(value).font(.headline.monospacedDigit())
        }
        .accessibilityElement(children: .combine)
    }

    private var strength: some View {
        let delta = recap.strengthScoreDelta
        return VStack(alignment: .leading, spacing: 4) {
            HStack {
                Text(delta == nil ? "First strength score" : "Strength score")
                    .font(.headline)
                Spacer()
                Text("\(recap.strengthScoreAfter)").font(.title2.bold().monospacedDigit())
            }
            if let delta {
                Text(delta == 0 ? "Unchanged since your last workout" : "\(delta > 0 ? "+" : "")\(delta) pts since your last workout")
                    .foregroundStyle(delta > 0 ? Brand.success : Brand.secondary)
            } else {
                Text("Your baseline for future comparisons.").foregroundStyle(Brand.secondary)
            }
        }
        .font(.footnote).padding(14)
        .background(Brand.raised, in: Plate(cut: 9))
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("recapStrength")
    }

    private var milestonesSection: some View {
        VStack(alignment: .leading, spacing: 8) {
            IndexLabel("Rewards & milestones")
            ForEach(Array(visibleMilestones.enumerated()), id: \.element.id) { index, milestone in
                HStack(alignment: .top, spacing: 9) {
                    Image(systemName: icon(for: milestone.kind))
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(tint(for: milestone.kind))
                        .frame(width: 20, alignment: .center)
                        .padding(.top, 1)
                        .accessibilityHidden(true)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(milestone.title)
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(Brand.text)
                            .fixedSize(horizontal: false, vertical: true)
                        Text(milestone.detail)
                            .font(.footnote.monospacedDigit())
                            .foregroundStyle(Brand.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                .accessibilityElement(children: .combine)
                .accessibilityIdentifier("recapMilestone.\(index)")
            }
        }
    }

    private var growthSection: some View {
        VStack(alignment: .leading, spacing: 7) {
            IndexLabel("Lift growth vs last session")
            ForEach(visibleGrowth) { entry in
                let layout = type > .xxLarge
                    ? AnyLayout(VStackLayout(alignment: .leading, spacing: 2))
                    : AnyLayout(HStackLayout(alignment: .firstTextBaseline, spacing: 8))
                layout {
                    VStack(alignment: .leading, spacing: 1) {
                        Text(entry.exercise.title)
                            .font(.subheadline.weight(.medium))
                            .foregroundStyle(Brand.text)
                        Text(entry.headline)
                            .font(.caption.monospacedDigit())
                            .foregroundStyle(Brand.secondary)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    Text(entry.deltaLabel)
                        .font(.caption.weight(.semibold).monospacedDigit())
                        .foregroundStyle(entry.improved ? Brand.success : Brand.secondary)
                        .fixedSize(horizontal: true, vertical: false)
                }
                .accessibilityElement(children: .combine)
            }
        }
    }

    private var weeklyTargetsSection: some View {
        VStack(alignment: .leading, spacing: 8) {
            ForEach(recap.groupProgress) { item in
                let barColor = item.metGoal ? Brand.success : Brand.color(for: item.group)
                let segments = max(1, min(24, item.goalSets))
                let progress = Double(item.afterSets) / Double(max(1, item.goalSets)) * Double(segments)
                Button { showsGoals.toggle() } label: {
                    VStack(alignment: .leading, spacing: 6) {
                        HStack {
                            Text("\(item.group.rawValue) this week")
                                .font(.subheadline.weight(.semibold)).foregroundStyle(Brand.text)
                            Spacer(minLength: 4)
                            Text("\(item.afterSets) of \(item.goalSets) work sets")
                                .font(.footnote.monospacedDigit())
                            Image(systemName: item.metGoal ? "checkmark.circle.fill" : "info.circle")
                        }
                        HStack(spacing: 4) {
                            ForEach(0..<segments, id: \.self) { index in
                                Plate(cut: 2).fill(Brand.separator)
                                    .overlay(alignment: .leading) {
                                        Plate(cut: 2).fill(barColor)
                                            .scaleEffect(x: max(0, min(1, progress - Double(index))), anchor: .leading)
                                    }
                            }
                        }
                        .frame(height: 8)
                        .accessibilityHidden(true)
                    }
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
                }
                .accessibilityIdentifier("weeklyRecap.\(item.group.rawValue)")
            }
            if showsGoals {
                Text("Only work sets count toward weekly goals. Your warm-ups stay in the log.")
                    .font(.footnote).foregroundStyle(Brand.secondary)
            }
        }
    }

    private var scienceNote: some View {
        HStack(alignment: .top, spacing: 8) {
            Image(systemName: "waveform.path.ecg")
                .font(.footnote.weight(.semibold))
                .foregroundStyle(Brand.accent)
                .padding(.top, 2)
                .accessibilityHidden(true)
            Text(recap.adaptationNote)
                .font(.footnote)
                .foregroundStyle(Brand.secondary)
                .fixedSize(horizontal: false, vertical: true)
        }
        .accessibilityElement(children: .combine)
    }

    private func icon(for kind: SessionMilestone.Kind) -> String {
        switch kind {
        case .e1rmPR, .loadPR, .repPR: "trophy.fill"
        case .unlockedProgress: "arrow.up.circle.fill"
        case .weeklyGoalHit: "checkmark.seal.fill"
        case .streak: "flame.fill"
        case .firstBaseline: "flag.checkered"
        }
    }

    private func tint(for kind: SessionMilestone.Kind) -> Color {
        switch kind {
        case .e1rmPR, .loadPR, .repPR, .weeklyGoalHit: Brand.success
        case .unlockedProgress, .streak: Brand.accent
        case .firstBaseline: Brand.secondary
        }
    }
}
