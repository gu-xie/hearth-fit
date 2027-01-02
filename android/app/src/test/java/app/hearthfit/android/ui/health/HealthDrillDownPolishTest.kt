package app.hearthfit.android.ui.health

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HealthDrillDownPolishTest {

    @Test
    fun trendsSectionHeadingUsesExactV5TrendsWording() {
        assertEquals("Trends", HEALTH_TRENDS_SECTION_HEADING)
        assertNotEquals("Clarity trends", HEALTH_TRENDS_SECTION_HEADING)
        assertFalse(HEALTH_TRENDS_SECTION_HEADING.contains("Clarity", ignoreCase = true))
    }

    @Test
    fun relayAndVaultUseHumanCopyOnly() {
        assertEquals("Relay unavailable, will retry", SyncFailure(0, false, 2).title)
        assertEquals("Can't reach your Mac vault", SyncFailure(0, true, 2).title)
    }

    @Test
    fun pmConflictStopA11yLabelHasNoHardcodedPixelOrIphoneDefaults() {
        val genericLabel = HealthV5Copy.pmConflictStopA11yLabel("Offline conflict")
        assertEquals(
            "Possible duplicate workout. Offline conflict: two devices made different choices.",
            genericLabel,
        )
        assertFalse(genericLabel.contains("Pixel", ignoreCase = true))
        assertFalse(genericLabel.contains("iPhone", ignoreCase = true))

        val explicitLabel = HealthV5Copy.pmConflictStopA11yLabel(
            title = "Indoor Cycling",
            firstDevice = "Galaxy S24",
            firstChoice = "Merge",
            secondDevice = "Tablet",
            secondChoice = "Keep separate",
        )
        assertEquals(
            "Possible duplicate workout. Indoor Cycling: Galaxy S24 chose Merge, Tablet chose Keep separate.",
            explicitLabel,
        )
    }
}
