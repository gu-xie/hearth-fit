import SwiftUI
import UIKit

/// Blue Steel + Horizon Vernier semantic tokens for Hearth Fit Health v2.
/// Preserves shipped `Brand` colors verbatim and extends with WCAG AA verified
/// Dark & Light pairings for Horizon Band, Sleep stages, Strength-Aware Strain,
/// and strict SDNN vs RMSSD vitals separation.
enum HealthTheme {
    private static func dynamic(dark: UInt32, light: UInt32, darkAlpha: CGFloat = 1, lightAlpha: CGFloat = 1) -> Color {
        Color(uiColor: UIColor { traits in
            let hex = traits.userInterfaceStyle == .dark ? dark : light
            let alpha = traits.userInterfaceStyle == .dark ? darkAlpha : lightAlpha
            let r = CGFloat((hex >> 16) & 0xFF) / 255
            let g = CGFloat((hex >> 8) & 0xFF) / 255
            let b = CGFloat(hex & 0xFF) / 255
            return UIColor(red: r, green: g, blue: b, alpha: alpha)
        })
    }

    // MARK: - Horizon Band / Telemetry Vernier

    static let horizonTrack = dynamic(dark: 0x1B2738, light: 0xE4EDF7)
    static let horizonTrackBorder = dynamic(dark: 0x2C3D54, light: 0xC4D4E5)
    static let horizonIQRFill = dynamic(dark: 0x69CEFF, light: 0x0964BB, darkAlpha: 0.17, lightAlpha: 0.14)
    static let horizonIQRBorder = dynamic(dark: 0x69CEFF, light: 0x0964BB, darkAlpha: 0.42, lightAlpha: 0.36)
    static let horizonTick = dynamic(dark: 0x445974, light: 0xAFC1D4)
    static let horizonTickMajor = dynamic(dark: 0x687F9C, light: 0x7B91A8)
    static let horizonMedian = dynamic(dark: 0xF4F8FF, light: 0x101925)
    static let horizonCursorRing = dynamic(dark: 0x0B111B, light: 0xFFFFFF)

    // MARK: - Sleep Stages

    static let sleepDeep = dynamic(dark: 0x5B8EF4, light: 0x1D4ED8)
    static let sleepCore = dynamic(dark: 0x69CEFF, light: 0x0964BB)
    static let sleepREM = dynamic(dark: 0xBCA6FF, light: 0x6851B7)
    static let sleepAwake = dynamic(dark: 0xFFB47E, light: 0x9E511C)

    // MARK: - Strength-Aware Strain

    static let strainStrength = dynamic(dark: 0x69CEFF, light: 0x0964BB)
    static let strainCardio = dynamic(dark: 0xBCA6FF, light: 0x6851B7)
    static let strainSteps = dynamic(dark: 0x72DDB6, light: 0x0A7156)
    static let strainBaseline = dynamic(dark: 0xF4F8FF, light: 0x101925)
    static let strainTrack = dynamic(dark: 0x1E2C3E, light: 0xDCE6F1)

    // MARK: - Vitals & Trend Bands

    static let hrvSDNN = dynamic(dark: 0x72DDB6, light: 0x0A7156)
    static let hrvRMSSD = dynamic(dark: 0x69CEFF, light: 0x0964BB)
    static let rhr = dynamic(dark: 0xBCA6FF, light: 0x6851B7)
    static let vitalsBandFill = dynamic(dark: 0x69CEFF, light: 0x0964BB, darkAlpha: 0.12, lightAlpha: 0.10)
    static let vitalsBandStroke = dynamic(dark: 0x69CEFF, light: 0x0964BB, darkAlpha: 0.28, lightAlpha: 0.26)

    // MARK: - Tonal Surfaces & Hairline Borders

    static let accentSubtle = dynamic(dark: 0x69CEFF, light: 0x0964BB, darkAlpha: 0.12, lightAlpha: 0.09)
    static let accentBorder = dynamic(dark: 0x69CEFF, light: 0x0964BB, darkAlpha: 0.32, lightAlpha: 0.28)
    static let successSubtle = dynamic(dark: 0x72DDB6, light: 0x0A7156, darkAlpha: 0.12, lightAlpha: 0.09)
    static let successBorder = dynamic(dark: 0x72DDB6, light: 0x0A7156, darkAlpha: 0.30, lightAlpha: 0.26)
    static let cautionSubtle = dynamic(dark: 0xF6C567, light: 0x87520B, darkAlpha: 0.12, lightAlpha: 0.09)
    static let cautionBorder = dynamic(dark: 0xF6C567, light: 0x87520B, darkAlpha: 0.34, lightAlpha: 0.28)
    static let dangerSubtle = dynamic(dark: 0xFF92A1, light: 0xAF2E42, darkAlpha: 0.12, lightAlpha: 0.09)
    static let dangerBorder = dynamic(dark: 0xFF92A1, light: 0xAF2E42, darkAlpha: 0.32, lightAlpha: 0.26)
    static let neutralSubtle = dynamic(dark: 0x758AA3, light: 0x63768B, darkAlpha: 0.14, lightAlpha: 0.11)
    static let neutralBorder = dynamic(dark: 0x758AA3, light: 0x63768B, darkAlpha: 0.30, lightAlpha: 0.28)

    static let cautionOnButton = Color(red: 0.08, green: 0.06, blue: 0.03)
    static let tabBarBackground = Brand.canvas
    static let tabBar = Brand.canvas

    // MARK: - Layout & Motion (<200ms strict cap)

    enum Pane {
        static let breakpoint: CGFloat = 720
        static let maximum: CGFloat = 1180
        static let leadingFraction: CGFloat = 0.45
        static let dividerWidth: CGFloat = 0.7
        static let tabBarMinHeight: CGFloat = 54
    }

    static let bottomClearance: CGFloat = 24
    static let microDuration: Double = 0.12
    static let transitionDuration: Double = 0.18

    enum Motion {
        static let micro: Animation = .timingCurve(0.2, 0, 0, 1, duration: HealthTheme.microDuration)
        static let transition: Animation = .timingCurve(0.2, 0, 0, 1, duration: HealthTheme.transitionDuration)
    }

    static func microAnimation(reduceMotion: Bool) -> Animation? {
        reduceMotion ? nil : .timingCurve(0.2, 0, 0, 1, duration: microDuration)
    }

    static func transitionAnimation(reduceMotion: Bool) -> Animation? {
        reduceMotion ? nil : .timingCurve(0.2, 0, 0, 1, duration: transitionDuration)
    }

    static func readinessColor(for tone: HealthDashboard.ReadinessTone) -> Color {
        switch tone {
        case .high: Brand.success
        case .moderate: Brand.accent
        case .low: Brand.caution
        case .unavailable: Brand.control
        }
    }

    static func readinessSurface(for tone: HealthDashboard.ReadinessTone) -> Color {
        switch tone {
        case .high: successSubtle
        case .moderate: accentSubtle
        case .low: cautionSubtle
        case .unavailable: neutralSubtle
        }
    }

    static func readinessBorder(for tone: HealthDashboard.ReadinessTone) -> Color {
        switch tone {
        case .high: successBorder
        case .moderate: accentBorder
        case .low: cautionBorder
        case .unavailable: neutralBorder
        }
    }
}

enum HealthTone: Equatable, Sendable {
    case neutral
    case accent
    case success
    case caution
    case danger

    var foreground: Color {
        switch self {
        case .neutral: Brand.secondary
        case .accent: Brand.accent
        case .success: Brand.success
        case .caution: Brand.caution
        case .danger: Brand.danger
        }
    }

    var surface: Color {
        switch self {
        case .neutral: HealthTheme.neutralSubtle
        case .accent: HealthTheme.accentSubtle
        case .success: HealthTheme.successSubtle
        case .caution: HealthTheme.cautionSubtle
        case .danger: HealthTheme.dangerSubtle
        }
    }

    var border: Color {
        switch self {
        case .neutral: Brand.separator
        case .accent: HealthTheme.accentBorder
        case .success: HealthTheme.successBorder
        case .caution: HealthTheme.cautionBorder
        case .danger: HealthTheme.dangerBorder
        }
    }

    init(readiness tone: HealthDashboard.ReadinessTone) {
        switch tone {
        case .high: self = .success
        case .moderate: self = .accent
        case .low: self = .caution
        case .unavailable: self = .neutral
        }
    }
}

/// Architectural chamfered plate with crisp 1pt hairline border matching `.plate`.
struct HealthPlate<Content: View>: View {
    var cut: CGFloat = 8
    var tone: HealthTone = .neutral
    var selected: Bool = false
    var padding: CGFloat = 14
    @ViewBuilder let content: Content

    var body: some View {
        content
            .padding(padding)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(Brand.surface, in: Plate(cut: cut))
            .overlay {
                Plate(cut: cut)
                    .stroke(selected ? Brand.accent : tone.border, lineWidth: selected ? 1.5 : 1)
            }
    }
}

/// Rounded surface card matching `.card` in Health v2.
struct HealthCard<Content: View>: View {
    var selected: Bool = false
    var tone: HealthTone = .neutral
    var padding: CGFloat = 14
    @ViewBuilder let content: Content

    private var strokeColor: Color {
        if selected { return Brand.accent }
        return tone.border
    }

    var body: some View {
        content
            .padding(padding)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(Brand.surface, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
            .overlay {
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .stroke(strokeColor, lineWidth: selected ? 1.5 : 1)
            }
    }
}

struct HealthChip: View {
    let text: String
    var tone: HealthTone = .neutral
    var compact: Bool = false
    var allowTruncation: Bool = false

    var body: some View {
        let chip = Text(text)
            .font((compact ? Font.system(size: 10, weight: .semibold, design: .monospaced) : Font.caption2.monospaced().weight(.semibold)))
            .lineLimit(1)
            .truncationMode(.tail)
            .foregroundStyle(tone.foreground)
            .padding(.horizontal, compact ? 7 : 8)
            .padding(.vertical, compact ? 3 : 4)
            .background(tone.surface, in: RoundedRectangle(cornerRadius: 4, style: .continuous))
            .overlay {
                RoundedRectangle(cornerRadius: 4, style: .continuous)
                    .stroke(tone == .neutral ? HealthTheme.neutralBorder : tone.border, lineWidth: 1)
            }
        if allowTruncation {
            chip
        } else {
            chip.fixedSize(horizontal: true, vertical: false)
        }
    }
}

struct HealthWhyPill: View {
    let action: () -> Void
    var identifier: String? = nil

    var body: some View {
        Button(action: action) {
            Text("WHY?")
                .font(.system(size: 10, weight: .semibold, design: .monospaced))
                .tracking(0.4)
                .foregroundStyle(Brand.secondary)
                .padding(.horizontal, 8)
                .frame(minHeight: 24)
                .background(Brand.raised, in: Plate(cut: 5))
                .overlay {
                    Plate(cut: 5).stroke(Brand.separator, lineWidth: 1)
                }
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Why this value")
        .modifier(OptionalAccessibilityIdentifier(identifier: identifier))
    }
}

struct HealthPlateButtonStyle: ButtonStyle {
    enum Variant {
        case accent
        case caution
        case secondary
    }

    var variant: Variant = .accent
    var cut: CGFloat = 7
    var compact: Bool = false

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.subheadline.weight(.semibold))
            .padding(.horizontal, compact ? 11 : 14)
            .frame(minHeight: compact ? 34 : 40)
            .foregroundStyle(foregroundColor)
            .background(backgroundColor, in: Plate(cut: cut))
            .overlay {
                if variant == .secondary {
                    Plate(cut: cut).stroke(Brand.separator, lineWidth: 1)
                }
            }
            .contentShape(Rectangle())
            .opacity(configuration.isPressed ? 0.85 : 1)
    }

    private var backgroundColor: Color {
        switch variant {
        case .accent: Brand.accent
        case .caution: Brand.caution
        case .secondary: Brand.raised
        }
    }

    private var foregroundColor: Color {
        switch variant {
        case .accent: Brand.onAccent
        case .caution: HealthTheme.cautionOnButton
        case .secondary: Brand.text
        }
    }
}

struct HealthLegendDot: View {
    let color: Color

    var body: some View {
        RoundedRectangle(cornerRadius: 2, style: .continuous)
            .fill(color)
            .frame(width: 7, height: 7)
            .accessibilityHidden(true)
    }
}

struct HealthSleepStageBar: View {
    let stages: HealthDashboard.SleepStages
    var height: CGFloat = 10

    var body: some View {
        GeometryReader { geo in
            let gap: CGFloat = 2
            let available = max(0, geo.size.width - gap * 3)
            HStack(spacing: gap) {
                Rectangle()
                    .fill(HealthTheme.sleepDeep)
                    .frame(width: max(2, available * stages.deepFraction))
                Rectangle()
                    .fill(HealthTheme.sleepCore)
                    .frame(width: max(2, available * stages.coreFraction))
                Rectangle()
                    .fill(HealthTheme.sleepREM)
                    .frame(width: max(2, available * stages.remFraction))
                Rectangle()
                    .fill(HealthTheme.sleepAwake)
                    .frame(width: max(2, available * stages.awakeFraction))
            }
            .clipShape(RoundedRectangle(cornerRadius: 3, style: .continuous))
        }
        .frame(height: height)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Sleep stages: Deep \(stages.deepText), Core \(stages.coreText), REM \(stages.remText), Awake \(stages.awakeText)")
    }
}

struct HealthStrainSegmentedBar: View {
    let strength: Double
    let cardio: Double
    let steps: Double
    let average7d: Double?
    let available: Bool

    var body: some View {
        let total = strength + cardio + steps
        let scaleMax = max(115.0, total * 1.15, (average7d ?? 0) * 1.2)
        let avgFraction = average7d.map { min(0.95, max(0.05, $0 / scaleMax)) }

        VStack(alignment: .leading, spacing: 0) {
            GeometryReader { geo in
                let width = max(1, geo.size.width)
                let barTop: CGFloat = avgFraction != nil ? 16 : 2
                let barHeight: CGFloat = 12
                let strW = available && strength > 0 ? max(3, width * (strength / scaleMax)) : 0
                let carW = available && cardio > 0 ? max(3, width * (cardio / scaleMax)) : 0
                let stpW = available && steps > 0 ? max(3, width * (steps / scaleMax)) : 0

                ZStack(alignment: .topLeading) {
                    if let avgFraction, let average7d {
                        let markerX = width * avgFraction
                        Text(String(format: "7d avg %.1f", average7d))
                            .font(.system(size: 10, weight: .semibold, design: .monospaced))
                            .monospacedDigit()
                            .foregroundStyle(Brand.secondary)
                            .position(x: min(max(44, markerX), width - 44), y: 6)
                    }

                    HStack(spacing: 2) {
                        if strW > 0 {
                            Rectangle()
                                .fill(HealthTheme.strainStrength)
                                .frame(width: strW)
                        }
                        if carW > 0 {
                            Rectangle()
                                .fill(HealthTheme.strainCardio)
                                .frame(width: carW)
                        }
                        if stpW > 0 {
                            Rectangle()
                                .fill(HealthTheme.strainSteps)
                                .frame(width: stpW)
                        }
                        Spacer(minLength: 0)
                    }
                    .frame(width: width, height: barHeight)
                    .background(HealthTheme.strainTrack)
                    .clipShape(Plate(cut: 5))
                    .offset(y: barTop)

                    if let avgFraction {
                        let markerX = width * avgFraction
                        Rectangle()
                            .fill(HealthTheme.strainBaseline)
                            .frame(width: 2, height: barHeight + 8)
                            .offset(x: markerX - 1, y: barTop - 4)
                    }
                }
            }
            .frame(height: avgFraction != nil ? 34 : 18)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(
            available
                ? String(format: "Daily strain %.1f: Strength %.1f, Cardio %.1f, Steps %.1f", total, strength, cardio, steps)
                : "No daily strain data"
        )
    }
}

struct HealthDetailHeader: View {
    let title: String
    let subtitle: String
    let wide: Bool
    var whyTopic: HealthDashboard.WhyTopic? = nil
    var onOpenWhy: ((HealthDashboard.WhyTopic) -> Void)? = nil

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(alignment: .center, spacing: 10) {
                if wide {
                    HealthChip(text: "Inspector", tone: .accent, compact: true)
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text(title)
                        .font(.headline)
                        .foregroundStyle(Brand.text)
                        .modifier(OptionalAccessibilityIdentifier(identifier: wide ? "health.inspector" : nil))
                    if !subtitle.isEmpty {
                        Text(subtitle)
                            .font(.caption)
                            .foregroundStyle(Brand.secondary)
                    }
                }
                Spacer(minLength: 8)
                if let whyTopic, let onOpenWhy {
                    HealthWhyPill(
                        action: { onOpenWhy(whyTopic) },
                        identifier: wide ? "health.inspector.why.\(whyTopic.rawValue)" : "health.why.\(whyTopic.rawValue)"
                    )
                }
            }
            Rule()
        }
    }
}

struct HealthToastBar: View {
    let text: String
    var onUndo: (() -> Void)? = nil
    var onDismiss: (() -> Void)? = nil

    var body: some View {
        HStack(spacing: 10) {
            Text(text)
                .font(.footnote.weight(.medium))
                .foregroundStyle(Brand.text)
                .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 8)
            if let onUndo {
                Button("Undo", action: onUndo)
                    .font(.footnote.weight(.semibold))
                    .foregroundStyle(Brand.accent)
                    .accessibilityIdentifier("health.toast.undo")
            } else if let onDismiss {
                Button("OK", action: onDismiss)
                    .font(.footnote.weight(.semibold))
                    .foregroundStyle(Brand.accent)
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 10)
        .background(Brand.raised, in: Plate(cut: 7))
        .overlay {
            Plate(cut: 7).stroke(HealthTheme.accentBorder, lineWidth: 1)
        }
        .shadow(color: .black.opacity(0.28), radius: 10, y: 4)
        .accessibilityIdentifier("health.toast")
    }
}

private struct OptionalAccessibilityIdentifier: ViewModifier {
    let identifier: String?

    func body(content: Content) -> some View {
        if let identifier {
            content.accessibilityIdentifier(identifier)
        } else {
            content
        }
    }
}
