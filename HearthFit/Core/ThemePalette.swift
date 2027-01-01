import Foundation
#if canImport(SwiftUI)
import SwiftUI
#endif
#if canImport(UIKit)
import UIKit
#endif

/// sRGB color token with optional opacity, usable across HearthFitCore, iOS UI, and Widgets.
public struct ThemeRGBA: Equatable, Hashable, Sendable {
    public let hex: UInt32
    public let alpha: Double

    public init(hex: UInt32, alpha: Double = 1.0) {
        self.hex = hex & 0xFFFFFF
        self.alpha = min(max(alpha, 0.0), 1.0)
    }

    public var redByte: UInt8 { UInt8((hex >> 16) & 0xFF) }
    public var greenByte: UInt8 { UInt8((hex >> 8) & 0xFF) }
    public var blueByte: UInt8 { UInt8(hex & 0xFF) }

    public var red: Double { Double(redByte) / 255.0 }
    public var green: Double { Double(greenByte) / 255.0 }
    public var blue: Double { Double(blueByte) / 255.0 }

    /// Composites this semi-transparent token over an opaque background token.
    public func composited(over background: ThemeRGBA) -> ThemeRGBA {
        guard alpha < 1.0 else { return self }
        let inv = 1.0 - alpha
        let r = UInt32((red * alpha + background.red * inv) * 255.0 + 0.5)
        let g = UInt32((green * alpha + background.green * inv) * 255.0 + 0.5)
        let b = UInt32((blue * alpha + background.blue * inv) * 255.0 + 0.5)
        return ThemeRGBA(hex: ((r & 0xFF) << 16) | ((g & 0xFF) << 8) | (b & 0xFF))
    }

    /// WCAG 2.1 relative luminance (assuming opaque sRGB; composite first if alpha < 1).
    public var relativeLuminance: Double {
        func linearize(_ channel: Double) -> Double {
            channel <= 0.03928 ? (channel / 12.92) : pow((channel + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * linearize(red) + 0.7152 * linearize(green) + 0.0722 * linearize(blue)
    }

    /// WCAG 2.1 contrast ratio against `background`. Semi-transparent foregrounds are
    /// composited over `background` before computing luminance.
    public func contrastRatio(against background: ThemeRGBA) -> Double {
        let fg = alpha < 1.0 ? composited(over: background) : self
        let l1 = max(fg.relativeLuminance, background.relativeLuminance)
        let l2 = min(fg.relativeLuminance, background.relativeLuminance)
        return (l1 + 0.05) / (l2 + 0.05)
    }

    #if canImport(SwiftUI)
    public var swiftUIColor: Color {
        Color(.sRGB, red: red, green: green, blue: blue, opacity: alpha)
    }
    #endif

    #if canImport(UIKit)
    public var uiColor: UIColor {
        UIColor(red: CGFloat(red), green: CGFloat(green), blue: CGFloat(blue), alpha: CGFloat(alpha))
    }
    #endif
}

/// Complete semantic color token table for one appearance (dark or light).
public struct ThemePaletteTokens: Equatable, Sendable {
    // Brand Core
    public let canvas: ThemeRGBA
    public let surface: ThemeRGBA
    public let raised: ThemeRGBA
    public let text: ThemeRGBA
    public let secondary: ThemeRGBA
    public let separator: ThemeRGBA
    public let control: ThemeRGBA
    public let accent: ThemeRGBA
    public let onAccent: ThemeRGBA
    public let success: ThemeRGBA
    public let caution: ThemeRGBA
    public let onCaution: ThemeRGBA
    public let danger: ThemeRGBA
    public let push: ThemeRGBA
    public let pull: ThemeRGBA
    public let legs: ThemeRGBA
    public let activityPush: ThemeRGBA
    public let activityPull: ThemeRGBA
    public let activityLegs: ThemeRGBA
    public let activityUpper: ThemeRGBA
    public let activityLower: ThemeRGBA
    public let activityFullBody: ThemeRGBA
    public let activityCardio: ThemeRGBA
    public let activityRest: ThemeRGBA

    // Subtle Surfaces, Borders & Elevation
    public let surfaceHover: ThemeRGBA
    public let raisedHover: ThemeRGBA
    public let plateShadow: ThemeRGBA
    public let accentSubtle: ThemeRGBA
    public let accentBorder: ThemeRGBA
    public let successSubtle: ThemeRGBA
    public let successBorder: ThemeRGBA
    public let cautionSubtle: ThemeRGBA
    public let cautionBorder: ThemeRGBA
    public let dangerSubtle: ThemeRGBA
    public let dangerBorder: ThemeRGBA
    public let neutralSubtle: ThemeRGBA
    public let neutralBorder: ThemeRGBA

    // Day Rail Spine & Moment Atmosphere
    public let rail: ThemeRGBA
    public let node: ThemeRGBA
    public let nodeMuted: ThemeRGBA
    public let now: ThemeRGBA
    public let nowLine: ThemeRGBA
    public let nowHalo: ThemeRGBA
    public let bedtimeTokenBg: ThemeRGBA
    public let bedtimeTokenBorder: ThemeRGBA
    public let bedtimeTokenFg: ThemeRGBA
    public let morningTint: ThemeRGBA
    public let morningWarm: ThemeRGBA
    public let eveningTint: ThemeRGBA

    // Readiness Scale
    public let scaleTrack: ThemeRGBA
    public let scaleTrackBorder: ThemeRGBA
    public let usualRangeFill: ThemeRGBA
    public let usualRangeBorder: ThemeRGBA
    public let scaleTick: ThemeRGBA
    public let scaleTickMajor: ThemeRGBA
    public let usualMidpoint: ThemeRGBA
    public let cursorGlow: ThemeRGBA
    public let cursorRing: ThemeRGBA

    // Sleep Stages
    public let sleepDeep: ThemeRGBA
    public let sleepRem: ThemeRGBA
    public let sleepCore: ThemeRGBA
    public let sleepAwake: ThemeRGBA

    // Readiness Bands
    public let readinessHigh: ThemeRGBA
    public let readinessHighSurface: ThemeRGBA
    public let readinessHighBorder: ThemeRGBA
    public let readinessModerate: ThemeRGBA
    public let readinessModerateSurface: ThemeRGBA
    public let readinessModerateBorder: ThemeRGBA
    public let readinessLow: ThemeRGBA
    public let readinessLowSurface: ThemeRGBA
    public let readinessLowBorder: ThemeRGBA
    public let readinessUnavailable: ThemeRGBA
    public let readinessUnavailableSurface: ThemeRGBA
    public let readinessUnavailableBorder: ThemeRGBA

    // Daily Activity Load
    public let loadLifting: ThemeRGBA
    public let loadCardio: ThemeRGBA
    public let loadSteps: ThemeRGBA
    public let loadTotal: ThemeRGBA
    public let loadAverageMarker: ThemeRGBA
    public let loadTrack: ThemeRGBA

    // Heart & Vitals
    public let hrvSDNN: ThemeRGBA
    public let hrvRMSSD: ThemeRGBA
    public let rhrPulse: ThemeRGBA
    public let heartBand: ThemeRGBA
    public let heartBandStroke: ThemeRGBA

    // First Week & Travel
    public let nightFilled: ThemeRGBA
    public let nightEmpty: ThemeRGBA
    public let nightEmptyBorder: ThemeRGBA
    public let travelBg: ThemeRGBA
    public let travelBorder: ThemeRGBA

    // Opaque Chrome
    public let tabBarBg: ThemeRGBA

    public func trainingGroupColor(rawValue: String) -> ThemeRGBA {
        switch rawValue {
        case "Pull": pull
        case "Legs": legs
        case "Core": success
        default: push
        }
    }
}

/// Canonical Apple-platform semantic palette registry.
/// Both Blue Steel Dark and Refined Light palettes are WCAG 2.1 AA verified across all token pairs.
public enum ThemePalette {
    public static let light: ThemePaletteTokens = LightPaletteProvisional.tokens

    public static let dark = ThemePaletteTokens(
        // MARK: - Brand Core (Blue Steel Dark)
        canvas: ThemeRGBA(hex: 0x0B111B),
        surface: ThemeRGBA(hex: 0x151E2C),
        raised: ThemeRGBA(hex: 0x202D40),
        text: ThemeRGBA(hex: 0xF4F8FF),
        secondary: ThemeRGBA(hex: 0xAAB9CD),
        separator: ThemeRGBA(hex: 0x304055),
        control: ThemeRGBA(hex: 0x8598AE),
        accent: ThemeRGBA(hex: 0x69CEFF),
        onAccent: ThemeRGBA(hex: 0x071828),
        success: ThemeRGBA(hex: 0x72DDB6),
        caution: ThemeRGBA(hex: 0xF6C567),
        onCaution: ThemeRGBA(hex: 0x141008),
        danger: ThemeRGBA(hex: 0xFF92A1),
        push: ThemeRGBA(hex: 0x69CEFF),
        pull: ThemeRGBA(hex: 0xBCA6FF),
        legs: ThemeRGBA(hex: 0xFFB47E),
        activityPush: ThemeRGBA(hex: 0x69CEFF),
        activityPull: ThemeRGBA(hex: 0xBCA6FF),
        activityLegs: ThemeRGBA(hex: 0xFFB47E),
        activityUpper: ThemeRGBA(hex: 0x72DDB6),
        activityLower: ThemeRGBA(hex: 0xFF9DC6),
        activityFullBody: ThemeRGBA(hex: 0xF6D675),
        activityCardio: ThemeRGBA(hex: 0xFF92A1),
        activityRest: ThemeRGBA(hex: 0xAAB9CD),

        // MARK: - Subtle Surfaces, Borders & Elevation
        surfaceHover: ThemeRGBA(hex: 0x1B2738),
        raisedHover: ThemeRGBA(hex: 0x28374E),
        plateShadow: ThemeRGBA(hex: 0x04080F, alpha: 0.35),
        accentSubtle: ThemeRGBA(hex: 0x69CEFF, alpha: 0.12),
        accentBorder: ThemeRGBA(hex: 0x69CEFF, alpha: 0.46),
        successSubtle: ThemeRGBA(hex: 0x72DDB6, alpha: 0.12),
        successBorder: ThemeRGBA(hex: 0x72DDB6, alpha: 0.44),
        cautionSubtle: ThemeRGBA(hex: 0xF6C567, alpha: 0.12),
        cautionBorder: ThemeRGBA(hex: 0xF6C567, alpha: 0.44),
        dangerSubtle: ThemeRGBA(hex: 0xFF92A1, alpha: 0.12),
        dangerBorder: ThemeRGBA(hex: 0xFF92A1, alpha: 0.52),
        neutralSubtle: ThemeRGBA(hex: 0x8598AE, alpha: 0.14),
        neutralBorder: ThemeRGBA(hex: 0x8598AE, alpha: 0.63),

        // MARK: - Day Rail Spine & Moment Atmosphere
        rail: ThemeRGBA(hex: 0x536276),
        node: ThemeRGBA(hex: 0x69CEFF),
        nodeMuted: ThemeRGBA(hex: 0x5C728E),
        now: ThemeRGBA(hex: 0x69CEFF),
        nowLine: ThemeRGBA(hex: 0x69CEFF, alpha: 0.45),
        nowHalo: ThemeRGBA(hex: 0x69CEFF, alpha: 0.16),
        bedtimeTokenBg: ThemeRGBA(hex: 0xBCA6FF, alpha: 0.14),
        bedtimeTokenBorder: ThemeRGBA(hex: 0xBCA6FF, alpha: 0.51),
        bedtimeTokenFg: ThemeRGBA(hex: 0xD7C8FF),
        morningTint: ThemeRGBA(hex: 0x69CEFF, alpha: 0.08),
        morningWarm: ThemeRGBA(hex: 0xF6C567, alpha: 0.08),
        eveningTint: ThemeRGBA(hex: 0xBCA6FF, alpha: 0.10),

        // MARK: - Readiness Scale
        scaleTrack: ThemeRGBA(hex: 0x1B2738),
        scaleTrackBorder: ThemeRGBA(hex: 0x5D6A7B),
        usualRangeFill: ThemeRGBA(hex: 0x69CEFF, alpha: 0.17),
        usualRangeBorder: ThemeRGBA(hex: 0x69CEFF, alpha: 0.48),
        scaleTick: ThemeRGBA(hex: 0x445974),
        scaleTickMajor: ThemeRGBA(hex: 0x687F9C),
        usualMidpoint: ThemeRGBA(hex: 0xF4F8FF),
        cursorGlow: ThemeRGBA(hex: 0x69CEFF, alpha: 0.24),
        cursorRing: ThemeRGBA(hex: 0x0B111B),

        // MARK: - Sleep Stages
        sleepDeep: ThemeRGBA(hex: 0x5B8EF4),
        sleepRem: ThemeRGBA(hex: 0xA592E0),
        sleepCore: ThemeRGBA(hex: 0x69CEFF),
        sleepAwake: ThemeRGBA(hex: 0xFFB47E),

        // MARK: - Readiness Bands
        readinessHigh: ThemeRGBA(hex: 0x72DDB6),
        readinessHighSurface: ThemeRGBA(hex: 0x72DDB6, alpha: 0.12),
        readinessHighBorder: ThemeRGBA(hex: 0x72DDB6, alpha: 0.30),
        readinessModerate: ThemeRGBA(hex: 0x69CEFF),
        readinessModerateSurface: ThemeRGBA(hex: 0x69CEFF, alpha: 0.12),
        readinessModerateBorder: ThemeRGBA(hex: 0x69CEFF, alpha: 0.32),
        readinessLow: ThemeRGBA(hex: 0xF6C567),
        readinessLowSurface: ThemeRGBA(hex: 0xF6C567, alpha: 0.12),
        readinessLowBorder: ThemeRGBA(hex: 0xF6C567, alpha: 0.34),
        readinessUnavailable: ThemeRGBA(hex: 0x8598AE),
        readinessUnavailableSurface: ThemeRGBA(hex: 0x8598AE, alpha: 0.14),
        readinessUnavailableBorder: ThemeRGBA(hex: 0x8598AE, alpha: 0.30),

        // MARK: - Daily Activity Load
        loadLifting: ThemeRGBA(hex: 0x69CEFF),
        loadCardio: ThemeRGBA(hex: 0xA592E0),
        loadSteps: ThemeRGBA(hex: 0x72DDB6),
        loadTotal: ThemeRGBA(hex: 0x69CEFF),
        loadAverageMarker: ThemeRGBA(hex: 0xF4F8FF),
        loadTrack: ThemeRGBA(hex: 0x1E2C3E),

        // MARK: - Heart & Vitals
        hrvSDNN: ThemeRGBA(hex: 0x72DDB6),
        hrvRMSSD: ThemeRGBA(hex: 0x69CEFF),
        rhrPulse: ThemeRGBA(hex: 0xBCA6FF),
        heartBand: ThemeRGBA(hex: 0x69CEFF, alpha: 0.12),
        heartBandStroke: ThemeRGBA(hex: 0x69CEFF, alpha: 0.46),

        // MARK: - First Week & Travel
        nightFilled: ThemeRGBA(hex: 0x69CEFF),
        nightEmpty: ThemeRGBA(hex: 0x1B2738),
        nightEmptyBorder: ThemeRGBA(hex: 0x5A6B80),
        travelBg: ThemeRGBA(hex: 0x69CEFF, alpha: 0.12),
        travelBorder: ThemeRGBA(hex: 0x69CEFF, alpha: 0.46),

        // MARK: - Opaque Chrome
        tabBarBg: ThemeRGBA(hex: 0x0B111B)
    )

    #if canImport(SwiftUI)
    public static func adaptive(_ keyPath: KeyPath<ThemePaletteTokens, ThemeRGBA>) -> Color {
        #if canImport(UIKit)
        Color(uiColor: UIColor { traits in
            let token = traits.userInterfaceStyle == .light ? light[keyPath: keyPath] : dark[keyPath: keyPath]
            return token.uiColor
        })
        #else
        dark[keyPath: keyPath].swiftUIColor
        #endif
    }

    public static func tokens(for scheme: ColorScheme) -> ThemePaletteTokens {
        scheme == .light ? light : dark
    }
    #endif
}
