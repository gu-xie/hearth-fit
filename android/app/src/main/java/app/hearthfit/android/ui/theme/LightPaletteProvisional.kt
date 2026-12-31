package app.hearthfit.android.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * PROVISIONAL light palette tokens for Android.
 *
 * Derived from the Blue Steel design tokens (`design/brand/palettes.json`) as a
 * Phase 1 placeholder. All light-theme color values for Brand and Health v5 are
 * isolated in this single file so final light palette tokens can drop in without
 * code changes elsewhere.
 */
@Immutable
data class ProvisionalLightHealthTokens(
    val surfaceHover: Color,
    val raisedHover: Color,
    val scrim: Color,
    val dayRailSpine: Color,
    val dayRailNodeMuted: Color,
    val bedtimeTokenFg: Color,
    val scaleTrack: Color,
    val scaleTrackBorder: Color,
    val scaleTick: Color,
    val scaleTickMajor: Color,
    val usualMidpoint: Color,
    val cursorRing: Color,
    val sleepDeep: Color,
    val nightEmpty: Color,
    val nightEmptyBorder: Color,
    val onCaution: Color,
    val dailyActivityLoadTrack: Color,
    val m3SurfaceContainerLow: Color,
    val m3SurfaceContainer: Color,
    val m3SurfaceContainerHigh: Color,
    val m3PrimaryContainer: Color,
    val m3OnPrimaryContainer: Color,
    val m3SecondaryContainer: Color,
    val m3OnSecondaryContainer: Color,
    val m3OutlineVariant: Color,
    val tabBarBg: Color,
    val m3NavBg: Color,
)

object LightPaletteProvisional {
    val brandColors = HearthColors(
        canvas = Color(0xFFF0F4F8),
        surface = Color(0xFFFFFFFF),
        raised = Color(0xFFE4EDF7),
        text = Color(0xFF101925),
        secondary = Color(0xFF4E6073),
        separator = Color(0xFFD1DCE7),
        control = Color(0xFF63768B),
        accent = Color(0xFF0964BB),
        onAccent = Color(0xFFFFFFFF),
        success = Color(0xFF0A7156),
        caution = Color(0xFF87520B),
        danger = Color(0xFFAF2E42),
        push = Color(0xFF0964BB),
        pull = Color(0xFF6851B7),
        legs = Color(0xFF9E511C),
        isDark = false,
    )

    val health = ProvisionalLightHealthTokens(
        surfaceHover = Color(0xFFF7FAFD),
        raisedHover = Color(0xFFD8E5F3),
        scrim = Color(0xFF101925).copy(alpha = 0.48f),
        dayRailSpine = Color(0xFFC5D3E2),
        dayRailNodeMuted = Color(0xFF7C90A6),
        bedtimeTokenFg = Color(0xFF543D9E),
        scaleTrack = Color(0xFFE4EDF7),
        scaleTrackBorder = Color(0xFFC4D4E5),
        scaleTick = Color(0xFFAFC1D4),
        scaleTickMajor = Color(0xFF7B91A8),
        usualMidpoint = Color(0xFF101925),
        cursorRing = Color(0xFFFFFFFF),
        sleepDeep = Color(0xFF1D4ED8),
        nightEmpty = Color(0xFFE4EDF7),
        nightEmptyBorder = Color(0xFF9CB2C9),
        onCaution = Color(0xFFFFFFFF),
        dailyActivityLoadTrack = Color(0xFFDCE6F1),
        m3SurfaceContainerLow = Color(0xFFEBF1F8),
        m3SurfaceContainer = Color(0xFFE3ECF6),
        m3SurfaceContainerHigh = Color(0xFFD9E5F2),
        m3PrimaryContainer = Color(0xFFCEE5FC),
        m3OnPrimaryContainer = Color(0xFF063A6D),
        m3SecondaryContainer = Color(0xFFDCE7F3),
        m3OnSecondaryContainer = Color(0xFF1C3147),
        m3OutlineVariant = Color(0xFFBACAE0),
        tabBarBg = Color(0xFFF0F4F8),
        m3NavBg = Color(0xFFE6EDF6),
    )
}
