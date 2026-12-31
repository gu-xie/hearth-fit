package app.hearthfit.android.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import app.hearthfit.android.ui.health.HealthColors
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Token-level WCAG 2.1 AA contrast enforcement (Issue #86 criterion 3):
 * - Body text pairs: >= 4.5:1
 * - Large text, UI controls, icons, and chart indicators: >= 3.0:1
 */
class ThemePaletteContrastTest {
    private data class ContrastCheck(
        val label: String,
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
            // Body text >= 4.5:1 across primary surfaces
            ContrastCheck("text on canvas", brand.text, brand.canvas, 4.5),
            ContrastCheck("text on surface", brand.text, brand.surface, 4.5),
            ContrastCheck("text on raised", brand.text, brand.raised, 4.5),
            ContrastCheck("text on surfaceHover", brand.text, health.surfaceHover, 4.5),
            ContrastCheck("text on raisedHover", brand.text, health.raisedHover, 4.5),
            ContrastCheck("secondary on canvas", brand.secondary, brand.canvas, 4.5),
            ContrastCheck("secondary on surface", brand.secondary, brand.surface, 4.5),
            ContrastCheck("secondary on raised", brand.secondary, brand.raised, 4.5),

            // Icons & interactive controls >= 3.0:1
            ContrastCheck("control on canvas", brand.control, brand.canvas, 3.0),
            ContrastCheck("control on surface", brand.control, brand.surface, 3.0),
            ContrastCheck("control on raised", brand.control, brand.raised, 3.0),
            ContrastCheck("control on tabBarBg", brand.control, health.tabBarBg, 3.0),
            ContrastCheck("control on m3NavBg", brand.control, health.m3NavBg, 3.0),
            ContrastCheck("accent on tabBarBg", brand.accent, health.tabBarBg, 4.5),
            ContrastCheck("accent on m3NavBg", brand.accent, health.m3NavBg, 4.5),

            // Semantic actions & status text >= 4.5:1
            ContrastCheck("accent on canvas", brand.accent, brand.canvas, 4.5),
            ContrastCheck("accent on surface", brand.accent, brand.surface, 4.5),
            ContrastCheck("accent on raised", brand.accent, brand.raised, 4.5),
            ContrastCheck("onAccent on accent", brand.onAccent, brand.accent, 4.5),
            ContrastCheck("onAccent on danger", brand.onAccent, brand.danger, 4.5),
            ContrastCheck("onCaution on caution", health.onCaution, brand.caution, 4.5),
            ContrastCheck("success on canvas", brand.success, brand.canvas, 4.5),
            ContrastCheck("success on surface", brand.success, brand.surface, 4.5),
            ContrastCheck("caution on canvas", brand.caution, brand.canvas, 4.5),
            ContrastCheck("caution on surface", brand.caution, brand.surface, 4.5),
            ContrastCheck("danger on canvas", brand.danger, brand.canvas, 4.5),
            ContrastCheck("danger on surface", brand.danger, brand.surface, 4.5),

            // Training group labels on surface >= 4.5:1
            ContrastCheck("push on surface", brand.push, brand.surface, 4.5),
            ContrastCheck("pull on surface", brand.pull, brand.surface, 4.5),
            ContrastCheck("legs on surface", brand.legs, brand.surface, 4.5),

            // Material 3 containers >= 4.5:1
            ContrastCheck("m3OnPrimaryContainer on m3PrimaryContainer", health.m3OnPrimaryContainer, health.m3PrimaryContainer, 4.5),
            ContrastCheck("m3OnSecondaryContainer on m3SecondaryContainer", health.m3OnSecondaryContainer, health.m3SecondaryContainer, 4.5),

            // Tinted badges & pills composited over surface >= 4.5:1
            ContrastCheck("readiness high on high surface", health.high.foreground, health.high.surface.compositeOver(brand.surface), 4.5),
            ContrastCheck("readiness steady on steady surface", health.steady.foreground, health.steady.surface.compositeOver(brand.surface), 4.5),
            ContrastCheck("readiness lower on lower surface", health.lower.foreground, health.lower.surface.compositeOver(brand.surface), 4.5),
            ContrastCheck("neutral tone fg on neutral surface", health.neutral.foreground, health.neutral.surface.compositeOver(brand.surface), 4.5),
            ContrastCheck("info tone fg on info surface", health.info.foreground, health.info.surface.compositeOver(brand.surface), 4.5),
            ContrastCheck("danger tone fg on danger surface", health.dangerTone.foreground, health.dangerTone.surface.compositeOver(brand.surface), 4.5),
            ContrastCheck("bedtimeTokenFg on bedtimeTokenBg", health.dayRail.bedtimeTokenFg, health.dayRail.bedtimeTokenBg.compositeOver(brand.surface), 4.5),

            // Charts & graphic indicators >= 3.0:1
            ContrastCheck("sleepDeep on surface", health.sleep.deep, brand.surface, 3.0),
            ContrastCheck("sleepRem on surface", health.sleep.rem, brand.surface, 3.0),
            ContrastCheck("sleepCore on surface", health.sleep.core, brand.surface, 3.0),
            ContrastCheck("sleepAwake on surface", health.sleep.awake, brand.surface, 3.0),
            ContrastCheck("hrvSdnn on surface", health.hrvSdnn, brand.surface, 3.0),
            ContrastCheck("hrvRmssd on surface", health.hrvRmssd, brand.surface, 3.0),
            ContrastCheck("rhr on surface", health.rhr, brand.surface, 3.0),
            ContrastCheck("loadLifting on loadTrack", health.dailyActivityLoad.lifting, health.dailyActivityLoad.track, 3.0),
            ContrastCheck("loadCardio on loadTrack", health.dailyActivityLoad.cardio, health.dailyActivityLoad.track, 3.0),
            ContrastCheck("loadSteps on loadTrack", health.dailyActivityLoad.steps, health.dailyActivityLoad.track, 3.0),
            ContrastCheck("usualMidpoint on scaleTrack", health.scale.usualMidpoint, health.scale.track, 3.0),
            ContrastCheck("dayRail.now on canvas", health.dayRail.now, brand.canvas, 3.0),
        )
    }

    @Test
    fun darkPaletteMeetsWcagAaContrast() {
        for (check in checksFor(DarkHearthColors)) {
            val ratio = contrastRatio(check.foreground, check.background)
            assertTrue(
                "Dark token pair '${check.label}' contrast ${"%.2f".format(ratio)}:1 is below ${check.minimum}:1",
                ratio >= check.minimum,
            )
        }
    }

    @Test
    fun provisionalLightPaletteMeetsWcagAaContrast() {
        assertSame(LightPaletteProvisional.brandColors, LightHearthColors)
        for (check in checksFor(LightHearthColors)) {
            val ratio = contrastRatio(check.foreground, check.background)
            assertTrue(
                "Provisional light token pair '${check.label}' contrast ${"%.2f".format(ratio)}:1 is below ${check.minimum}:1",
                ratio >= check.minimum,
            )
        }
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
