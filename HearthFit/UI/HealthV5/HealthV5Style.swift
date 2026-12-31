import SwiftUI
#if canImport(UIKit)
import UIKit
#endif

/// Blue Steel Dark (default) and Blue Steel Light adaptive tokens matching
/// Health v5 tokens.json / tokens.css (WCAG 2.1 AA verified pairings).
enum HealthV5Colors {
    private static func adaptive(dark: UInt32, darkAlpha: CGFloat = 1, light: UInt32, lightAlpha: CGFloat = 1) -> Color {
        #if canImport(UIKit)
        Color(uiColor: UIColor { traits in
            let hex = traits.userInterfaceStyle == .light ? light : dark
            let alpha = traits.userInterfaceStyle == .light ? lightAlpha : darkAlpha
            return UIColor(
                red: CGFloat((hex >> 16) & 0xFF) / 255.0,
                green: CGFloat((hex >> 8) & 0xFF) / 255.0,
                blue: CGFloat(hex & 0xFF) / 255.0,
                alpha: alpha
            )
        })
        #else
        Color(
            red: Double((dark >> 16) & 0xFF) / 255.0,
            green: Double((dark >> 8) & 0xFF) / 255.0,
            blue: Double(dark & 0xFF) / 255.0,
            opacity: Double(darkAlpha)
        )
        #endif
    }

    // MARK: - Brand Core
    static let canvas = adaptive(dark: 0x0B111B, light: 0xF0F4F8)
    static let surface = adaptive(dark: 0x151E2C, light: 0xFFFFFF)
    static let raised = adaptive(dark: 0x202D40, light: 0xE4EDF7)
    static let text = adaptive(dark: 0xF4F8FF, light: 0x101925)
    static let secondary = adaptive(dark: 0xAAB9CD, light: 0x4E6073)
    static let separator = adaptive(dark: 0x304055, light: 0xD1DCE7)
    static let control = adaptive(dark: 0x758AA3, light: 0x63768B)
    static let accent = adaptive(dark: 0x69CEFF, light: 0x0964BB)
    static let onAccent = adaptive(dark: 0x071828, light: 0xFFFFFF)
    static let success = adaptive(dark: 0x72DDB6, light: 0x0A7156)
    static let caution = adaptive(dark: 0xF6C567, light: 0x87520B)
    static let danger = adaptive(dark: 0xFF92A1, light: 0xAF2E42)
    static let push = adaptive(dark: 0x69CEFF, light: 0x0964BB)
    static let pull = adaptive(dark: 0xBCA6FF, light: 0x6851B7)
    static let legs = adaptive(dark: 0xFFB47E, light: 0x9E511C)

    // MARK: - Subtle Surfaces & Borders
    static let surfaceHover = adaptive(dark: 0x1B2738, light: 0xF7FAFD)
    static let raisedHover = adaptive(dark: 0x28374E, light: 0xD8E5F3)
    static let accentSubtle = adaptive(dark: 0x69CEFF, darkAlpha: 0.12, light: 0x0964BB, lightAlpha: 0.09)
    static let accentBorder = adaptive(dark: 0x69CEFF, darkAlpha: 0.32, light: 0x0964BB, lightAlpha: 0.28)
    static let successSubtle = adaptive(dark: 0x72DDB6, darkAlpha: 0.12, light: 0x0A7156, lightAlpha: 0.09)
    static let successBorder = adaptive(dark: 0x72DDB6, darkAlpha: 0.30, light: 0x0A7156, lightAlpha: 0.26)
    static let cautionSubtle = adaptive(dark: 0xF6C567, darkAlpha: 0.12, light: 0x87520B, lightAlpha: 0.09)
    static let cautionBorder = adaptive(dark: 0xF6C567, darkAlpha: 0.34, light: 0x87520B, lightAlpha: 0.28)
    static let dangerSubtle = adaptive(dark: 0xFF92A1, darkAlpha: 0.12, light: 0xAF2E42, lightAlpha: 0.09)
    static let dangerBorder = adaptive(dark: 0xFF92A1, darkAlpha: 0.32, light: 0xAF2E42, lightAlpha: 0.26)
    static let neutralSubtle = adaptive(dark: 0x758AA3, darkAlpha: 0.14, light: 0x63768B, lightAlpha: 0.11)
    static let neutralBorder = adaptive(dark: 0x758AA3, darkAlpha: 0.30, light: 0x63768B, lightAlpha: 0.28)

    // MARK: - Day Rail Spine & Moment Atmosphere
    static let rail = adaptive(dark: 0x2C3E56, light: 0xC5D3E2)
    static let node = adaptive(dark: 0x69CEFF, light: 0x0964BB)
    static let nodeMuted = adaptive(dark: 0x5C728E, light: 0x7C90A6)
    static let now = adaptive(dark: 0x69CEFF, light: 0x0964BB)
    static let nowLine = adaptive(dark: 0x69CEFF, darkAlpha: 0.42, light: 0x0964BB, lightAlpha: 0.36)
    static let nowHalo = adaptive(dark: 0x69CEFF, darkAlpha: 0.16, light: 0x0964BB, lightAlpha: 0.14)
    static let bedtimeTokenBg = adaptive(dark: 0xBCA6FF, darkAlpha: 0.14, light: 0x6851B7, lightAlpha: 0.10)
    static let bedtimeTokenBorder = adaptive(dark: 0xBCA6FF, darkAlpha: 0.42, light: 0x6851B7, lightAlpha: 0.34)
    static let bedtimeTokenFg = adaptive(dark: 0xD7C8FF, light: 0x543D9E)
    static let morningTint = adaptive(dark: 0x69CEFF, darkAlpha: 0.08, light: 0x0964BB, lightAlpha: 0.07)
    static let morningWarm = adaptive(dark: 0xF6C567, darkAlpha: 0.08, light: 0x87520B, lightAlpha: 0.07)
    static let eveningTint = adaptive(dark: 0xBCA6FF, darkAlpha: 0.10, light: 0x6851B7, lightAlpha: 0.08)

    // MARK: - Readiness Scale (Zero Circular Rings)
    static let scaleTrack = adaptive(dark: 0x1B2738, light: 0xE4EDF7)
    static let scaleTrackBorder = adaptive(dark: 0x2C3D54, light: 0xC4D4E5)
    static let usualRangeFill = adaptive(dark: 0x69CEFF, darkAlpha: 0.17, light: 0x0964BB, lightAlpha: 0.14)
    static let usualRangeBorder = adaptive(dark: 0x69CEFF, darkAlpha: 0.42, light: 0x0964BB, lightAlpha: 0.36)
    static let scaleTick = adaptive(dark: 0x445974, light: 0xAFC1D4)
    static let scaleTickMajor = adaptive(dark: 0x687F9C, light: 0x7B91A8)
    static let usualMidpoint = adaptive(dark: 0xF4F8FF, light: 0x101925)
    static let cursorGlow = adaptive(dark: 0x69CEFF, darkAlpha: 0.24, light: 0x0964BB, lightAlpha: 0.18)
    static let cursorRing = adaptive(dark: 0x0B111B, light: 0xFFFFFF)

    // MARK: - Sleep Stages
    static let sleepDeep = adaptive(dark: 0x5B8EF4, light: 0x1D4ED8)
    static let sleepRem = adaptive(dark: 0xBCA6FF, light: 0x6851B7)
    static let sleepCore = adaptive(dark: 0x69CEFF, light: 0x0964BB)
    static let sleepAwake = adaptive(dark: 0xFFB47E, light: 0x9E511C)

    // MARK: - Readiness Bands
    static let readinessHigh = adaptive(dark: 0x72DDB6, light: 0x0A7156)
    static let readinessHighSurface = adaptive(dark: 0x72DDB6, darkAlpha: 0.12, light: 0x0A7156, lightAlpha: 0.09)
    static let readinessHighBorder = adaptive(dark: 0x72DDB6, darkAlpha: 0.30, light: 0x0A7156, lightAlpha: 0.26)

    static let readinessModerate = adaptive(dark: 0x69CEFF, light: 0x0964BB)
    static let readinessModerateSurface = adaptive(dark: 0x69CEFF, darkAlpha: 0.12, light: 0x0964BB, lightAlpha: 0.09)
    static let readinessModerateBorder = adaptive(dark: 0x69CEFF, darkAlpha: 0.32, light: 0x0964BB, lightAlpha: 0.26)

    static let readinessLow = adaptive(dark: 0xF6C567, light: 0x87520B)
    static let readinessLowSurface = adaptive(dark: 0xF6C567, darkAlpha: 0.12, light: 0x87520B, lightAlpha: 0.09)
    static let readinessLowBorder = adaptive(dark: 0xF6C567, darkAlpha: 0.34, light: 0x87520B, lightAlpha: 0.28)

    static let readinessUnavailable = adaptive(dark: 0x758AA3, light: 0x63768B)
    static let readinessUnavailableSurface = adaptive(dark: 0x758AA3, darkAlpha: 0.14, light: 0x63768B, lightAlpha: 0.11)
    static let readinessUnavailableBorder = adaptive(dark: 0x758AA3, darkAlpha: 0.30, light: 0x63768B, lightAlpha: 0.28)

    // MARK: - Daily Activity Load
    static let loadLifting = adaptive(dark: 0x69CEFF, light: 0x0964BB)
    static let loadCardio = adaptive(dark: 0xBCA6FF, light: 0x6851B7)
    static let loadSteps = adaptive(dark: 0x72DDB6, light: 0x0A7156)
    static let loadTotal = adaptive(dark: 0x69CEFF, light: 0x0964BB)
    static let loadAverageMarker = adaptive(dark: 0xF4F8FF, light: 0x101925)
    static let loadTrack = adaptive(dark: 0x1E2C3E, light: 0xDCE6F1)

    // MARK: - Heart & Vitals
    static let hrvSDNN = adaptive(dark: 0x72DDB6, light: 0x0A7156)
    static let hrvRMSSD = adaptive(dark: 0x69CEFF, light: 0x0964BB)
    static let rhrPulse = adaptive(dark: 0xBCA6FF, light: 0x6851B7)
    static let heartBand = adaptive(dark: 0x69CEFF, darkAlpha: 0.12, light: 0x0964BB, lightAlpha: 0.10)
    static let heartBandStroke = adaptive(dark: 0x69CEFF, darkAlpha: 0.28, light: 0x0964BB, lightAlpha: 0.26)

    // MARK: - First Week & Travel
    static let nightFilled = adaptive(dark: 0x69CEFF, light: 0x0964BB)
    static let nightEmpty = adaptive(dark: 0x1B2738, light: 0xE4EDF7)
    static let nightEmptyBorder = adaptive(dark: 0x3A4E68, light: 0x9CB2C9)
    static let travelBg = adaptive(dark: 0x69CEFF, darkAlpha: 0.12, light: 0x0964BB, lightAlpha: 0.09)
    static let travelBorder = adaptive(dark: 0x69CEFF, darkAlpha: 0.36, light: 0x0964BB, lightAlpha: 0.30)

    // MARK: - Opaque Chrome
    static let tabBarBg = adaptive(dark: 0x0B111B, light: 0xF0F4F8)

    static func foreground(for band: HealthV5ReadinessBand) -> Color {
        switch band {
        case .high: readinessHigh
        case .steady: readinessModerate
        case .lower: readinessLow
        case .building, .noScore: secondary
        }
    }

    static func surface(for band: HealthV5ReadinessBand) -> Color {
        switch band {
        case .high: readinessHighSurface
        case .steady: readinessModerateSurface
        case .lower: readinessLowSurface
        case .building, .noScore: readinessUnavailableSurface
        }
    }

    static func border(for band: HealthV5ReadinessBand) -> Color {
        switch band {
        case .high: readinessHighBorder
        case .steady: readinessModerateBorder
        case .lower: readinessLowBorder
        case .building, .noScore: readinessUnavailableBorder
        }
    }

    static func markerAccent(for band: HealthV5ReadinessBand) -> Color {
        switch band {
        case .high: readinessHigh
        case .steady: readinessModerate
        case .lower: readinessLow
        case .building, .noScore: readinessUnavailable
        }
    }
}

enum HealthV5Layout {
    static let bottomClearanceMin: CGFloat = 16
    static let bottomClearanceTarget: CGFloat = 20
    static let duoBreakpoint: CGFloat = 720
    static let duoMaxWidth: CGFloat = 1180
    static let duoLeadingFraction: CGFloat = 0.45
    static let duoDividerWidth: CGFloat = 0.7
    static let narrowPhoneBreakpoint: CGFloat = 430
}

enum HealthV5Motion {
    static let microDuration: Double = 0.12
    static let transitionDuration: Double = 0.18
    static let maxDuration: Double = 0.195

    static func animation(reduceMotion: Bool, duration: Double = transitionDuration) -> Animation? {
        guard !reduceMotion else { return nil }
        let clamped = min(max(duration, 0.01), maxDuration)
        return .timingCurve(0.2, 0, 0, 1, duration: clamped)
    }
}

/// Color-blind-safe readiness badge pairing shape + text + WCAG AA contrast.
struct HealthV5ReadinessBadge: View {
    let band: HealthV5ReadinessBand

    var body: some View {
        HStack(spacing: 4) {
            Text(band.badgeGlyph)
                .accessibilityHidden(true)
            Text(band.badgeTitle)
        }
        .font(.caption.weight(.bold))
        .foregroundStyle(HealthV5Colors.foreground(for: band))
        .padding(.horizontal, 9)
        .padding(.vertical, 4)
        .background(
            RoundedRectangle(cornerRadius: 6, style: .continuous)
                .fill(HealthV5Colors.surface(for: band))
        )
        .overlay(
            RoundedRectangle(cornerRadius: 6, style: .continuous)
                .stroke(HealthV5Colors.border(for: band), lineWidth: 1)
        )
        .fixedSize(horizontal: true, vertical: false)
        .lineLimit(1)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(band.spokenLabel)
    }
}

enum HealthV5StatusTone {
    case neutral
    case accent
    case success
    case caution
    case danger

    var foreground: Color {
        switch self {
        case .neutral: HealthV5Colors.secondary
        case .accent: HealthV5Colors.accent
        case .success: HealthV5Colors.success
        case .caution: HealthV5Colors.caution
        case .danger: HealthV5Colors.danger
        }
    }

    var background: Color {
        switch self {
        case .neutral: HealthV5Colors.raised
        case .accent: HealthV5Colors.accentSubtle
        case .success: HealthV5Colors.successSubtle
        case .caution: HealthV5Colors.cautionSubtle
        case .danger: HealthV5Colors.dangerSubtle
        }
    }

    var border: Color {
        switch self {
        case .neutral: HealthV5Colors.separator
        case .accent: HealthV5Colors.accentBorder
        case .success: HealthV5Colors.successBorder
        case .caution: HealthV5Colors.cautionBorder
        case .danger: HealthV5Colors.dangerBorder
        }
    }
}

struct HealthV5StatusTag: View {
    let text: String
    var tone: HealthV5StatusTone = .neutral
    var allowTruncation: Bool = false

    var body: some View {
        Text(text)
            .font(.caption.weight(.semibold))
            .foregroundStyle(tone.foreground)
            .multilineTextAlignment(.leading)
            .lineLimit(allowTruncation ? 1 : nil)
            .padding(.horizontal, 8)
            .padding(.vertical, 4)
            .background(
                RoundedRectangle(cornerRadius: 5, style: .continuous)
                    .fill(tone.background)
            )
            .overlay(
                RoundedRectangle(cornerRadius: 5, style: .continuous)
                    .stroke(tone.border, lineWidth: 1)
            )
            .fixedSize(horizontal: false, vertical: true)
    }
}

/// Interactive violet-tinted bedtime target token ("11:02 pm").
struct HealthV5BedtimeToken: View {
    let timeText: String
    var action: (() -> Void)? = nil

    var body: some View {
        Group {
            if let action {
                Button(action: action) {
                    label
                }
                .buttonStyle(.plain)
            } else {
                label
            }
        }
    }

    private var label: some View {
        Text(timeText)
            .font(.callout.weight(.bold).monospacedDigit())
            .foregroundStyle(HealthV5Colors.bedtimeTokenFg)
            .padding(.horizontal, 10)
            .padding(.vertical, 5)
            .background(
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .fill(HealthV5Colors.bedtimeTokenBg)
            )
            .overlay(
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .stroke(HealthV5Colors.bedtimeTokenBorder, lineWidth: 1)
            )
            .fixedSize(horizontal: true, vertical: false)
            .lineLimit(1)
    }
}
