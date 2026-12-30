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
import app.hearthfit.android.ui.theme.TabularFontFeatureSettings

/**
 * Semantic status tone shared by pills, chips, plates, and banners across Health v2.
 */
internal enum class HealthTone {
    Neutral,
    Info,
    Success,
    Caution,
    Danger,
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
 * Calibrated horizontal baseline vernier colors (replaces circular readiness gauges).
 */
@Immutable
internal data class HorizonColors(
    val track: Color,
    val trackBorder: Color,
    val iqrFill: Color,
    val iqrBorder: Color,
    val tick: Color,
    val tickMajor: Color,
    val median: Color,
    val cursorGlow: Color,
    val cursorRing: Color,
)

/**
 * Blue Steel + Horizon Vernier + Strength-Aware Strain + HRV SDNN/RMSSD + Material 3
 * color tokens synced verbatim with Health v2 tokens for both Dark and Light themes.
 */
@Immutable
internal class HealthColors(val brand: HearthColors) {
    private val dark = brand.isDark
    private fun tone(darkColor: Long, lightColor: Long) = Color(if (dark) darkColor else lightColor)

    // ---- Subtle Interactive & Elevation Surfaces ----
    val surfaceHover = tone(0xFF1B2738, 0xFFF7FAFD)
    val raisedHover = tone(0xFF28374E, 0xFFD8E5F3)
    val scrim = if (dark) Color(0xFF04080F).copy(alpha = 0.68f) else Color(0xFF101925).copy(alpha = 0.48f)

    // ---- Horizon Band / Telemetry Vernier ----
    val horizon = HorizonColors(
        track = tone(0xFF1B2738, 0xFFE4EDF7),
        trackBorder = tone(0xFF2C3D54, 0xFFC4D4E5),
        iqrFill = brand.accent.copy(alpha = if (dark) 0.17f else 0.14f),
        iqrBorder = brand.accent.copy(alpha = if (dark) 0.42f else 0.36f),
        tick = tone(0xFF445974, 0xFFAFC1D4),
        tickMajor = tone(0xFF687F9C, 0xFF7B91A8),
        median = tone(0xFFF4F8FF, 0xFF101925),
        cursorGlow = brand.accent.copy(alpha = if (dark) 0.24f else 0.18f),
        cursorRing = tone(0xFF0B111B, 0xFFFFFFFF),
    )

    val horizonTrack: Color get() = horizon.track
    val horizonTrackBorder: Color get() = horizon.trackBorder
    val horizonIqrFill: Color get() = horizon.iqrFill
    val horizonIqrBorder: Color get() = horizon.iqrBorder
    val horizonTick: Color get() = horizon.tick
    val horizonTickMajor: Color get() = horizon.tickMajor
    val horizonMedian: Color get() = horizon.median
    val horizonCursorGlow: Color get() = horizon.cursorGlow
    val horizonCursorRing: Color get() = horizon.cursorRing

    // ---- Sleep Stages ----
    val sleepDeep = tone(0xFF5B8EF4, 0xFF1D4ED8)
    val sleepRem = brand.pull
    val sleepCore = brand.accent
    val sleepAwake = brand.legs

    // ---- Readiness Bands (low is calm amber, never alarm red) ----
    private fun readiness(color: Color, fill: Float, stroke: Float) =
        ReadinessColors(color, color.copy(alpha = fill), color.copy(alpha = stroke))

    val high = readiness(brand.success, if (dark) 0.12f else 0.09f, if (dark) 0.30f else 0.26f)
    val moderate = readiness(brand.accent, if (dark) 0.12f else 0.09f, if (dark) 0.32f else 0.26f)
    val low = readiness(brand.caution, if (dark) 0.12f else 0.09f, if (dark) 0.34f else 0.28f)
    val unavailable = readiness(brand.control, if (dark) 0.14f else 0.11f, if (dark) 0.30f else 0.28f)

    // ---- Status / Pill / Banner Tones ----
    val neutral = ToneColors(
        foreground = brand.secondary,
        surface = brand.control.copy(alpha = if (dark) 0.14f else 0.11f),
        border = brand.control.copy(alpha = if (dark) 0.30f else 0.28f),
    )
    val info = ToneColors(
        foreground = brand.accent,
        surface = brand.accent.copy(alpha = if (dark) 0.12f else 0.09f),
        border = brand.accent.copy(alpha = if (dark) 0.32f else 0.28f),
    )
    val successTone = ToneColors(
        foreground = brand.success,
        surface = brand.success.copy(alpha = if (dark) 0.12f else 0.09f),
        border = brand.success.copy(alpha = if (dark) 0.30f else 0.26f),
    )
    val cautionTone = ToneColors(
        foreground = brand.caution,
        surface = brand.caution.copy(alpha = if (dark) 0.12f else 0.09f),
        border = brand.caution.copy(alpha = if (dark) 0.34f else 0.28f),
    )
    val dangerTone = ToneColors(
        foreground = brand.danger,
        surface = brand.danger.copy(alpha = if (dark) 0.12f else 0.09f),
        border = brand.danger.copy(alpha = if (dark) 0.32f else 0.26f),
    )
    val onCaution = Color(0xFF141008)

    fun toneColors(tone: HealthTone): ToneColors = when (tone) {
        HealthTone.Neutral -> neutral
        HealthTone.Info -> info
        HealthTone.Success -> successTone
        HealthTone.Caution -> cautionTone
        HealthTone.Danger -> dangerTone
    }

    // ---- Strength-Aware Linear Strain ----
    val strainStrength = brand.accent
    val strainCardio = brand.pull
    val strainSteps = brand.success
    val strainLoad = brand.accent
    val strainBaseline = brand.text
    val strainTrack = tone(0xFF1E2C3E, 0xFFDCE6F1)

    // ---- Vitals & Trend Bands (SDNN and RMSSD kept strictly separate) ----
    val hrvSdnn = brand.success
    val hrvRmssd = brand.accent
    val rhr = brand.pull
    val baselineBand = brand.accent.copy(alpha = if (dark) 0.12f else 0.10f)
    val baselineBandStroke = brand.accent.copy(alpha = if (dark) 0.28f else 0.26f)

    // ---- Material 3 Surface & Navigation Tokens (100% Opaque Chrome) ----
    val m3SurfaceContainerLow = tone(0xFF121B28, 0xFFEBF1F8)
    val m3SurfaceContainer = tone(0xFF172233, 0xFFE3ECF6)
    val m3SurfaceContainerHigh = tone(0xFF1E2C41, 0xFFD9E5F2)
    val m3PrimaryContainer = tone(0xFF163956, 0xFFCEE5FC)
    val m3OnPrimaryContainer = tone(0xFFC6ECFF, 0xFF063A6D)
    val m3SecondaryContainer = tone(0xFF223247, 0xFFDCE7F3)
    val m3OnSecondaryContainer = tone(0xFFD5E4F7, 0xFF1C3147)
    val m3OutlineVariant = tone(0xFF32445C, 0xFFBACAE0)
    val tabBarBg = tone(0xFF0B111B, 0xFFF0F4F8)
    val m3NavBg = tone(0xFF121B28, 0xFFE6EDF6)
    val m3PillBg = brand.accent.copy(alpha = if (dark) 0.20f else 0.15f)
    val m3PillFg = brand.accent

    // ---- Backward-Compatible Aliases (used by RootView & existing callers) ----
    val hrv: Color get() = hrvSdnn
    val restingHeartRate: Color get() = rhr
    val gaugeTrack: Color get() = strainTrack
    val gaugeTick: Color get() = horizon.tick
    val navigation: Color get() = m3NavBg
    val indicator: Color get() = m3PillBg
}

@Composable
internal fun rememberHealthColors(): HealthColors {
    val brand = Brand.colors
    return remember(brand) { HealthColors(brand) }
}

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

    val heroMetric = style(44, 48, -0.03f, metric = true)
    val pageTitle = style(24, 30, -0.02f)
    val metricLg = style(26, 30, -0.02f, metric = true)
    val metricMd = style(20, 24, -0.015f, metric = true)
    val sectionHeading = style(16, 22, -0.01f)
    val body = style(14, 20, weight = FontWeight.Normal)
    val bodyTabular = style(14, 20, metric = true, weight = FontWeight.Normal)
    val sub = style(13, 18, weight = FontWeight.Normal)
    val subTabular = style(13, 18, metric = true, weight = FontWeight.Normal)
    val caption = style(12, 16, weight = FontWeight.Normal)
    val captionTabular = style(12, 16, metric = true, weight = FontWeight.Normal)
    val indexLabel = style(11, 14, 0.06f, family = FontFamily.Monospace)
    val microLabel = style(10, 14, 0.04f, metric = true, family = FontFamily.Monospace)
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
    val radiusSmall = radiusXs
    val radiusMedium = radiusSm
    val radiusLarge = radiusMd
    val radiusExtraLarge = radiusLg
    val pill = CircleShape

    // Borders & dividers
    val hairline = 1.dp

    // Material 3 navigation bar & guaranteed bottom clearance (>=16dp above nav bar)
    val minTouchTarget = 48.dp
    val indicatorWidth = 54.dp
    val indicatorHeight = 28.dp
    val pixelNavBarHeight = 68.dp
    val pixelSafeBottom = 16.dp
    val minBottomClearance = 16.dp
    val scrollBottomClearance = 24.dp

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
