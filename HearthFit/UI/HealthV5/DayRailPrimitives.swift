import SwiftUI

/// Chronological Day Rail spine container.
/// Renders the left vertical time spine on regular Dynamic Type and cleanly
/// reflows stops to single-column cards at AX3 with 0px horizontal overflow.
struct DayRailSpineContainer<Content: View>: View {
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @ViewBuilder let content: Content

    init(@ViewBuilder content: () -> Content) {
        self.content = content()
    }

    var body: some View {
        ZStack(alignment: .topLeading) {
            if !dynamicTypeSize.isAccessibilitySize {
                LinearGradient(
                    colors: [
                        HealthV5Colors.readinessHigh,
                        HealthV5Colors.accent,
                        HealthV5Colors.sleepRem
                    ],
                    startPoint: .top,
                    endPoint: .bottom
                )
                .opacity(0.72)
                .frame(width: 1.5)
                .padding(.leading, 57)
                .padding(.top, 14)
                .padding(.bottom, 18)
                .accessibilityHidden(true)
            }

            VStack(alignment: .leading, spacing: 14) {
                content
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}

/// One chronological stop on the Day Rail.
/// Standard layout: 48pt right-aligned time + 11pt spine node + flexible card.
/// AX3 layout: inline node + time header stacked directly above full-width card.
struct DayRailStopRow<Content: View>: View {
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    let timeText: String
    var subTimeText: String? = nil
    var nodeTint: Color = HealthV5Colors.node
    var isHollow: Bool = true
    @ViewBuilder let content: Content

    init(
        timeText: String,
        subTimeText: String? = nil,
        nodeTint: Color = HealthV5Colors.node,
        isHollow: Bool = true,
        @ViewBuilder content: () -> Content
    ) {
        self.timeText = timeText
        self.subTimeText = subTimeText
        self.nodeTint = nodeTint
        self.isHollow = isHollow
        self.content = content()
    }

    var body: some View {
        if dynamicTypeSize.isAccessibilitySize {
            VStack(alignment: .leading, spacing: 6) {
                HStack(spacing: 8) {
                    nodeDot
                    Text(timeText)
                        .font(.footnote.weight(.semibold).monospacedDigit())
                        .foregroundStyle(nodeTint)
                    if let subTimeText, !subTimeText.isEmpty {
                        Text("· \(subTimeText)")
                            .font(.caption.weight(.medium))
                            .foregroundStyle(HealthV5Colors.secondary)
                    }
                }
                .accessibilityHidden(true)

                content
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        } else {
            HStack(alignment: .top, spacing: 0) {
                VStack(alignment: .trailing, spacing: 1) {
                    Text(timeText)
                        .font(.caption.weight(.semibold).monospacedDigit())
                        .foregroundStyle(nodeTint)
                        .multilineTextAlignment(.trailing)
                    if let subTimeText, !subTimeText.isEmpty {
                        Text(subTimeText)
                            .font(.caption2.weight(.medium))
                            .foregroundStyle(HealthV5Colors.secondary)
                            .multilineTextAlignment(.trailing)
                    }
                }
                .frame(width: 48, alignment: .trailing)
                .padding(.top, 2)
                .accessibilityHidden(true)

                nodeDot
                    .frame(width: 19, alignment: .center)
                    .padding(.top, 5)
                    .accessibilityHidden(true)

                content
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    private var nodeDot: some View {
        Circle()
            .fill(isHollow ? HealthV5Colors.canvas : nodeTint)
            .overlay(
                Circle()
                    .stroke(nodeTint, lineWidth: 2)
            )
            .frame(width: 11, height: 11)
    }
}

/// Live horizontal NOW divider along the Day Rail.
/// Announces exact §5.2 VoiceOver label: "Current time {timeText}".
struct DayRailNowDivider: View {
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    let timeText: String

    var body: some View {
        Group {
            if dynamicTypeSize.isAccessibilitySize {
                HStack(spacing: 8) {
                    nowDot
                    Text("NOW · \(timeText)")
                        .font(.caption.weight(.bold).monospacedDigit())
                        .foregroundStyle(HealthV5Colors.now)
                    Rectangle()
                        .fill(HealthV5Colors.nowLine)
                        .frame(height: 1.5)
                }
            } else {
                HStack(spacing: 0) {
                    Text(timeText)
                        .font(.caption2.weight(.bold).monospacedDigit())
                        .foregroundStyle(HealthV5Colors.now)
                        .frame(width: 48, alignment: .trailing)

                    nowDot
                        .frame(width: 19, alignment: .center)

                    HStack(spacing: 8) {
                        Text("NOW")
                            .font(.caption2.weight(.bold))
                            .foregroundStyle(HealthV5Colors.now)
                        Rectangle()
                            .fill(HealthV5Colors.nowLine)
                            .frame(height: 1.5)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(HealthV5Accessibility.nowDividerLabel(timeText: timeText))
    }

    private var nowDot: some View {
        ZStack {
            Circle()
                .fill(HealthV5Colors.nowHalo)
                .frame(width: 18, height: 18)
            Circle()
                .fill(HealthV5Colors.now)
                .frame(width: 9, height: 9)
        }
    }
}

/// Signature 1px chamfered plate card using shipped `Plate(cut:)` geometry.
struct HealthV5ChamferCard<Content: View>: View {
    var cut: CGFloat = 8
    var borderColor: Color = HealthV5Colors.separator
    var background: Color = HealthV5Colors.surface
    var tintOverlay: Color? = nil
    var padding: CGFloat = 14
    @ViewBuilder let content: Content

    init(
        cut: CGFloat = 8,
        borderColor: Color = HealthV5Colors.separator,
        background: Color = HealthV5Colors.surface,
        tintOverlay: Color? = nil,
        padding: CGFloat = 14,
        @ViewBuilder content: () -> Content
    ) {
        self.cut = cut
        self.borderColor = borderColor
        self.background = background
        self.tintOverlay = tintOverlay
        self.padding = padding
        self.content = content()
    }

    var body: some View {
        content
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(padding)
            .background {
                ZStack {
                    background
                    if let tintOverlay {
                        LinearGradient(
                            colors: [tintOverlay, .clear],
                            startPoint: .topLeading,
                            endPoint: .bottomTrailing
                        )
                    }
                }
                .clipShape(Plate(cut: cut))
            }
            .overlay(
                Plate(cut: cut)
                    .stroke(borderColor, lineWidth: 1)
            )
            .shadow(color: HealthV5Colors.plateShadow, radius: 6, x: 0, y: 2)
    }
}

/// Polish #4 compact chamfered action button with generous horizontal padding
/// so "Review" and inline CTAs never touch button borders or clip.
struct HealthV5CompactActionButton: View {
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    enum Emphasis {
        case primary
        case secondary
        case caution
    }

    let title: String
    var emphasis: Emphasis = .secondary
    var minHeight: CGFloat? = nil
    var action: () -> Void

    private var resolvedMinHeight: CGFloat {
        if let minHeight { return minHeight }
        return emphasis == .primary ? 44 : 38
    }

    private var foregroundColor: Color {
        switch emphasis {
        case .primary: HealthV5Colors.onAccent
        case .secondary: HealthV5Colors.text
        case .caution: HealthV5Colors.onCaution
        }
    }

    private var backgroundColor: Color {
        switch emphasis {
        case .primary: HealthV5Colors.accent
        case .secondary: HealthV5Colors.raised
        case .caution: HealthV5Colors.caution
        }
    }

    private var borderColor: Color {
        switch emphasis {
        case .primary: HealthV5Colors.accent
        case .secondary: HealthV5Colors.separator
        case .caution: HealthV5Colors.caution
        }
    }

    var body: some View {
        Button(action: action) {
            Text(title)
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(foregroundColor)
                .multilineTextAlignment(.center)
                .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 1)
                .padding(.horizontal, 14)
                .padding(.vertical, 8)
                .frame(minHeight: resolvedMinHeight)
                .background(backgroundColor, in: Plate(cut: 6))
                .overlay(Plate(cut: 6).stroke(borderColor, lineWidth: 1))
                .fixedSize(horizontal: !dynamicTypeSize.isAccessibilitySize, vertical: true)
        }
        .buttonStyle(.plain)
        .contentShape(Rectangle())
    }
}

/// Non-wrapping effort rating badge (prevents "5/10" from wrapping to "5/1\n0").
struct HealthV5EffortBadge: View {
    let text: String
    var isDefault: Bool = true

    var body: some View {
        Text(text)
            .font(.caption.weight(.semibold).monospacedDigit())
            .foregroundStyle(isDefault ? HealthV5Colors.secondary : HealthV5Colors.accent)
            .lineLimit(1)
            .fixedSize(horizontal: true, vertical: false)
            .padding(.horizontal, 8)
            .padding(.vertical, 4)
            .background(
                RoundedRectangle(cornerRadius: 6, style: .continuous)
                    .fill(isDefault ? HealthV5Colors.raised : HealthV5Colors.accentSubtle)
            )
            .overlay(
                RoundedRectangle(cornerRadius: 6, style: .continuous)
                    .stroke(isDefault ? HealthV5Colors.separator : HealthV5Colors.accentBorder, lineWidth: 1)
            )
    }
}

/// AX3-safe pair layout: horizontal on standard sizes, stacked single-column at AX3
/// or when forceStacked is true (e.g. narrow 393px Polish #3 rows).
struct HealthV5AdaptiveRow<Leading: View, Trailing: View>: View {
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var spacing: CGFloat = 10
    var forceStacked: Bool = false
    @ViewBuilder let leading: Leading
    @ViewBuilder let trailing: Trailing

    init(
        spacing: CGFloat = 10,
        forceStacked: Bool = false,
        @ViewBuilder leading: () -> Leading,
        @ViewBuilder trailing: () -> Trailing
    ) {
        self.spacing = spacing
        self.forceStacked = forceStacked
        self.leading = leading()
        self.trailing = trailing()
    }

    var body: some View {
        if forceStacked || dynamicTypeSize.isAccessibilitySize {
            VStack(alignment: .leading, spacing: spacing) {
                leading
                trailing
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        } else {
            HStack(alignment: .center, spacing: spacing) {
                leading
                Spacer(minLength: 8)
                trailing
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}
