package app.hearthfit.android.ui.health

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.HearthColors
import app.hearthfit.android.ui.theme.LightPaletteProvisional
import app.hearthfit.android.ui.theme.TabularFontFeatureSettings

/**
 * Semantic status tone shared by pills, chips, plates, and banners across Health v5.
 */
internal enum class HealthTone {
    Neutral,
    Info,
    Success,
    Caution,
    Danger,
}

/**
 * Color-blind-safe readiness band pairing shape + text + color.
 * Never communicates readiness state by color alone.
 */
internal enum class ReadinessBand(
    val glyph: String,
    val label: String,
) {
    High("▲", "High"),
    Steady("●", "Steady"),
    Lower("▼", "Lower"),
    Building("○", "Building"),
    NoScore("○", "No score");

    val badgeText: String get() = "$glyph $label"
}

@Immutable
internal data class ReadinessColors(
    val foreground: Color,
    val surface: Color,
    val border: Color,
)

@Immutable
internal data class ToneColors(
    val foreground: Color,
    val surface: Color,
    val border: Color,
)

/**
 * Chronological Day Rail spine, live Now indicator, bedtime token, and moment tint tokens.
 */
@Immutable
internal data class DayRailColors(
    val rail: Color,
    val node: Color,
    val nodeMuted: Color,
    val now: Color,
    val nowLine: Color,
    val nowHalo: Color,
    val bedtimeTokenBg: Color,
    val bedtimeTokenBorder: Color,
    val bedtimeTokenFg: Color,
    val morningTint: Color,
    val morningWarm: Color,
    val eveningTint: Color,
)

/**
 * Labeled horizontal readiness scale / usual range bar tokens (zero circular gauges).
 */
@Immutable
internal data class ReadinessScaleColors(
    val track: Color,
    val trackBorder: Color,
    val usualRangeFill: Color,
    val usualRangeBorder: Color,
    val tick: Color,
    val tickMajor: Color,
    val usualMidpoint: Color,
    val cursorGlow: Color,
    val cursorRing: Color,
)

/**
 * Raw additive daily activity load tokens (Lifting / Cardio / Steps).
 */
@Immutable
internal data class DailyActivityLoadColors(
    val lifting: Color,
    val cardio: Color,
    val steps: Color,
    val total: Color,
    val averageMarker: Color,
    val track: Color,
)

/**
 * Heart & trend colors keeping Apple Watch (SDNN) and Fitbit (RMSSD) strictly separate.
 */
@Immutable
internal data class HeartColors(
    val appleHeartbeatSpacing: Color,
    val fitbitHeartbeatSpacing: Color,
    val restingPulse: Color,
    val usualRangeBand: Color,
    val usualRangeStroke: Color,
)

/**
 * Overnight sleep stage colors (WCAG 2.1 AA verified in both Dark and Light themes).
 */
@Immutable
internal data class SleepColors(
    val deep: Color,
    val rem: Color,
    val core: Color,
    val awake: Color,
)

/**
 * Blue Steel + Day Rail + Labeled Readiness Scale + Daily Activity Load + Heart + Sleep +
 * Material 3 surface/navigation tokens synced verbatim with Health v5 `tokens.json`
 * for both Dark and Light themes.
 */
@Immutable
internal class HealthColors(val brand: HearthColors) {
    private val dark = brand.isDark
    private val lightHealth = LightPaletteProvisional.health
    private fun tone(darkColor: Long, lightColor: Color) = if (dark) Color(darkColor) else lightColor

    // ---- Subtle Interactive & Elevation Surfaces ----
    val surfaceHover = tone(0xFF1B2738, lightHealth.surfaceHover)
    val raisedHover = tone(0xFF28374E, lightHealth.raisedHover)
    val plateShadow = if (dark) Color(0xFF04080F).copy(alpha = 0.35f) else lightHealth.plateShadow
    val scrim = if (dark) Color(0xFF04080F).copy(alpha = 0.68f) else lightHealth.scrim

    // ---- Day Rail Spine, Live Now Line & Bedtime Token ----
    val dayRail = DayRailColors(
        rail = tone(0xFF536276, lightHealth.dayRailSpine),
        node = brand.accent,
        nodeMuted = tone(0xFF5C728E, lightHealth.dayRailNodeMuted),
        now = brand.accent,
        nowLine = if (dark) brand.accent.copy(alpha = 0.45f) else lightHealth.nowLine,
        nowHalo = if (dark) brand.accent.copy(alpha = 0.16f) else lightHealth.nowHalo,
        bedtimeTokenBg = if (dark) brand.pull.copy(alpha = 0.14f) else lightHealth.bedtimeTokenBg,
        bedtimeTokenBorder = if (dark) brand.pull.copy(alpha = 0.51f) else lightHealth.bedtimeTokenBorder,
        bedtimeTokenFg = tone(0xFFD7C8FF, lightHealth.bedtimeTokenFg),
        morningTint = if (dark) brand.accent.copy(alpha = 0.08f) else lightHealth.morningTint,
        morningWarm = if (dark) brand.caution.copy(alpha = 0.08f) else lightHealth.morningWarm,
        eveningTint = if (dark) brand.pull.copy(alpha = 0.10f) else lightHealth.eveningTint,
    )

    // ---- Labeled Readiness Scale / Usual Range Bar ----
    val scale = ReadinessScaleColors(
        track = tone(0xFF1B2738, lightHealth.scaleTrack),
        trackBorder = tone(0xFF5D6A7B, lightHealth.scaleTrackBorder),
        usualRangeFill = if (dark) brand.accent.copy(alpha = 0.17f) else lightHealth.usualRangeFill,
        usualRangeBorder = if (dark) brand.accent.copy(alpha = 0.48f) else lightHealth.usualRangeBorder,
        tick = tone(0xFF445974, lightHealth.scaleTick),
        tickMajor = tone(0xFF687F9C, lightHealth.scaleTickMajor),
        usualMidpoint = tone(0xFFF4F8FF, lightHealth.usualMidpoint),
        cursorGlow = if (dark) brand.accent.copy(alpha = 0.24f) else lightHealth.cursorGlow,
        cursorRing = tone(0xFF0B111B, lightHealth.cursorRing),
    )

    // ---- Sleep Stages ----
    val sleepUnspecified = tone(0xFF8AA6C8, Color(0xFF4A6380))
    val sleepHatch = tone(0xFF6D8199, Color(0xFF5A7088))
    val sleepTemperature = tone(0xFFFFB47E, Color(0xFF984B14))
    val sleepHeart = tone(0xFFFF92A1, Color(0xFFA8243A))
    val sleep = SleepColors(
        deep = tone(0xFF5B8EF4, lightHealth.sleepDeep),
        rem = tone(0xFFA592E0, lightHealth.sleepRem),
        core = if (dark) brand.accent else lightHealth.sleepCore,
        awake = if (dark) brand.legs else lightHealth.sleepAwake,
    )

    // ---- Readiness Bands (lower is calm amber, never alarm red) ----
    val high = ReadinessColors(
        foreground = brand.success,
        surface = if (dark) brand.success.copy(alpha = 0.12f) else lightHealth.successSubtle,
        border = if (dark) brand.success.copy(alpha = 0.30f) else lightHealth.successBorder,
    )
    val moderate = ReadinessColors(
        foreground = brand.accent,
        surface = if (dark) brand.accent.copy(alpha = 0.12f) else lightHealth.accentSubtle,
        border = if (dark) brand.accent.copy(alpha = 0.32f) else lightHealth.accentBorder,
    )
    val low = ReadinessColors(
        foreground = brand.caution,
        surface = if (dark) brand.caution.copy(alpha = 0.12f) else lightHealth.cautionSubtle,
        border = if (dark) brand.caution.copy(alpha = 0.34f) else lightHealth.cautionBorder,
    )
    val unavailable = ReadinessColors(
        foreground = brand.control,
        surface = if (dark) brand.control.copy(alpha = 0.14f) else lightHealth.neutralSubtle,
        border = if (dark) brand.control.copy(alpha = 0.30f) else lightHealth.neutralBorder,
    )

    val steady: ReadinessColors get() = moderate
    val lower: ReadinessColors get() = low

    fun readinessColors(band: ReadinessBand): ReadinessColors = when (band) {
        ReadinessBand.High -> high
        ReadinessBand.Steady -> steady
        ReadinessBand.Lower -> lower
        ReadinessBand.Building -> unavailable
        ReadinessBand.NoScore -> unavailable
    }

    // ---- First-Week 7-Night Blocks & Travel Tokens ----
    val nightFilled = brand.accent
    val nightEmpty = tone(0xFF1B2738, lightHealth.nightEmpty)
    val nightEmptyBorder = tone(0xFF5A6B80, lightHealth.nightEmptyBorder)
    val travelBg = if (dark) brand.accent.copy(alpha = 0.12f) else lightHealth.travelBg
    val travelBorder = if (dark) brand.accent.copy(alpha = 0.46f) else lightHealth.travelBorder

    // ---- Status / Pill / Banner Tones ----
    val neutral = ToneColors(
        foreground = brand.secondary,
        surface = if (dark) brand.control.copy(alpha = 0.14f) else lightHealth.neutralSubtle,
        border = if (dark) brand.control.copy(alpha = 0.63f) else lightHealth.neutralBorder,
    )
    val info = ToneColors(
        foreground = brand.accent,
        surface = if (dark) brand.accent.copy(alpha = 0.12f) else lightHealth.accentSubtle,
        border = if (dark) brand.accent.copy(alpha = 0.46f) else lightHealth.accentBorder,
    )
    val successTone = ToneColors(
        foreground = brand.success,
        surface = if (dark) brand.success.copy(alpha = 0.12f) else lightHealth.successSubtle,
        border = if (dark) brand.success.copy(alpha = 0.44f) else lightHealth.successBorder,
    )
    val cautionTone = ToneColors(
        foreground = brand.caution,
        surface = if (dark) brand.caution.copy(alpha = 0.12f) else lightHealth.cautionSubtle,
        border = if (dark) brand.caution.copy(alpha = 0.44f) else lightHealth.cautionBorder,
    )
    val dangerTone = ToneColors(
        foreground = brand.danger,
        surface = if (dark) brand.danger.copy(alpha = 0.12f) else lightHealth.dangerSubtle,
        border = if (dark) brand.danger.copy(alpha = 0.52f) else lightHealth.dangerBorder,
    )
    val onCaution = tone(0xFF141008, lightHealth.onCaution)

    fun toneColors(tone: HealthTone): ToneColors = when (tone) {
        HealthTone.Neutral -> neutral
        HealthTone.Info -> info
        HealthTone.Success -> successTone
        HealthTone.Caution -> cautionTone
        HealthTone.Danger -> dangerTone
    }

    // ---- Daily Activity Load (Lifting / Cardio / Steps) ----
    val dailyActivityLoad = DailyActivityLoadColors(
        lifting = brand.accent,
        cardio = tone(0xFFA592E0, lightHealth.loadCardio),
        steps = brand.success,
        total = brand.accent,
        averageMarker = brand.text,
        track = tone(0xFF1E2C3E, lightHealth.dailyActivityLoadTrack),
    )

    // ---- Heart & Trend Bands (SDNN and RMSSD kept strictly separate) ----
    val heart = HeartColors(
        appleHeartbeatSpacing = brand.success,
        fitbitHeartbeatSpacing = brand.accent,
        restingPulse = brand.pull,
        usualRangeBand = if (dark) brand.accent.copy(alpha = 0.12f) else lightHealth.heartBand,
        usualRangeStroke = if (dark) brand.accent.copy(alpha = 0.46f) else lightHealth.heartBandStroke,
    )

    // ---- Material 3 Surface & Navigation Tokens (100% Opaque Chrome) ----
    val m3SurfaceContainerLow = tone(0xFF121B28, lightHealth.m3SurfaceContainerLow)
    val m3SurfaceContainer = tone(0xFF172233, lightHealth.m3SurfaceContainer)
    val m3SurfaceContainerHigh = tone(0xFF1E2C41, lightHealth.m3SurfaceContainerHigh)
    val m3PrimaryContainer = tone(0xFF163956, lightHealth.m3PrimaryContainer)
    val m3OnPrimaryContainer = tone(0xFFC6ECFF, lightHealth.m3OnPrimaryContainer)
    val m3SecondaryContainer = tone(0xFF223247, lightHealth.m3SecondaryContainer)
    val m3OnSecondaryContainer = tone(0xFFD5E4F7, lightHealth.m3OnSecondaryContainer)
    val m3OutlineVariant = tone(0xFF32445C, lightHealth.m3OutlineVariant)
    val tabBarBg = tone(0xFF0B111B, lightHealth.tabBarBg)
    val m3NavBg = tone(0xFF121B28, lightHealth.m3NavBg)
    val m3PillBg = if (dark) brand.accent.copy(alpha = 0.20f) else lightHealth.m3PillBg
    val m3PillFg = brand.accent

    // ---- Convenience Flat Aliases ----
    val sleepDeep: Color get() = sleep.deep
    val sleepRem: Color get() = sleep.rem
    val sleepCore: Color get() = sleep.core
    val sleepAwake: Color get() = sleep.awake
    val strainStrength: Color get() = dailyActivityLoad.lifting
    val strainCardio: Color get() = dailyActivityLoad.cardio
    val strainSteps: Color get() = dailyActivityLoad.steps
    val strainLoad: Color get() = dailyActivityLoad.total
    val strainBaseline: Color get() = dailyActivityLoad.averageMarker
    val strainTrack: Color get() = dailyActivityLoad.track
    val hrvSdnn: Color get() = heart.appleHeartbeatSpacing
    val hrvRmssd: Color get() = heart.fitbitHeartbeatSpacing
    val rhr: Color get() = heart.restingPulse
    val baselineBand: Color get() = heart.usualRangeBand
    val baselineBandStroke: Color get() = heart.usualRangeStroke
    val navigation: Color get() = m3NavBg
    val indicator: Color get() = m3PillBg
}

@Composable
internal fun rememberHealthColors(): HealthColors {
    val brand = Brand.colors
    return remember(brand) { HealthColors(brand) }
}

/**
 * Health v5 typography scale synced verbatim with `tokens.json`.
 * Maintains a readable floor of >= 12sp everywhere and tabular numerals on numeric metrics.
 */
internal object HealthType {
    private fun style(
        size: Int,
        line: Int,
        tracking: Float = 0f,
        metric: Boolean = false,
        weight: FontWeight = FontWeight.SemiBold,
        family: FontFamily = FontFamily.SansSerif,
    ) = TextStyle(
        fontFamily = family,
        fontSize = size.sp,
        lineHeight = line.sp,
        letterSpacing = tracking.em,
        fontWeight = weight,
        fontFeatureSettings = if (metric) TabularFontFeatureSettings else null,
    )

    val heroMetric = style(40, 44, -0.03f, metric = true, weight = FontWeight.SemiBold)
    val verdict = style(30, 35, -0.03f, weight = FontWeight.Bold)
    val pageTitle = style(24, 30, -0.02f, weight = FontWeight.SemiBold)
    val metricLg = style(24, 29, -0.02f, metric = true, weight = FontWeight.SemiBold)
    val metricMd = style(19, 24, -0.015f, metric = true, weight = FontWeight.SemiBold)
    val sectionHeading = style(16, 22, -0.01f, weight = FontWeight.SemiBold)
    val body = style(14, 20, weight = FontWeight.Normal)
    val bodyTabular = style(14, 20, metric = true, weight = FontWeight.Normal)
    val sub = style(13, 19, weight = FontWeight.Normal)
    val subTabular = style(13, 19, metric = true, weight = FontWeight.Normal)
    val caption = style(12, 17, weight = FontWeight.Normal)
    val captionTabular = style(12, 17, metric = true, weight = FontWeight.Normal)
    val indexLabel = style(12, 16, 0.01f, weight = FontWeight.SemiBold)
    val badgeLabel = style(12, 16, 0.01f, metric = true, weight = FontWeight.SemiBold)
    val monoLabel = style(12, 16, 0.02f, metric = true, weight = FontWeight.SemiBold, family = FontFamily.Monospace)
}

internal object HealthLayout {
    // 4/8dp spacing scale
    val space1 = 4.dp
    val space2 = 8.dp
    val space3 = 12.dp
    val space4 = 16.dp
    val space5 = 20.dp
    val space6 = 24.dp
    val space8 = 32.dp
    val space10 = 40.dp
    val space12 = 48.dp

    // Signature opposing chamfers (xs/sm/md/lg = 5/7/8/9dp)
    val chamferXs = 5.dp
    val chamferSm = 7.dp
    val chamferMd = 8.dp
    val chamferLg = 9.dp
    val smallCut = chamferSm
    val panelCut = chamferMd
    val actionCut = chamferLg

    // Corner radii
    val radiusXs = 4.dp
    val radiusSm = 8.dp
    val radiusMd = 12.dp
    val radiusLg = 16.dp
    val radiusXl = 24.dp
    val pill = CircleShape

    // Borders & dividers
    val hairline = 1.dp

    // Touch targets, Material 3 bottom bar & guaranteed bottom clearance (>=16dp, 20dp target)
    val minTouchTarget = 48.dp
    val indicatorWidth = 54.dp
    val indicatorHeight = 28.dp
    val pixelNavBarHeight = 70.dp
    val pixelSafeBottom = 18.dp
    val minBottomClearance = 16.dp
    val targetBottomClearance = 20.dp
    val scrollBottomClearance = targetBottomClearance

    // Responsive & accessibility scaling breakpoints
    val narrowStackBreakpoint = 396.dp
    const val highFontScaleThreshold = 1.5f
    val dayRailColumnWidth = 56.dp
    val dayRailNodeSize = 10.dp
    val dayRailStrokeWidth = 1.5.dp

    // Wide / Duo split layout constants
    val duoBreakpoint = 720.dp
    val duoMaxWidth = 1180.dp
    val duoLeadingFraction = 0.45f
    val duoTrailingFraction = 0.55f
    val duoDividerWidth = 0.7.dp
}

/**
 * Motion budget capped strictly under 200ms (`micro=120`, `standard=180`, `max=195`, `reducedMotion=0`).
 */
internal object HealthMotion {
    const val micro = 120
    const val standard = 180
    const val max = 195
    const val reducedMotion = 0

    // Backward-compatible aliases
    const val quick = micro
    const val maximum = max

    val standardEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    fun durationMillis(reduced: Boolean, duration: Int = standard): Int =
        if (reduced) reducedMotion else duration.coerceIn(0, max)

    fun <T> transition(reduced: Boolean, duration: Int = standard): TweenSpec<T> =
        tween(durationMillis(reduced, duration), easing = standardEasing)
}
