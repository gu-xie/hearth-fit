import SwiftUI

struct SessionRecapCard: View {
    @Environment(\.dynamicTypeSize) private var type
    let recap: SessionRecap

    private var hasPR: Bool {
        recap.milestones.contains { $0.kind == .e1rmPR || $0.kind == .loadPR || $0.kind == .repPR }
    }

    private var hasHighlight: Bool {
        hasPR || recap.milestones.contains { $0.kind == .unlockedProgress || $0.kind == .weeklyGoalHit }
    }

    private var visibleMilestones: [SessionMilestone] {
        Array(recap.milestones.prefix(5))
    }

    private var visibleGrowth: [SessionLiftGrowth] {
        Array(recap.liftGrowth.prefix(4))
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            header
            keyMetrics
            if !visibleMilestones.isEmpty {
                Rule()
                milestonesSection
            }
            if !visibleGrowth.isEmpty {
                Rule()
                growthSection
            }
            if !recap.groupProgress.isEmpty {
                Rule()
                weeklyTargetsSection
            }
            Rule()
            scienceNote
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Brand.surface, in: Plate(cut: 10))
        .overlay {
            Plate(cut: 10).stroke(
                hasPR ? Brand.success.opacity(0.5) : Brand.separator,
                lineWidth: hasPR ? 1.1 : 0.7
            )
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("sessionRecap")
    }

    private var header: some View {
        VStack(alignment: .leading, spacing: 5) {
            HStack(alignment: .center, spacing: 8) {
                IndexLabel("Session Progress")
                Spacer(minLength: 4)
                if recap.weeklyStreak >= 2 {
                    HStack(spacing: 4) {
                        Image(systemName: "flame.fill")
                            .font(.caption2.bold())
                            .accessibilityHidden(true)
                        Text("\(recap.weeklyStreak)w streak")
                            .font(.caption2.weight(.semibold).monospacedDigit())
                    }
                    .foregroundStyle(Brand.onAccent)
                    .padding(.horizontal, 8)
                    .padding(.vertical, 3)
                    .background(Brand.accent, in: Plate(cut: 4))
                    .fixedSize(horizontal: true, vertical: false)
                    .accessibilityElement(children: .combine)
                    .accessibilityLabel("\(recap.weeklyStreak)-week training streak")
                }
            }
            Text(recap.headlineReward)
                .font(.headline.bold())
                .tracking(-0.3)
                .foregroundStyle(hasHighlight ? Brand.success : Brand.accent)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    private var keyMetrics: some View {
        let layout = type > .xxLarge
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8))
            : AnyLayout(HStackLayout(alignment: .top, spacing: 8))

        return layout {
            metricTile(
                label: "Sets & reps",
                value: "\(recap.workingSets) sets",
                detail: "\(recap.totalReps) reps",
                detailColor: Brand.secondary
            )
            if recap.totalVolume > 0 && recap.totalVolume.isFinite {
                let deltaDetail: String? = recap.volumeDeltaPercent.flatMap { pct in
                    guard pct.isFinite else { return nil }
                    if abs(pct) > 9_999.0 {
                        return "\(pct > 0 ? "+" : "-")>9999% vs last"
                    }
                    let formatted = abs(pct).formatted(.number.grouping(.never).precision(.fractionLength(0)))
                    let sign = pct >= 0.5 ? "+" : (pct <= -0.5 ? "-" : "")
                    return "\(sign)\(formatted)% vs last"
                }
                let isPositive = (recap.volumeDeltaPercent ?? 0) >= 0
                let formattedVolume = recap.totalVolume.formatted(.number.precision(.fractionLength(0)))
                metricTile(
                    label: "Volume",
                    value: "\(formattedVolume) \(recap.unit.rawValue)",
                    detail: deltaDetail ?? "Total lifted",
                    detailColor: deltaDetail == nil ? Brand.secondary : (isPositive ? Brand.success : Brand.secondary)
                )
            }
            if recap.strengthScoreAfter > 0 {
                let delta = recap.strengthScoreDelta
                let detail: String = {
                    if delta > 0 { return "+\(delta) pts" }
                    if delta < 0 { return "\(delta) pts" }
                    return "Strength index"
                }()
                metricTile(
                    label: "Strength score",
                    value: "\(recap.strengthScoreAfter)",
                    detail: detail,
                    detailColor: delta > 0 ? Brand.success : Brand.secondary
                )
            }
        }
    }

    private func metricTile(label: String, value: String, detail: String, detailColor: Color) -> some View {
        VStack(alignment: .leading, spacing: 3) {
            IndexLabel(label)
                .lineLimit(type.isAccessibilitySize ? nil : 1)
            Text(value)
                .font(.subheadline.bold().monospacedDigit())
                .foregroundStyle(Brand.text)
                .lineLimit(type.isAccessibilitySize ? nil : 1)
                .minimumScaleFactor(0.8)
            Text(detail)
                .font(.caption.weight(.medium).monospacedDigit())
                .foregroundStyle(detailColor)
                .lineLimit(type.isAccessibilitySize ? nil : 1)
                .minimumScaleFactor(0.8)
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 8)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Brand.raised, in: Plate(cut: 7))
        .accessibilityElement(children: .combine)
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
            IndexLabel("Weekly target progress")
            ForEach(recap.groupProgress) { item in
                let fraction = min(1.0, max(0.0, Double(item.afterSets) / Double(max(1, item.goalSets))))
                let barColor = item.metGoal ? Brand.success : Brand.color(for: item.group)
                VStack(alignment: .leading, spacing: 4) {
                    HStack(spacing: 6) {
                        Text(item.group.rawValue)
                            .font(.footnote.weight(.semibold))
                            .foregroundStyle(Brand.text)
                        if item.metGoal {
                            Image(systemName: "checkmark.circle.fill")
                                .font(.caption2.bold())
                                .foregroundStyle(Brand.success)
                                .accessibilityHidden(true)
                        }
                        Spacer(minLength: 4)
                        Text("\(item.afterSets) / \(item.goalSets) sets")
                            .font(.footnote.monospacedDigit())
                            .foregroundStyle(item.metGoal ? Brand.success : Brand.secondary)
                    }
                    Plate(cut: 2).fill(Brand.separator)
                        .overlay(alignment: .leading) {
                            GeometryReader { proxy in
                                if fraction > 0 {
                                    Plate(cut: 2)
                                        .fill(barColor)
                                        .frame(width: max(4, proxy.size.width * CGFloat(fraction)), height: proxy.size.height)
                                }
                            }
                        }
                        .frame(height: 5)
                        .accessibilityHidden(true)
                }
                .accessibilityElement(children: .combine)
                .accessibilityLabel("\(item.group.rawValue) weekly target")
                .accessibilityValue("\(item.afterSets) of \(item.goalSets) sets\(item.metGoal ? ", target hit" : "")")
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
