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
    fun offlineCacheDeviceLabelCombinesManufacturerAndModelWithoutDuplicatePrefix() {
        assertEquals(
            "Google Pixel 9",
            offlineCacheDeviceLabel(model = "Pixel 9", manufacturer = "Google"),
        )
        assertEquals(
            "Samsung SM-S928U",
            offlineCacheDeviceLabel(model = "SM-S928U", manufacturer = "Samsung"),
        )
        assertEquals(
            "Samsung Galaxy S24",
            offlineCacheDeviceLabel(model = "Samsung Galaxy S24", manufacturer = "Samsung"),
        )
        assertEquals(
            "samsung galaxy s24",
            offlineCacheDeviceLabel(model = "  samsung galaxy s24  ", manufacturer = "  Samsung "),
        )
    }

    @Test
    fun offlineCacheDeviceLabelHandlesSingleFieldAndBlankOrNullFallback() {
        assertEquals("Pixel 9", offlineCacheDeviceLabel(model = "Pixel 9", manufacturer = null))
        assertEquals("Pixel 9", offlineCacheDeviceLabel(model = "Pixel 9", manufacturer = "   "))
        assertEquals("Google", offlineCacheDeviceLabel(model = null, manufacturer = "Google"))
        assertEquals("Google", offlineCacheDeviceLabel(model = "", manufacturer = "  Google  "))
        assertEquals("this device", offlineCacheDeviceLabel(model = null, manufacturer = null))
        assertEquals("this device", offlineCacheDeviceLabel(model = "   ", manufacturer = ""))
    }

    @Test
    fun offlineCacheBannerMessageUsesDynamicDeviceLabelWithoutHardcodedPixel() {
        val samsungMessage = offlineCacheBannerMessage(
            model = "Samsung Galaxy S24",
            manufacturer = "Samsung",
        )
        assertEquals(
            "Showing cached readings. Local cache active on Samsung Galaxy S24; review choices queue locally.",
            samsungMessage,
        )
        assertFalse(samsungMessage.contains("on Pixel"))

        val fallbackMessage = offlineCacheBannerMessage(model = null, manufacturer = null)
        assertEquals(
            "Showing cached readings. Local cache active on this device; review choices queue locally.",
            fallbackMessage,
        )
        assertTrue(fallbackMessage.contains("on this device"))
        assertFalse(fallbackMessage.contains("on Pixel"))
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
