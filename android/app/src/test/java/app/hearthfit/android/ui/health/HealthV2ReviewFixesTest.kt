package app.hearthfit.android.ui.health

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Product review verification tests covering all 4 PR #11 review requirements:
 * 1. Zero hardcoded baseline numbers (58 / 66 / 53) in empty/missing states + `canExplain(topic)` hides "Why?".
 * 2. Zero fabricated source names ("Apple Watch Ultra 3", "Fitbit Air", "collapsed") when no data exists.
 * 3. Zero "+1 Core tag" in debug fixture richness breakdowns or metadata.
 * 4. Default/release `HealthV2UiState()` has empty trends and never claims "synced from vault".
 */
class HealthV2ReviewFixesTest {

    @Test
    fun emptyAndMissingVitalsNeverShowHardcodedBaselinesAndHideWhyForAllTopics() {
        val empty = HealthV2UiState()
        assertEquals("—", empty.readinessText)
        assertEquals("No data recorded", empty.readinessMissingReason)

        for (topic in WhyTopic.entries) {
            assertFalse("Expected canExplain($topic) == false on empty state", empty.canExplain(topic))
            assertEquals(empty, empty.openWhy(topic))

            val breakdown = empty.whyBreakdown(topic)
            val allText = (listOf(breakdown.title, breakdown.subtitle) +
                breakdown.rows.flatMap { listOf(it.label, it.value, it.detail) }).joinToString(" | ")
            assertFalse("Hardcoded SDNN baseline 58 leaked into $topic: $allText", allText.contains("58 ms"))
            assertFalse("Hardcoded RMSSD baseline 66 leaked into $topic: $allText", allText.contains("66 ms"))
            assertFalse("Hardcoded RHR baseline 53 leaked into $topic: $allText", allText.contains("53 bpm"))
        }

        // Permission-off state with only RHR present: Sleep/HRV/Readiness gated, RHR & Strain still explainable.
        val permissionOff = runBlocking { HealthDebugFixtures.uiState(HealthDebugScenario.Permission) }
        assertNull(permissionOff.readinessScore)
        assertEquals("—", permissionOff.readinessText)
        assertEquals("Health Connect permission required", permissionOff.readinessMissingReason)
        assertFalse(permissionOff.canExplain(WhyTopic.Sleep))
        assertFalse(permissionOff.canExplain(WhyTopic.Hrv))
        assertTrue(permissionOff.canExplain(WhyTopic.Rhr))
        assertTrue(permissionOff.canExplain(WhyTopic.Strain))

        // Normal canonical state exposes real data and enables all 5 Why? topics.
        val normal = runBlocking { HealthDebugFixtures.uiState(HealthDebugScenario.Normal) }
        for (topic in WhyTopic.entries) {
            assertTrue("Expected canExplain($topic) == true on populated normal state", normal.canExplain(topic))
        }
    }

    @Test
    fun emptyStateNeverFabricatesSourceNamesWhileCanonicalDataUsesRealSources() {
        val empty = HealthV2UiState()
        assertNull(empty.sleepSourceLabel())
        assertNull(empty.rhrSourceLabel())
        assertNull(empty.hrvSourceLabel())
        assertTrue(empty.hrvKeys.isEmpty())

        for (topic in WhyTopic.entries) {
            val breakdown = empty.whyBreakdown(topic)
            val allText = (listOf(breakdown.title, breakdown.subtitle) +
                breakdown.rows.flatMap { listOf(it.label, it.value, it.detail) }).joinToString(" | ")
            assertFalse("Fabricated watch source leaked into $topic: $allText", allText.contains("Apple Watch Ultra 3"))
            assertFalse("Fabricated tracker source leaked into $topic: $allText", allText.contains("Fitbit Air"))
            assertFalse("Fabricated collapse claim leaked into $topic: $allText", allText.contains("collapsed", ignoreCase = true))
        }

        // Populated state surfaces real source labels from canonical data.
        val normal = runBlocking { HealthDebugFixtures.uiState(HealthDebugScenario.Normal) }
        assertEquals("Ultra 3", normal.sleepSourceLabel())
        assertEquals("Ultra 3", normal.rhrSourceLabel())
        assertEquals("Ultra 3", normal.hrvSourceLabel(HrvKey("watch", HrvMethod.SDNN)))
        assertEquals("Fitbit Air", normal.hrvSourceLabel(HrvKey("tracker", HrvMethod.RMSSD)))
        val sleepWhy = normal.whyBreakdown(WhyTopic.Sleep)
        assertTrue(sleepWhy.rows.any { it.detail.contains("Ultra 3") && it.detail.contains("Fitbit Air") })
    }

    @Test
    fun debugFixturesContainZeroCoreTagInRichnessBreakdownsAndMetadata() {
        for (scenario in HealthDebugScenario.entries) {
            val uiState = runBlocking { HealthDebugFixtures.uiState(scenario) }
            for (meta in uiState.feedMeta?.workoutMetaByIds?.values.orEmpty()) {
                assertFalse(
                    "Forbidden Core tag found in richnessSummary for ${meta.canonicalId}",
                    meta.richnessSummary.contains("Core tag", ignoreCase = true),
                )
                assertFalse(
                    "Forbidden Core tag found in plainSourceReason for ${meta.canonicalId}",
                    meta.plainSourceReason.contains("Core tag", ignoreCase = true),
                )
            }
            for (workout in uiState.core.route.workouts) {
                assertFalse(
                    "Forbidden Core tag found in workout reason for ${workout.title}",
                    workout.reason?.contains("Core tag", ignoreCase = true) == true,
                )
            }
        }
    }

    @Test
    fun defaultReleaseStateHasEmptyTrendsAndNeverClaimsSyncedFromVault() {
        val defaultState = HealthV2UiState()
        assertFalse(defaultState.vaultConnected)
        assertTrue(defaultState.trendPoints.isEmpty())
        assertFalse(defaultState.morningBrief.vaultTriageLine.contains("Vault synced", ignoreCase = true))

        for (window in TrendWindow.entries) {
            for (metric in TrendMetricKey.entries) {
                val series = defaultState.trendChartSeries(metric, window)
                assertTrue(series.points.isEmpty())
                assertFalse(series.hasData)
                assertNull(series.iqrLow)
                assertNull(series.iqrHigh)
                assertNull(series.median)
                assertNull(series.latestValue)
                assertNull(series.sourceLabel)
                assertFalse(series.directionalReadout.contains("synced from vault", ignoreCase = true))
                assertFalse(series.disclaimer.contains("synced from vault", ignoreCase = true))
            }
        }
    }

    @Test
    fun inlineSelectionScopedActionsKeepCurrentPageAfterUndo() {
        val strainPage = HealthDebugFixtures.previewUiState(HealthDebugScenario.Normal).core.navigate(HealthPage.Strain)
        val push = strainPage.route.workouts.first { it.title == "Push A" }
        assertNull(strainPage.route.selected)

        val reviewed = strainPage.reviewWorkout(push.ids, 8)
        assertEquals(HealthPage.Strain, reviewed.route.page)
        assertNull(reviewed.route.selected)
        assertNull(reviewed.previous?.selected)

        val undoneReview = reviewed.undo()
        assertEquals(HealthPage.Strain, undoneReview.route.page)
        assertNull(undoneReview.route.selected)
        assertNull(undoneReview.route.workouts.first { it.ids == push.ids }.reviewedEffort)

        val inbox = HealthDebugFixtures.previewUiState(HealthDebugScenario.Triage).core.navigate(HealthPage.Inbox)
        val dup = inbox.route.workouts.first { it.needsReview }
        val merged = inbox.mergeWorkout(dup.ids)
        assertNull(merged.route.selected)
        assertNull(merged.previous?.selected)
        val undoneMerge = merged.undo()
        assertEquals(HealthPage.Inbox, undoneMerge.route.page)
        assertNull(undoneMerge.route.selected)
        assertEquals(inbox.unresolved, undoneMerge.unresolved)
    }
}
