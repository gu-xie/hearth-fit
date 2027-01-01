package app.hearthfit.android.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import app.hearthfit.android.ui.health.HealthColors
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Token-level WCAG 2.1 AA contrast suite matching `CONTRAST.md` (Issue #86):
 * Both Refined Light and Blue Steel Dark must pass all 95 Android & Movement Demo
 * pairs (4.5:1 body text, 3.0:1 UI/chart marks, 1.5:1 adjacent chart stages) with
 * ZERO allowlist.
 */
class ThemePaletteContrastTest {
    private data class ContrastCheck(
        val id: String,
        val foreground: Color,
        val background: Color,
        val minimum: Double,
    )

    private fun linearize(channel: Double): Double =
        if (channel <= 0.03928) channel / 12.92 else ((channel + 0.055) / 1.055).pow(2.4)

    private fun relativeLuminance(color: Color): Double =
        0.2126 * linearize(color.red.toDouble()) +
            0.7152 * linearize(color.green.toDouble()) +
            0.0722 * linearize(color.blue.toDouble())

    private fun contrastRatio(foreground: Color, background: Color): Double {
        val opaqueBg = if (background.alpha < 1f) background.compositeOver(Color.White) else background
        val resolvedFg = if (foreground.alpha < 1f) foreground.compositeOver(opaqueBg) else foreground
        val l1 = max(relativeLuminance(resolvedFg), relativeLuminance(opaqueBg))
        val l2 = min(relativeLuminance(resolvedFg), relativeLuminance(opaqueBg))
        return (l1 + 0.05) / (l2 + 0.05)
    }

    private fun checksFor(brand: HearthColors): List<ContrastCheck> {
        val health = HealthColors(brand)
        return listOf(
            // --- Core Brand: Body Text (4.5:1) ---
            ContrastCheck("Brand: Primary text on canvas", brand.text, brand.canvas, 4.5),
            ContrastCheck("Brand: Primary text on surface", brand.text, brand.surface, 4.5),
            ContrastCheck("Brand: Primary text on raised", brand.text, brand.raised, 4.5),
            ContrastCheck("Brand: Secondary / IndexLabel on canvas", brand.secondary, brand.canvas, 4.5),
            ContrastCheck("Brand: Secondary / IndexLabel on surface", brand.secondary, brand.surface, 4.5),
            ContrastCheck("Brand: Secondary / IndexLabel on raised", brand.secondary, brand.raised, 4.5),
            ContrastCheck("Brand: Control label/icon on surface", brand.control, brand.surface, 4.5),
            ContrastCheck("Brand: Control label/icon on canvas", brand.control, brand.canvas, 4.5),
            ContrastCheck("Brand: Control label/icon on raised", brand.control, brand.raised, 4.5),
            ContrastCheck("Brand: Accent link/action on canvas", brand.accent, brand.canvas, 4.5),
            ContrastCheck("Brand: Accent link/action on surface", brand.accent, brand.surface, 4.5),
            ContrastCheck("Brand: Accent link/action on raised", brand.accent, brand.raised, 4.5),
            ContrastCheck("Brand: Primary button text (onAccent on accent)", brand.onAccent, brand.accent, 4.5),
            ContrastCheck("Brand: Success text on canvas", brand.success, brand.canvas, 4.5),
            ContrastCheck("Brand: Success text on surface", brand.success, brand.surface, 4.5),
            ContrastCheck("Brand: Success text on raised", brand.success, brand.raised, 4.5),
            ContrastCheck("Brand: Caution text on canvas", brand.caution, brand.canvas, 4.5),
            ContrastCheck("Brand: Caution text on surface", brand.caution, brand.surface, 4.5),
            ContrastCheck("Brand: Caution text on raised", brand.caution, brand.raised, 4.5),
            ContrastCheck("Brand: Caution button text (onCaution on caution)", health.onCaution, brand.caution, 4.5),
            ContrastCheck("Brand: Danger text on canvas", brand.danger, brand.canvas, 4.5),
            ContrastCheck("Brand: Danger text on surface", brand.danger, brand.surface, 4.5),
            ContrastCheck("Brand: Danger text on raised", brand.danger, brand.raised, 4.5),
            ContrastCheck("Brand: Split Push tint on surface", brand.push, brand.surface, 4.5),
            ContrastCheck("Brand: Split Pull tint on surface", brand.pull, brand.surface, 4.5),
            ContrastCheck("Brand: Split Legs tint on surface", brand.legs, brand.surface, 4.5),
            ContrastCheck("Brand: Split Pull tint on raised", brand.pull, brand.raised, 4.5),
            ContrastCheck("Brand: Split Legs tint on raised", brand.legs, brand.raised, 4.5),

            // --- Subtle Surfaces & Semantic Badges (alpha composited over surface) ---
            ContrastCheck("Badges: Accent text on accentSubtle / surface", brand.accent, health.info.surface.compositeOver(brand.surface), 4.5),
            ContrastCheck("Badges: Success text on successSubtle / surface", brand.success, health.successTone.surface.compositeOver(brand.surface), 4.5),
            ContrastCheck("Badges: Caution text on cautionSubtle / surface", brand.caution, health.cautionTone.surface.compositeOver(brand.surface), 4.5),
            ContrastCheck("Badges: Danger text on dangerSubtle / surface", brand.danger, health.dangerTone.surface.compositeOver(brand.surface), 4.5),
            ContrastCheck("Badges: Secondary text on neutralSubtle / surface", brand.secondary, health.neutral.surface.compositeOver(brand.surface), 4.5),
            ContrastCheck("Badges: Unavailable readiness text on unavailableSurface / surface", health.unavailable.foreground, health.unavailable.surface.compositeOver(brand.surface), 4.5),
            ContrastCheck("Badges: High readiness badge text on highSurface / surface", health.high.foreground, health.high.surface.compositeOver(brand.surface), 4.5),
            ContrastCheck("Badges: Steady readiness badge text on moderateSurface / surface", health.moderate.foreground, health.moderate.surface.compositeOver(brand.surface), 4.5),
            ContrastCheck("Badges: Lower readiness badge text on lowSurface / surface", health.low.foreground, health.low.surface.compositeOver(brand.surface), 4.5),
            ContrastCheck("Badges: Accent border on surface", health.info.border.compositeOver(brand.surface), brand.surface, 3.0),
            ContrastCheck("Badges: Success border on surface", health.successTone.border.compositeOver(brand.surface), brand.surface, 3.0),
            ContrastCheck("Badges: Caution border on surface", health.cautionTone.border.compositeOver(brand.surface), brand.surface, 3.0),
            ContrastCheck("Badges: Danger border on surface", health.dangerTone.border.compositeOver(brand.surface), brand.surface, 3.0),
            ContrastCheck("Badges: Neutral border on surface", health.neutral.border.compositeOver(brand.surface), brand.surface, 3.0),

            // --- Day Rail & Bedtime ---
            ContrastCheck("Day Rail: Rail spine on canvas", health.dayRail.rail, brand.canvas, 3.0),
            ContrastCheck("Day Rail: Active node on canvas", health.dayRail.node, brand.canvas, 3.0),
            ContrastCheck("Day Rail: Muted node on canvas", health.dayRail.nodeMuted, brand.canvas, 3.0),
            ContrastCheck("Day Rail: NOW indicator & label on canvas", health.dayRail.now, brand.canvas, 4.5),
            ContrastCheck("Day Rail: NOW horizontal rule on canvas", health.dayRail.nowLine.compositeOver(brand.canvas), brand.canvas, 3.0),
            ContrastCheck("Day Rail: Bedtime token text on bedtimeTokenBg / surface", health.dayRail.bedtimeTokenFg, health.dayRail.bedtimeTokenBg.compositeOver(brand.surface), 4.5),
            ContrastCheck("Day Rail: Bedtime token border on surface", health.dayRail.bedtimeTokenBorder.compositeOver(brand.surface), brand.surface, 3.0),
            ContrastCheck("Day Rail: Travel banner text on travelBg / surface", brand.accent, health.travelBg.compositeOver(brand.surface), 4.5),
            ContrastCheck("Day Rail: Travel banner border on surface", health.travelBorder.compositeOver(brand.surface), brand.surface, 3.0),

            // --- Readiness Scale & First Week ---
            ContrastCheck("Scale: Scale track border on surface", health.scale.trackBorder, brand.surface, 3.0),
            ContrastCheck("Scale: Usual range border on scaleTrack", health.scale.usualRangeBorder.compositeOver(health.scale.track), health.scale.track, 3.0),
            ContrastCheck("Scale: Major tick on scaleTrack", health.scale.tickMajor, health.scale.track, 3.0),
            ContrastCheck("Scale: Usual midpoint line on usualRangeFill / scaleTrack", health.scale.usualMidpoint, health.scale.usualRangeFill.compositeOver(health.scale.track), 3.0),
            ContrastCheck("Scale: Empty night block border on surface", health.nightEmptyBorder, brand.surface, 3.0),
            ContrastCheck("Scale: Filled night block on surface", health.nightFilled, brand.surface, 3.0),

            // --- Charts: Sleep, Activity Load, Heart/HRV/RHR ---
            ContrastCheck("Charts: Sleep Deep bar on surface", health.sleep.deep, brand.surface, 3.0),
            ContrastCheck("Charts: Sleep Core bar on surface", health.sleep.core, brand.surface, 3.0),
            ContrastCheck("Charts: Sleep REM bar on surface", health.sleep.rem, brand.surface, 3.0),
            ContrastCheck("Charts: Sleep Awake bar on surface", health.sleep.awake, brand.surface, 3.0),
            ContrastCheck("Charts: Adjacent sleep: Deep vs Core", health.sleep.deep, health.sleep.core, 1.5),
            ContrastCheck("Charts: Adjacent sleep: Core vs REM", health.sleep.core, health.sleep.rem, 1.5),
            ContrastCheck("Charts: Adjacent sleep: REM vs Awake", health.sleep.rem, health.sleep.awake, 1.5),
            ContrastCheck("Charts: Activity Load: Lifting on surface", health.dailyActivityLoad.lifting, brand.surface, 3.0),
            ContrastCheck("Charts: Activity Load: Cardio on surface", health.dailyActivityLoad.cardio, brand.surface, 3.0),
            ContrastCheck("Charts: Activity Load: Steps on surface", health.dailyActivityLoad.steps, brand.surface, 3.0),
            ContrastCheck("Charts: Adjacent load: Lifting vs Cardio", health.dailyActivityLoad.lifting, health.dailyActivityLoad.cardio, 1.5),
            ContrastCheck("Charts: Adjacent load: Cardio vs Steps", health.dailyActivityLoad.cardio, health.dailyActivityLoad.steps, 1.5),
            ContrastCheck("Charts: Activity Load average marker on loadTrack", health.dailyActivityLoad.averageMarker, health.dailyActivityLoad.track, 3.0),
            ContrastCheck("Charts: HRV (Apple Watch SDNN) line on surface", health.hrvSdnn, brand.surface, 3.0),
            ContrastCheck("Charts: HRV (Fitbit RMSSD) line on surface", health.hrvRmssd, brand.surface, 3.0),
            ContrastCheck("Charts: RHR line on surface", health.rhr, brand.surface, 3.0),
            ContrastCheck("Charts: HRV/RHR usual-range stroke on surface", health.baselineBandStroke.compositeOver(brand.surface), brand.surface, 3.0),

            // --- Android Material 3 Chrome ---
            ContrastCheck("Android M3: M3 active nav pill fg on m3PillBg / m3NavBg", health.m3PillFg, health.m3PillBg.compositeOver(health.m3NavBg), 4.5),
            ContrastCheck("Android M3: M3 inactive nav label (secondary) on m3NavBg", brand.secondary, health.m3NavBg, 4.5),
            ContrastCheck("Android M3: M3 onPrimaryContainer on m3PrimaryContainer", health.m3OnPrimaryContainer, health.m3PrimaryContainer, 4.5),
            ContrastCheck("Android M3: M3 onSecondaryContainer on m3SecondaryContainer", health.m3OnSecondaryContainer, health.m3SecondaryContainer, 4.5),

            // --- Additional Brand / Badge & 3D Movement Demo Checks (v2 CONTRAST.md) ---
            ContrastCheck("Brand: Control outline on raisedHover", brand.control, health.raisedHover, 3.0),
            ContrastCheck("Badges: Unavailable readiness text on unavailableSurface / canvas", health.unavailable.foreground, health.unavailable.surface.compositeOver(brand.canvas), 4.5),
            ContrastCheck("Movement demo: Demo overlay text", brand.text, brand.surface, 4.5),
            ContrastCheck("Movement demo: Demo overlay secondary text", brand.secondary, brand.surface, 4.5),
            ContrastCheck("Movement demo: Demo fallback icon on studio", brand.secondary, brand.raised, 3.0),
            ContrastCheck("Movement demo: Push phase label on overlay", brand.push, brand.surface, 4.5),
            ContrastCheck("Movement demo: Push trace on studio", brand.push, brand.raised, 3.0),
            ContrastCheck("Movement demo: Push progress on progress track", brand.push, brand.surface, 3.0),
            ContrastCheck("Movement demo: Pull phase label on overlay", brand.pull, brand.surface, 4.5),
            ContrastCheck("Movement demo: Pull trace on studio", brand.pull, brand.raised, 3.0),
            ContrastCheck("Movement demo: Pull progress on progress track", brand.pull, brand.surface, 3.0),
            ContrastCheck("Movement demo: Legs phase label on overlay", brand.legs, brand.surface, 4.5),
            ContrastCheck("Movement demo: Legs trace on studio", brand.legs, brand.raised, 3.0),
            ContrastCheck("Movement demo: Legs progress on progress track", brand.legs, brand.surface, 3.0),
            ContrastCheck("Movement demo: Core phase label on overlay", brand.success, brand.surface, 4.5),
            ContrastCheck("Movement demo: Core trace on studio", brand.success, brand.raised, 3.0),
            ContrastCheck("Movement demo: Core progress on progress track", brand.success, brand.surface, 3.0),
        )
    }

    @Test
    fun refinedLightPaletteMeetsWcagAaContrastWithZeroExceptions() {
        assertSame(LightPaletteProvisional.brandColors, LightHearthColors)
        val checks = checksFor(LightHearthColors)
        assertEquals(95, checks.size)
        for (check in checks) {
            val ratio = contrastRatio(check.foreground, check.background)
            assertTrue(
                "Light token pair '${check.id}' contrast ${"%.2f".format(ratio)}:1 is below ${check.minimum}:1",
                ratio >= check.minimum,
            )
        }
    }

    @Test
    fun darkPaletteMeetsWcagAaContrastWithZeroExceptions() {
        val checks = checksFor(DarkHearthColors)
        assertEquals(95, checks.size)
        for (check in checks) {
            val ratio = contrastRatio(check.foreground, check.background)
            assertTrue(
                "Dark token pair '${check.id}' contrast ${"%.2f".format(ratio)}:1 is below ${check.minimum}:1",
                ratio >= check.minimum,
            )
        }
    }

    @Test
    fun sleepRemAndActivityCardioUseDedicatedTokensIndependentOfPull() {
        val darkHealth = HealthColors(DarkHearthColors)
        assertEquals(Color(0xFFBCA6FF), DarkHearthColors.pull)
        assertEquals(Color(0xFFA592E0), darkHealth.sleep.rem)
        assertEquals(Color(0xFFA592E0), darkHealth.dailyActivityLoad.cardio)
        assertNotEquals(DarkHearthColors.pull, darkHealth.sleep.rem)
        assertNotEquals(DarkHearthColors.pull, darkHealth.dailyActivityLoad.cardio)

        val lightHealth = HealthColors(LightHearthColors)
        assertEquals(Color(0xFF5E46B0), LightHearthColors.pull)
        assertEquals(Color(0xFF5B3DA6), lightHealth.sleep.rem)
        assertEquals(Color(0xFF825EE0), lightHealth.dailyActivityLoad.cardio)
        assertNotEquals(LightHearthColors.pull, lightHealth.sleep.rem)
        assertNotEquals(LightHearthColors.pull, lightHealth.dailyActivityLoad.cardio)
    }

    @Test
    fun appAppearanceStorageAndSystemResolution() {
        assertEquals(AppAppearance.System, AppAppearance.fromStorage(null))
        assertEquals(AppAppearance.System, AppAppearance.fromStorage("unknown"))
        assertEquals(AppAppearance.Light, AppAppearance.fromStorage("light"))
        assertEquals(AppAppearance.Dark, AppAppearance.fromStorage("DARK"))

        assertTrue(AppAppearance.System.resolvesDark(systemIsDark = true))
        assertFalse(AppAppearance.System.resolvesDark(systemIsDark = false))
        assertFalse(AppAppearance.Light.resolvesDark(systemIsDark = true))
        assertFalse(AppAppearance.Light.resolvesDark(systemIsDark = false))
        assertTrue(AppAppearance.Dark.resolvesDark(systemIsDark = false))
        assertTrue(AppAppearance.Dark.resolvesDark(systemIsDark = true))
    }
}
