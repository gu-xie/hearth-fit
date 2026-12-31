import SwiftUI
#if canImport(UIKit)
import UIKit
#endif

/// Blue Steel Dark (default) and Provisional Light adaptive tokens sourced from
/// `ThemePalette` / `LightPaletteProvisional` (WCAG 2.1 AA verified pairings).
enum HealthV5Colors {
    private static func adaptive(_ keyPath: KeyPath<ThemePaletteTokens, ThemeRGBA>) -> Color {
        ThemePalette.adaptive(keyPath)
    }

    // MARK: - Brand Core
    static let canvas = adaptive(\.canvas)
    static let surface = adaptive(\.surface)
    static let raised = adaptive(\.raised)
    static let text = adaptive(\.text)
    static let secondary = adaptive(\.secondary)
    static let separator = adaptive(\.separator)
    static let control = adaptive(\.control)
    static let accent = adaptive(\.accent)
    static let onAccent = adaptive(\.onAccent)
    static let success = adaptive(\.success)
    static let caution = adaptive(\.caution)
    static let onCaution = adaptive(\.onCaution)
    static let danger = adaptive(\.danger)
    static let push = adaptive(\.push)
    static let pull = adaptive(\.pull)
    static let legs = adaptive(\.legs)

    // MARK: - Subtle Surfaces, Borders & Elevation
    static let surfaceHover = adaptive(\.surfaceHover)
    static let raisedHover = adaptive(\.raisedHover)
    static let plateShadow = adaptive(\.plateShadow)
    static let accentSubtle = adaptive(\.accentSubtle)
    static let accentBorder = adaptive(\.accentBorder)
    static let successSubtle = adaptive(\.successSubtle)
    static let successBorder = adaptive(\.successBorder)
    static let cautionSubtle = adaptive(\.cautionSubtle)
    static let cautionBorder = adaptive(\.cautionBorder)
    static let dangerSubtle = adaptive(\.dangerSubtle)
    static let dangerBorder = adaptive(\.dangerBorder)
    static let neutralSubtle = adaptive(\.neutralSubtle)
    static let neutralBorder = adaptive(\.neutralBorder)

    // MARK: - Day Rail Spine & Moment Atmosphere
    static let rail = adaptive(\.rail)
    static let node = adaptive(\.node)
    static let nodeMuted = adaptive(\.nodeMuted)
    static let now = adaptive(\.now)
    static let nowLine = adaptive(\.nowLine)
    static let nowHalo = adaptive(\.nowHalo)
    static let bedtimeTokenBg = adaptive(\.bedtimeTokenBg)
    static let bedtimeTokenBorder = adaptive(\.bedtimeTokenBorder)
    static let bedtimeTokenFg = adaptive(\.bedtimeTokenFg)
    static let morningTint = adaptive(\.morningTint)
    static let morningWarm = adaptive(\.morningWarm)
    static let eveningTint = adaptive(\.eveningTint)

    // MARK: - Readiness Scale (Zero Circular Rings)
    static let scaleTrack = adaptive(\.scaleTrack)
    static let scaleTrackBorder = adaptive(\.scaleTrackBorder)
    static let usualRangeFill = adaptive(\.usualRangeFill)
    static let usualRangeBorder = adaptive(\.usualRangeBorder)
    static let scaleTick = adaptive(\.scaleTick)
    static let scaleTickMajor = adaptive(\.scaleTickMajor)
    static let usualMidpoint = adaptive(\.usualMidpoint)
    static let cursorGlow = adaptive(\.cursorGlow)
    static let cursorRing = adaptive(\.cursorRing)

    // MARK: - Sleep Stages
    static let sleepDeep = adaptive(\.sleepDeep)
    static let sleepRem = adaptive(\.sleepRem)
    static let sleepCore = adaptive(\.sleepCore)
    static let sleepAwake = adaptive(\.sleepAwake)

    // MARK: - Readiness Bands
    static let readinessHigh = adaptive(\.readinessHigh)
    static let readinessHighSurface = adaptive(\.readinessHighSurface)
    static let readinessHighBorder = adaptive(\.readinessHighBorder)

    static let readinessModerate = adaptive(\.readinessModerate)
    static let readinessModerateSurface = adaptive(\.readinessModerateSurface)
    static let readinessModerateBorder = adaptive(\.readinessModerateBorder)

    static let readinessLow = adaptive(\.readinessLow)
    static let readinessLowSurface = adaptive(\.readinessLowSurface)
    static let readinessLowBorder = adaptive(\.readinessLowBorder)

    static let readinessUnavailable = adaptive(\.readinessUnavailable)
    static let readinessUnavailableSurface = adaptive(\.readinessUnavailableSurface)
    static let readinessUnavailableBorder = adaptive(\.readinessUnavailableBorder)

    // MARK: - Daily Activity Load
    static let loadLifting = adaptive(\.loadLifting)
    static let loadCardio = adaptive(\.loadCardio)
    static let loadSteps = adaptive(\.loadSteps)
    static let loadTotal = adaptive(\.loadTotal)
    static let loadAverageMarker = adaptive(\.loadAverageMarker)
    static let loadTrack = adaptive(\.loadTrack)

    // MARK: - Heart & Vitals
    static let hrvSDNN = adaptive(\.hrvSDNN)
    static let hrvRMSSD = adaptive(\.hrvRMSSD)
    static let rhrPulse = adaptive(\.rhrPulse)
    static let heartBand = adaptive(\.heartBand)
    static let heartBandStroke = adaptive(\.heartBandStroke)

    // MARK: - First Week & Travel
    static let nightFilled = adaptive(\.nightFilled)
    static let nightEmpty = adaptive(\.nightEmpty)
    static let nightEmptyBorder = adaptive(\.nightEmptyBorder)
    static let travelBg = adaptive(\.travelBg)
    static let travelBorder = adaptive(\.travelBorder)

    // MARK: - Opaque Chrome
    static let tabBarBg = adaptive(\.tabBarBg)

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
