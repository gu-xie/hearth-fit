import Foundation

/// PROVISIONAL light palette tokens for Apple platforms (iPhone, iPhone Duo, Widgets / Live Activities).
///
/// Derived from the Blue Steel design tokens (`design/brand/palettes.json`) as a
/// Phase 1 placeholder. All light-theme color values are isolated in this single file
/// so final light palette tokens can drop in without code changes elsewhere.
public enum LightPaletteProvisional {
    public static let tokens = ThemePaletteTokens(
        // MARK: - Brand Core (PROVISIONAL)
        canvas: ThemeRGBA(hex: 0xF0F4F8),
        surface: ThemeRGBA(hex: 0xFFFFFF),
        raised: ThemeRGBA(hex: 0xE4EDF7),
        text: ThemeRGBA(hex: 0x101925),
        secondary: ThemeRGBA(hex: 0x4E6073),
        separator: ThemeRGBA(hex: 0xD1DCE7),
        control: ThemeRGBA(hex: 0x63768B),
        accent: ThemeRGBA(hex: 0x0964BB),
        onAccent: ThemeRGBA(hex: 0xFFFFFF),
        success: ThemeRGBA(hex: 0x0A7156),
        caution: ThemeRGBA(hex: 0x87520B),
        onCaution: ThemeRGBA(hex: 0xFFFFFF),
        danger: ThemeRGBA(hex: 0xAF2E42),
        push: ThemeRGBA(hex: 0x0964BB),
        pull: ThemeRGBA(hex: 0x6851B7),
        legs: ThemeRGBA(hex: 0x9E511C),

        // MARK: - Subtle Surfaces & Borders (PROVISIONAL)
        surfaceHover: ThemeRGBA(hex: 0xF7FAFD),
        raisedHover: ThemeRGBA(hex: 0xD8E5F3),
        accentSubtle: ThemeRGBA(hex: 0x0964BB, alpha: 0.09),
        accentBorder: ThemeRGBA(hex: 0x0964BB, alpha: 0.28),
        successSubtle: ThemeRGBA(hex: 0x0A7156, alpha: 0.09),
        successBorder: ThemeRGBA(hex: 0x0A7156, alpha: 0.26),
        cautionSubtle: ThemeRGBA(hex: 0x87520B, alpha: 0.09),
        cautionBorder: ThemeRGBA(hex: 0x87520B, alpha: 0.28),
        dangerSubtle: ThemeRGBA(hex: 0xAF2E42, alpha: 0.09),
        dangerBorder: ThemeRGBA(hex: 0xAF2E42, alpha: 0.26),
        neutralSubtle: ThemeRGBA(hex: 0x63768B, alpha: 0.11),
        neutralBorder: ThemeRGBA(hex: 0x63768B, alpha: 0.28),

        // MARK: - Day Rail Spine & Moment Atmosphere (PROVISIONAL)
        rail: ThemeRGBA(hex: 0xC5D3E2),
        node: ThemeRGBA(hex: 0x0964BB),
        nodeMuted: ThemeRGBA(hex: 0x7C90A6),
        now: ThemeRGBA(hex: 0x0964BB),
        nowLine: ThemeRGBA(hex: 0x0964BB, alpha: 0.36),
        nowHalo: ThemeRGBA(hex: 0x0964BB, alpha: 0.14),
        bedtimeTokenBg: ThemeRGBA(hex: 0x6851B7, alpha: 0.10),
        bedtimeTokenBorder: ThemeRGBA(hex: 0x6851B7, alpha: 0.34),
        bedtimeTokenFg: ThemeRGBA(hex: 0x543D9E),
        morningTint: ThemeRGBA(hex: 0x0964BB, alpha: 0.07),
        morningWarm: ThemeRGBA(hex: 0x87520B, alpha: 0.07),
        eveningTint: ThemeRGBA(hex: 0x6851B7, alpha: 0.08),

        // MARK: - Readiness Scale (PROVISIONAL)
        scaleTrack: ThemeRGBA(hex: 0xE4EDF7),
        scaleTrackBorder: ThemeRGBA(hex: 0xC4D4E5),
        usualRangeFill: ThemeRGBA(hex: 0x0964BB, alpha: 0.14),
        usualRangeBorder: ThemeRGBA(hex: 0x0964BB, alpha: 0.36),
        scaleTick: ThemeRGBA(hex: 0xAFC1D4),
        scaleTickMajor: ThemeRGBA(hex: 0x7B91A8),
        usualMidpoint: ThemeRGBA(hex: 0x101925),
        cursorGlow: ThemeRGBA(hex: 0x0964BB, alpha: 0.18),
        cursorRing: ThemeRGBA(hex: 0xFFFFFF),

        // MARK: - Sleep Stages (PROVISIONAL)
        sleepDeep: ThemeRGBA(hex: 0x1D4ED8),
        sleepRem: ThemeRGBA(hex: 0x6851B7),
        sleepCore: ThemeRGBA(hex: 0x0964BB),
        sleepAwake: ThemeRGBA(hex: 0x9E511C),

        // MARK: - Readiness Bands (PROVISIONAL)
        readinessHigh: ThemeRGBA(hex: 0x0A7156),
        readinessHighSurface: ThemeRGBA(hex: 0x0A7156, alpha: 0.09),
        readinessHighBorder: ThemeRGBA(hex: 0x0A7156, alpha: 0.26),
        readinessModerate: ThemeRGBA(hex: 0x0964BB),
        readinessModerateSurface: ThemeRGBA(hex: 0x0964BB, alpha: 0.09),
        readinessModerateBorder: ThemeRGBA(hex: 0x0964BB, alpha: 0.26),
        readinessLow: ThemeRGBA(hex: 0x87520B),
        readinessLowSurface: ThemeRGBA(hex: 0x87520B, alpha: 0.09),
        readinessLowBorder: ThemeRGBA(hex: 0x87520B, alpha: 0.28),
        readinessUnavailable: ThemeRGBA(hex: 0x63768B),
        readinessUnavailableSurface: ThemeRGBA(hex: 0x63768B, alpha: 0.11),
        readinessUnavailableBorder: ThemeRGBA(hex: 0x63768B, alpha: 0.28),

        // MARK: - Daily Activity Load (PROVISIONAL)
        loadLifting: ThemeRGBA(hex: 0x0964BB),
        loadCardio: ThemeRGBA(hex: 0x6851B7),
        loadSteps: ThemeRGBA(hex: 0x0A7156),
        loadTotal: ThemeRGBA(hex: 0x0964BB),
        loadAverageMarker: ThemeRGBA(hex: 0x101925),
        loadTrack: ThemeRGBA(hex: 0xDCE6F1),

        // MARK: - Heart & Vitals (PROVISIONAL)
        hrvSDNN: ThemeRGBA(hex: 0x0A7156),
        hrvRMSSD: ThemeRGBA(hex: 0x0964BB),
        rhrPulse: ThemeRGBA(hex: 0x6851B7),
        heartBand: ThemeRGBA(hex: 0x0964BB, alpha: 0.10),
        heartBandStroke: ThemeRGBA(hex: 0x0964BB, alpha: 0.26),

        // MARK: - First Week & Travel (PROVISIONAL)
        nightFilled: ThemeRGBA(hex: 0x0964BB),
        nightEmpty: ThemeRGBA(hex: 0xE4EDF7),
        nightEmptyBorder: ThemeRGBA(hex: 0x9CB2C9),
        travelBg: ThemeRGBA(hex: 0x0964BB, alpha: 0.09),
        travelBorder: ThemeRGBA(hex: 0x0964BB, alpha: 0.30),

        // MARK: - Opaque Chrome (PROVISIONAL)
        tabBarBg: ThemeRGBA(hex: 0xF0F4F8)
    )
}
