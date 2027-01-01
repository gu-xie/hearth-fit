import Foundation

/// Refined Blue Steel light palette tokens for Apple platforms (iPhone, iPhone Duo,
/// Widgets / Live Activities) from Pixel's light-mode specification (design sign-off pending).
///
/// All light-theme color values are isolated in this single file so future palette
/// adjustments drop in without code changes elsewhere.
public enum LightPaletteProvisional {
    public static let tokens = ThemePaletteTokens(
        // MARK: - Brand Core
        canvas: ThemeRGBA(hex: 0xEDF2F7),
        surface: ThemeRGBA(hex: 0xF8FAFC),
        raised: ThemeRGBA(hex: 0xE2EBF4),
        text: ThemeRGBA(hex: 0x101925),
        secondary: ThemeRGBA(hex: 0x45576B),
        separator: ThemeRGBA(hex: 0xC6D4E3),
        control: ThemeRGBA(hex: 0x52657A),
        accent: ThemeRGBA(hex: 0x0858A8),
        onAccent: ThemeRGBA(hex: 0xFFFFFF),
        success: ThemeRGBA(hex: 0x07654B),
        caution: ThemeRGBA(hex: 0x854D08),
        onCaution: ThemeRGBA(hex: 0xFFFFFF),
        danger: ThemeRGBA(hex: 0xA8243A),
        push: ThemeRGBA(hex: 0x0858A8),
        pull: ThemeRGBA(hex: 0x5E46B0),
        legs: ThemeRGBA(hex: 0x984B14),
        activityPush: ThemeRGBA(hex: 0x0858A8),
        activityPull: ThemeRGBA(hex: 0x5E46B0),
        activityLegs: ThemeRGBA(hex: 0x984B14),
        activityUpper: ThemeRGBA(hex: 0x07654B),
        activityLower: ThemeRGBA(hex: 0x972458),
        activityFullBody: ThemeRGBA(hex: 0x795000),
        activityCardio: ThemeRGBA(hex: 0xA8243A),
        activityRest: ThemeRGBA(hex: 0x45576B),

        // MARK: - Subtle Surfaces, Borders & Elevation
        surfaceHover: ThemeRGBA(hex: 0xF1F6FB),
        raisedHover: ThemeRGBA(hex: 0xD5E2F0),
        plateShadow: ThemeRGBA(hex: 0x101925, alpha: 0.06),
        accentSubtle: ThemeRGBA(hex: 0x0858A8, alpha: 0.09),
        accentBorder: ThemeRGBA(hex: 0x0858A8, alpha: 0.64),
        successSubtle: ThemeRGBA(hex: 0x07654B, alpha: 0.09),
        successBorder: ThemeRGBA(hex: 0x07654B, alpha: 0.66),
        cautionSubtle: ThemeRGBA(hex: 0x854D08, alpha: 0.09),
        cautionBorder: ThemeRGBA(hex: 0x854D08, alpha: 0.68),
        dangerSubtle: ThemeRGBA(hex: 0xA8243A, alpha: 0.09),
        dangerBorder: ThemeRGBA(hex: 0xA8243A, alpha: 0.64),
        neutralSubtle: ThemeRGBA(hex: 0x52657A, alpha: 0.11),
        neutralBorder: ThemeRGBA(hex: 0x52657A, alpha: 0.72),

        // MARK: - Day Rail Spine & Moment Atmosphere
        rail: ThemeRGBA(hex: 0x768CA3),
        node: ThemeRGBA(hex: 0x0858A8),
        nodeMuted: ThemeRGBA(hex: 0x596E85),
        now: ThemeRGBA(hex: 0x0858A8),
        nowLine: ThemeRGBA(hex: 0x0858A8, alpha: 0.68),
        nowHalo: ThemeRGBA(hex: 0x0858A8, alpha: 0.16),
        bedtimeTokenBg: ThemeRGBA(hex: 0x5E46B0, alpha: 0.10),
        bedtimeTokenBorder: ThemeRGBA(hex: 0x5E46B0, alpha: 0.66),
        bedtimeTokenFg: ThemeRGBA(hex: 0x4C3696),
        morningTint: ThemeRGBA(hex: 0x0858A8, alpha: 0.06),
        morningWarm: ThemeRGBA(hex: 0x854D08, alpha: 0.06),
        eveningTint: ThemeRGBA(hex: 0x5E46B0, alpha: 0.07),

        // MARK: - Readiness Scale
        scaleTrack: ThemeRGBA(hex: 0xDFE8F2),
        scaleTrackBorder: ThemeRGBA(hex: 0x7C91A8),
        usualRangeFill: ThemeRGBA(hex: 0x0858A8, alpha: 0.16),
        usualRangeBorder: ThemeRGBA(hex: 0x0858A8, alpha: 0.72),
        scaleTick: ThemeRGBA(hex: 0x788DA4),
        scaleTickMajor: ThemeRGBA(hex: 0x51667D),
        usualMidpoint: ThemeRGBA(hex: 0x101925),
        cursorGlow: ThemeRGBA(hex: 0x0858A8, alpha: 0.20),
        cursorRing: ThemeRGBA(hex: 0xF8FAFC),

        // MARK: - Sleep Stages (alternating luminance ladder for daylight & color-blind legibility)
        sleepDeep: ThemeRGBA(hex: 0x163172),
        sleepRem: ThemeRGBA(hex: 0x5B3DA6),
        sleepCore: ThemeRGBA(hex: 0x2278C9),
        sleepAwake: ThemeRGBA(hex: 0xC26018),

        // MARK: - Readiness Bands
        readinessHigh: ThemeRGBA(hex: 0x07654B),
        readinessHighSurface: ThemeRGBA(hex: 0x07654B, alpha: 0.09),
        readinessHighBorder: ThemeRGBA(hex: 0x07654B, alpha: 0.66),
        readinessModerate: ThemeRGBA(hex: 0x0858A8),
        readinessModerateSurface: ThemeRGBA(hex: 0x0858A8, alpha: 0.09),
        readinessModerateBorder: ThemeRGBA(hex: 0x0858A8, alpha: 0.64),
        readinessLow: ThemeRGBA(hex: 0x854D08),
        readinessLowSurface: ThemeRGBA(hex: 0x854D08, alpha: 0.09),
        readinessLowBorder: ThemeRGBA(hex: 0x854D08, alpha: 0.68),
        readinessUnavailable: ThemeRGBA(hex: 0x52657A),
        readinessUnavailableSurface: ThemeRGBA(hex: 0x52657A, alpha: 0.11),
        readinessUnavailableBorder: ThemeRGBA(hex: 0x52657A, alpha: 0.72),

        // MARK: - Daily Activity Load
        loadLifting: ThemeRGBA(hex: 0x0858A8),
        loadCardio: ThemeRGBA(hex: 0x825EE0),
        loadSteps: ThemeRGBA(hex: 0x07654B),
        loadTotal: ThemeRGBA(hex: 0x0858A8),
        loadAverageMarker: ThemeRGBA(hex: 0x101925),
        loadTrack: ThemeRGBA(hex: 0xD8E3EF),

        // MARK: - Heart & Vitals
        hrvSDNN: ThemeRGBA(hex: 0x07654B),
        hrvRMSSD: ThemeRGBA(hex: 0x0858A8),
        rhrPulse: ThemeRGBA(hex: 0x5E46B0),
        heartBand: ThemeRGBA(hex: 0x0858A8, alpha: 0.12),
        heartBandStroke: ThemeRGBA(hex: 0x0858A8, alpha: 0.65),

        // MARK: - First Week & Travel
        nightFilled: ThemeRGBA(hex: 0x0858A8),
        nightEmpty: ThemeRGBA(hex: 0xE2EBF4),
        nightEmptyBorder: ThemeRGBA(hex: 0x748AA2),
        travelBg: ThemeRGBA(hex: 0x0858A8, alpha: 0.09),
        travelBorder: ThemeRGBA(hex: 0x0858A8, alpha: 0.64),

        // MARK: - Opaque Chrome
        tabBarBg: ThemeRGBA(hex: 0xEDF2F7)
    )
}
