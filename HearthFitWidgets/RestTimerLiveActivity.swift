import ActivityKit
#if canImport(AppIntents)
import AppIntents
#endif
import SwiftUI
import WidgetKit

private let deepLinkURL = URL(string: "hearthfit://active-workout")

/// Blue Steel tokens from design/brand/palettes.json.
private enum BlueSteel {
    struct Palette {
        let canvas: Color
        let surface: Color
        let raised: Color
        let text: Color
        let secondary: Color
        let accent: Color
        let success: Color
        let push: Color
        let pull: Color
        let legs: Color

        func group(_ rawValue: String) -> Color {
            switch rawValue {
            case "Pull": pull
            case "Legs": legs
            case "Core": success
            default: push
            }
        }
    }

    static let light = Palette(
        canvas: Color(hex: 0xF0F4F8),
        surface: Color(hex: 0xFFFFFF),
        raised: Color(hex: 0xE4EDF7),
        text: Color(hex: 0x101925),
        secondary: Color(hex: 0x4E6073),
        accent: Color(hex: 0x0964BB),
        success: Color(hex: 0x0A7156),
        push: Color(hex: 0x0964BB),
        pull: Color(hex: 0x6851B7),
        legs: Color(hex: 0x9E511C)
    )

    static let dark = Palette(
        canvas: Color(hex: 0x0B111B),
        surface: Color(hex: 0x151E2C),
        raised: Color(hex: 0x202D40),
        text: Color(hex: 0xF4F8FF),
        secondary: Color(hex: 0xAAB9CD),
        accent: Color(hex: 0x69CEFF),
        success: Color(hex: 0x72DDB6),
        push: Color(hex: 0x69CEFF),
        pull: Color(hex: 0xBCA6FF),
        legs: Color(hex: 0xFFB47E)
    )

    static func palette(for scheme: ColorScheme) -> Palette {
        scheme == .dark ? dark : light
    }
}

private extension Color {
    init(hex: UInt32) {
        self.init(
            .sRGB,
            red: Double((hex >> 16) & 0xFF) / 255.0,
            green: Double((hex >> 8) & 0xFF) / 255.0,
            blue: Double(hex & 0xFF) / 255.0,
            opacity: 1.0
        )
    }
}

struct RestTimerLiveActivity: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: RestTimerAttributes.self) { context in
            LockScreenBanner(
                sessionID: context.attributes.sessionID,
                state: context.state,
                isStale: context.isStale
            )
            .widgetURL(deepLinkURL)
        } dynamicIsland: { context in
            let state = context.state
            let isStale = context.isStale
            let palette = BlueSteel.dark
            let groupColor = palette.group(state.groupRawValue)
            let interval = safeInterval(start: state.restStartedAt, end: state.restEndsAt)

            return DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    VStack(alignment: .leading, spacing: 2) {
                        HStack(spacing: 4) {
                            RoundedRectangle(cornerRadius: 1.5)
                                .fill(isStale ? palette.success : groupColor)
                                .frame(width: 3, height: 11)
                            Text(isStale ? "REST COMPLETE" : "REST")
                                .font(.caption2.monospaced().weight(.semibold))
                                .tracking(0.6)
                                .foregroundStyle(isStale ? palette.success : palette.secondary)
                        }
                        if isStale {
                            Text("0:00")
                                .font(.title2.weight(.bold).monospacedDigit())
                                .lineLimit(1)
                                .minimumScaleFactor(0.65)
                                .foregroundStyle(palette.success)
                        } else {
                            BoundedCountdownText(
                                interval: interval,
                                font: .title2.weight(.bold),
                                color: palette.accent,
                                alignment: .leading
                            )
                        }
                    }
                    .padding(.leading, 4)
                }
                DynamicIslandExpandedRegion(.trailing) {
                    VStack(alignment: .trailing, spacing: 2) {
                        Text("\(state.completedSets) / \(state.totalSets)")
                            .font(.subheadline.weight(.semibold).monospacedDigit())
                            .foregroundStyle(palette.text)
                        Text("SETS")
                            .font(.caption2.monospaced().weight(.semibold))
                            .tracking(0.6)
                            .foregroundStyle(palette.secondary)
                    }
                    .padding(.trailing, 4)
                }
                DynamicIslandExpandedRegion(.bottom) {
                    VStack(alignment: .leading, spacing: 6) {
                        HStack(spacing: 8) {
                            Text(state.nextExerciseTitle)
                                .font(.subheadline.weight(.semibold))
                                .foregroundStyle(palette.text)
                                .lineLimit(1)
                            Spacer(minLength: 4)
                            Text(state.nextSetLabel)
                                .font(.caption.weight(.medium))
                                .foregroundStyle(palette.secondary)
                                .lineLimit(1)
                        }
                        if let superset = state.supersetRoundLabel {
                            Label(superset, systemImage: "link")
                                .font(.caption2.weight(.semibold))
                                .foregroundStyle(palette.accent)
                                .lineLimit(1)
                        }
                        if isStale {
                            ProgressView(value: 1.0)
                                .progressViewStyle(.linear)
                                .tint(palette.success)
                        } else {
                            ProgressView(timerInterval: interval, countsDown: true) {
                                EmptyView()
                            } currentValueLabel: {
                                EmptyView()
                            }
                            .progressViewStyle(.linear)
                            .tint(groupColor)
                        }
                        RestTimerControlRow(
                            sessionID: context.attributes.sessionID.uuidString,
                            restToken: state.restToken,
                            isStale: isStale,
                            palette: palette,
                            compact: true
                        )
                    }
                    .padding(.horizontal, 4)
                    .padding(.top, 2)
                }
            } compactLeading: {
                Image(systemName: isStale ? "checkmark.circle.fill" : "timer")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(isStale ? palette.success : palette.accent)
                    .accessibilityLabel(isStale ? "Rest complete" : "Rest timer")
            } compactTrailing: {
                if isStale {
                    Text("0:00")
                        .font(.caption.weight(.bold).monospacedDigit())
                        .lineLimit(1)
                        .minimumScaleFactor(0.65)
                        .foregroundStyle(palette.success)
                        .padding(.horizontal, 1)
                } else {
                    BoundedCountdownText(
                        interval: interval,
                        font: .caption.weight(.bold),
                        color: palette.accent,
                        alignment: .center
                    )
                    .padding(.horizontal, 1)
                }
            } minimal: {
                Image(systemName: isStale ? "checkmark" : "timer")
                    .font(.caption2.weight(.bold))
                    .foregroundStyle(isStale ? palette.success : palette.accent)
                    .accessibilityLabel(isStale ? "Rest complete" : "Rest timer")
            }
            .widgetURL(deepLinkURL)
            .keylineTint(isStale ? palette.success : palette.accent)
        }
    }
}

private struct RestTimerControlRow: View {
    let sessionID: String
    let restToken: String
    let isStale: Bool
    let palette: BlueSteel.Palette
    let compact: Bool

    var body: some View {
        #if canImport(AppIntents)
        // A suspended app may leave a stale activity on screen until it
        // resumes. Tapping the activity returns to the next set.
        if !isStale {
            HStack(spacing: compact ? 6 : 8) {
                Button(intent: AdjustRestTimerIntent(seconds: -15, sessionID: sessionID, restToken: restToken)) {
                    pillLabel("-15s")
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Subtract 15 seconds")
                Button(intent: AdjustRestTimerIntent(seconds: 15, sessionID: sessionID, restToken: restToken)) {
                    pillLabel("+15s")
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Add 15 seconds")
                Button(intent: SkipRestTimerIntent(sessionID: sessionID, restToken: restToken)) {
                    pillLabel("Skip")
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Skip rest")
            }
        }
        #endif
    }

    private func pillLabel(_ title: String) -> some View {
        Text(title)
            .font(.caption.weight(.semibold).monospacedDigit())
            .foregroundStyle(palette.accent)
            .lineLimit(1)
            .frame(maxWidth: .infinity)
            .padding(.vertical, compact ? 5 : 7)
            .padding(.horizontal, compact ? 8 : 10)
            .background(palette.raised, in: Capsule())
    }
}

private struct LockScreenBanner: View {
    @Environment(\.colorScheme) private var colorScheme
    let sessionID: UUID
    let state: RestTimerAttributes.ContentState
    let isStale: Bool

    var body: some View {
        let palette = BlueSteel.palette(for: colorScheme)
        let groupColor = palette.group(state.groupRawValue)
        let interval = safeInterval(start: state.restStartedAt, end: state.restEndsAt)

        HStack(spacing: 12) {
            RoundedRectangle(cornerRadius: 2)
                .fill(isStale ? palette.success : groupColor)
                .frame(width: 4)
                .padding(.vertical, 2)
                .accessibilityHidden(true)

            VStack(alignment: .leading, spacing: 6) {
                HStack(alignment: .firstTextBaseline, spacing: 10) {
                    VStack(alignment: .leading, spacing: 1) {
                        Text(isStale ? "REST COMPLETE" : "REST")
                            .font(.caption2.monospaced().weight(.semibold))
                            .tracking(0.65)
                            .foregroundStyle(isStale ? palette.success : palette.secondary)
                        if isStale {
                            Text("0:00")
                                .font(.title2.weight(.bold).monospacedDigit())
                                .lineLimit(1)
                                .minimumScaleFactor(0.65)
                                .foregroundStyle(palette.success)
                        } else {
                            BoundedCountdownText(
                                interval: interval,
                                font: .title2.weight(.bold),
                                color: palette.accent,
                                alignment: .leading
                            )
                        }
                    }

                    Spacer(minLength: 8)

                    VStack(alignment: .trailing, spacing: 1) {
                        Text("\(state.completedSets) / \(state.totalSets)")
                            .font(.subheadline.weight(.semibold).monospacedDigit())
                            .foregroundStyle(palette.text)
                        Text("SETS")
                            .font(.caption2.monospaced().weight(.semibold))
                            .tracking(0.65)
                            .foregroundStyle(palette.secondary)
                    }
                }

                if isStale {
                    ProgressView(value: 1.0)
                        .progressViewStyle(.linear)
                        .tint(palette.success)
                } else {
                    ProgressView(timerInterval: interval, countsDown: true) {
                        EmptyView()
                    } currentValueLabel: {
                        EmptyView()
                    }
                    .progressViewStyle(.linear)
                    .tint(groupColor)
                }

                HStack(alignment: .firstTextBaseline, spacing: 8) {
                    Text(state.nextExerciseTitle)
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(palette.text)
                        .lineLimit(1)
                    Spacer(minLength: 4)
                    Text(state.nextSetLabel)
                        .font(.caption.weight(.medium))
                        .foregroundStyle(palette.secondary)
                        .lineLimit(1)
                }

                if let superset = state.supersetRoundLabel {
                    Label(superset, systemImage: "link")
                        .font(.caption2.weight(.semibold))
                        .foregroundStyle(palette.accent)
                        .lineLimit(1)
                }

                RestTimerControlRow(
                    sessionID: sessionID.uuidString,
                    restToken: state.restToken,
                    isStale: isStale,
                    palette: palette,
                    compact: false
                )
                .padding(.top, 2)
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 12)
        .activityBackgroundTint(palette.surface)
        .activitySystemActionForegroundColor(palette.accent)
    }
}

private struct BoundedCountdownText: View {
    let interval: ClosedRange<Date>
    let font: Font
    let color: Color
    let alignment: Alignment

    private var sizingTemplate: String {
        let duration = max(0, interval.upperBound.timeIntervalSince(interval.lowerBound))
        if duration >= 3600 { return "0:00:00" }
        if duration >= 600 { return "00:00" }
        return "0:00"
    }

    var body: some View {
        Text(sizingTemplate)
            .font(font)
            .monospacedDigit()
            .lineLimit(1)
            .minimumScaleFactor(0.65)
            .hidden()
            .overlay(alignment: alignment) {
                Text(timerInterval: interval, countsDown: true)
                    .font(font)
                    .monospacedDigit()
                    .contentTransition(.numericText(countsDown: true))
                    .foregroundStyle(color)
                    .lineLimit(1)
                    .minimumScaleFactor(0.65)
                    .multilineTextAlignment(alignment == .leading ? .leading : .center)
            }
    }
}

private func safeInterval(start: Date, end: Date) -> ClosedRange<Date> {
    start...max(start, end)
}
