import SwiftUI

// MARK: - Past Activity Feed (Scroll UP above Now)

struct TodayPastTimelineSection: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(CardioNavigation.self) private var navigation
    let presentation: TodayTimelinePresentation
    let onSelectCard: (TodayPastFeedCardModel) -> Void
    let onQuickMerge: (String) -> Void

    var heading = "EARLIER TODAY · RESETS MIDNIGHT"

    var body: some View {
        if !presentation.pastFeedItems.isEmpty {
            VStack(alignment: .leading, spacing: 10) {
                HStack(spacing: 8) {
                    Text(heading)
                        .font(.system(size: 10, weight: .bold, design: .monospaced))
                        .tracking(0.6)
                        .foregroundStyle(HealthV5Colors.secondary)
                    Spacer(minLength: 4)
                    Text("STRAIN SUM \(presentation.formattedStrainSum)")
                        .font(.system(size: 10, weight: .bold, design: .monospaced))
                        .foregroundStyle(HealthV5Colors.secondary)
                        .accessibilityIdentifier("today.past.strainSum")
                }
                .padding(.top, 4)

                VStack(alignment: .leading, spacing: 10) {
                    ForEach(presentation.pastFeedItems) { card in
                        pastCardRow(card)
                    }
                }
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 6)
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("today.pastSection")
        }
    }

    private func nodeSymbol(for kind: TodayPastFeedCardModel.Kind) -> String {
        switch kind {
        case .sleep: "moon.fill"
        case .cardioWorkout: "figure.run"
        case .strengthSession: "dumbbell.fill"
        case .activityBlock, .lightActivity, .steps: "figure.walk"
        }
    }

    private func nodeColor(for kind: TodayPastFeedCardModel.Kind) -> Color {
        switch kind {
        case .sleep: HealthV5Colors.sleepRem
        case .cardioWorkout: HealthV5Colors.loadCardio
        case .strengthSession: HealthV5Colors.push
        case .lightActivity: WeekActivity.rest.tint
        case .activityBlock, .steps: HealthV5Colors.loadSteps
        }
    }

    private func pastCardRow(_ card: TodayPastFeedCardModel) -> some View {
        let tint = nodeColor(for: card.kind)
        let walk = card.kind == .lightActivity
        return HStack(alignment: .top, spacing: 10) {
            VStack(spacing: 0) {
                ZStack {
                    Circle()
                        .fill(HealthV5Colors.surface)
                        .frame(width: 28, height: 28)
                    Circle()
                        .stroke(tint, lineWidth: 1.5)
                        .frame(width: 28, height: 28)
                    Image(systemName: nodeSymbol(for: card.kind))
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundStyle(tint)
                }
                Rectangle()
                    .fill(HealthV5Colors.rail.opacity(0.6))
                    .frame(width: 2)
                    .frame(maxHeight: .infinity)
            }
            .frame(width: 28)
            .accessibilityHidden(true)

            Button {
                if card.kind == .cardioWorkout || card.kind == .lightActivity,
                   let id = card.workoutID.flatMap(UUID.init(uuidString:)),
                   let workout = store.displayWorkouts.first(where: { $0.id == id && $0.activity.isCardio }) {
                    navigation.open(workout, from: "today")
                } else {
                    onSelectCard(card)
                }
            } label: {
                VStack(alignment: .leading, spacing: 6) {
                    HStack(spacing: 8) {
                        Text("\(card.timestampLabel) · \(card.sourceLabel)")
                            .font(.system(size: 10.5, weight: .semibold, design: .monospaced))
                            .foregroundStyle(HealthV5Colors.secondary)
                            .lineLimit(1)
                        Spacer(minLength: 4)
                        if let strainChip = card.formattedStrainChip {
                            Text(strainChip)
                                .font(.system(size: 11, weight: .bold, design: .monospaced))
                                .foregroundStyle(HealthV5Colors.accent)
                                .padding(.horizontal, 7)
                                .padding(.vertical, 2)
                                .background(HealthV5Colors.accentSubtle, in: Capsule())
                                .accessibilityIdentifier("today.past.strain.\(card.id)")
                        } else {
                            Text(card.metricSummary)
                                .font(.caption.weight(.semibold).monospacedDigit())
                                .foregroundStyle(HealthV5Colors.secondary)
                        }
                    }

                    HStack(alignment: .firstTextBaseline, spacing: 8) {
                        Text(walk ? "◌ " + card.title : card.title)
                            .font(.subheadline.weight(.bold))
                            .foregroundStyle(walk ? HealthV5Colors.secondary : HealthV5Colors.text)
                            .multilineTextAlignment(.leading)
                        Spacer(minLength: 4)
                        if card.formattedStrainChip != nil {
                            Text(card.metricSummary)
                                .font(.caption.weight(.semibold).monospacedDigit())
                                .foregroundStyle(HealthV5Colors.secondary)
                                .lineLimit(1)
                        }
                    }

                    if !card.segments.isEmpty {
                        TodaySegmentBar(segments: card.segments, height: 8)
                        WrapLayout(spacing: 8, lineSpacing: 4) {
                            ForEach(card.segments) { seg in
                                HStack(spacing: 4) {
                                    RoundedRectangle(cornerRadius: 2, style: .continuous)
                                        .fill(seg.tone.color)
                                        .frame(width: 7, height: 7)
                                    Text(seg.label)
                                        .font(.caption2)
                                        .foregroundStyle(HealthV5Colors.secondary)
                                }
                            }
                        }
                    }

                    if !card.hourlyBars.isEmpty {
                        HStack(alignment: .bottom, spacing: 3) {
                            ForEach(Array(card.hourlyBars.enumerated()), id: \.offset) { _, fraction in
                                RoundedRectangle(cornerRadius: 2, style: .continuous)
                                    .fill(HealthV5Colors.loadSteps.opacity(0.85))
                                    .frame(maxWidth: .infinity)
                                    .frame(height: max(4, 22 * CGFloat(fraction)))
                            }
                        }
                        .frame(height: 24, alignment: .bottom)
                        .accessibilityHidden(true)
                    }

                    mergePill(for: card.mergeStatus, id: card.workoutID)

                    if let takeaway = card.takeaway, !takeaway.isEmpty {
                        Text(takeaway)
                            .font(.caption)
                            .foregroundStyle(HealthV5Colors.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                .padding(.horizontal, 13)
                .padding(.vertical, 11)
                .frame(maxWidth: .infinity, alignment: .leading)
                .contentShape(Rectangle())
                .background(walk ? Color.clear : HealthV5Colors.surface, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .stroke(HealthV5Colors.separator, lineWidth: walk ? 0.5 : 1))
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("today.past.card.\(card.id)")
        }
    }

    @ViewBuilder
    private func mergePill(for status: TodayPastFeedCardModel.MergeStatus, id: String?) -> some View {
        switch status {
        case .none:
            EmptyView()
        case .merged(let summary):
            HStack(spacing: 6) {
                Image(systemName: "checkmark")
                    .font(.caption2.weight(.bold))
                Text(summary)
                    .font(.caption.weight(.semibold))
                    .fixedSize(horizontal: false, vertical: true)
            }
            .foregroundStyle(HealthV5Colors.accent)
            .padding(.horizontal, 10)
            .padding(.vertical, 6)
            .background(HealthV5Colors.accentSubtle, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).stroke(HealthV5Colors.accentBorder, lineWidth: 1))
            .accessibilityLabel("Merged watch and Hearth Fit. Double tap to review sources.")
        case .pendingDuplicate(let summary):
            HStack(spacing: 8) {
                Button(action: { if let id { onQuickMerge(id) } }) {
                    Text("Merge in 1 tap")
                        .font(.caption.weight(.bold))
                        .foregroundStyle(HealthV5Colors.onAccent)
                        .padding(.horizontal, 10)
                        .frame(minHeight: 44)
                        .background(HealthV5Colors.caution, in: Capsule())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Merge duplicate watch and Hearth Fit workout in one tap.")
                .accessibilityIdentifier("today.past.mergeOneTap")

                HStack(spacing: 4) {
                    Image(systemName: "exclamationmark.triangle.fill")
                        .font(.caption2)
                    Text(summary)
                        .font(.caption2.weight(.semibold))
                }
                .foregroundStyle(HealthV5Colors.caution)
            }
        }
    }
}

// MARK: - Latest Past Peek + Centered Now Datum Divider + Completed Count Pill

struct TodayNowAnchorView: View {
    @Environment(\.dynamicTypeSize) private var type
    let nowTimeText: String
    @Environment(WorkoutStore.self) private var store
    @Environment(CardioNavigation.self) private var navigation
    let presentation: TodayTimelinePresentation
    let showLatestPastPeek: Bool
    let onTapNow: () -> Void
    let onJumpToPast: () -> Void

    var body: some View {
        VStack(spacing: 8) {
            if showLatestPastPeek, let peekTitle = presentation.latestPastPeekTitle {
                Button(action: onJumpToPast) {
                    HStack(spacing: 8) {
                        Circle()
                            .fill(HealthV5Colors.success)
                            .frame(width: 8, height: 8)
                            .accessibilityHidden(true)
                        Text(peekTitle)
                            .font(.caption.weight(.bold).monospacedDigit())
                            .foregroundStyle(HealthV5Colors.text)
                            .lineLimit(1)
                        Spacer(minLength: 4)
                        Text("Earlier ↑")
                            .font(.caption.weight(.bold))
                            .foregroundStyle(HealthV5Colors.accent)
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 8)
                    .frame(minHeight: 38)
                    .background(HealthV5Colors.surface, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                    .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).stroke(HealthV5Colors.separator, lineWidth: 1))
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Latest completed activity: \(peekTitle).")
                .accessibilityHint("Double tap to view earlier today.")
                .accessibilityIdentifier("today.pastPeek")
            }

            let layout = type.isAccessibilitySize ? AnyLayout(VStackLayout(spacing: 6)) : AnyLayout(HStackLayout(spacing: 6))
            layout {
                Rectangle()
                    .fill(HealthV5Colors.nowLine)
                    .frame(height: 1)
                    .frame(minWidth: 6)

                Button(action: onTapNow) {
                    HStack(spacing: 6) {
                        Circle()
                            .fill(HealthV5Colors.now)
                            .frame(width: 7, height: 7)
                        Text("Now · \(nowTimeText)")
                            .font(.system(size: 11, weight: .bold, design: .monospaced))
                    }
                    .foregroundStyle(HealthV5Colors.now)
                    .padding(.horizontal, 11)
                    .frame(minHeight: 44)
                    .background(HealthV5Colors.surface, in: Capsule())
                    .overlay(Capsule().stroke(HealthV5Colors.nowLine, lineWidth: 1))
                }
                .layoutPriority(1)
                .buttonStyle(.plain)
                .accessibilityLabel("Now, \(nowTimeText).")
                .accessibilityHint("Double tap to anchor timeline at current time.")
                .accessibilityIdentifier("today.nowPill")

                if let completedLabel = presentation.completedJumpPillLabel {
                    Button(action: onJumpToPast) {
                        Text(completedLabel)
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.text)
                            .padding(.horizontal, 10)
                            .frame(minHeight: 44)
                            .background(HealthV5Colors.raised, in: Capsule())
                            .overlay(Capsule().stroke(HealthV5Colors.separator, lineWidth: 1))
                    }
                    .buttonStyle(.plain)
                    .layoutPriority(1)
                    .accessibilityLabel("\(presentation.completedSessionCount) completed today.")
                    .accessibilityHint("Double tap to scroll into earlier activity.")
                    .accessibilityIdentifier("today.pastJumpPill")
                }

                Rectangle()
                    .fill(HealthV5Colors.nowLine)
                    .frame(height: 1)
                    .frame(minWidth: 6)
            }
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("today.nowDivider")
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 6)
    }
}
