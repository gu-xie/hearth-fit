package app.hearthfit.android.ui.health

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HealthViewStateTest {
    private val watch = Recording("a", "Watch", "08:00", 0)
    private val bike = Recording("b", "Bike", "08:04", 0)
    private val match = UnifiedWorkout("Ride", listOf(watch, bike), needsReview = true)
    private val walk = UnifiedWorkout("Walk", listOf(Recording("c", "Watch", "12:00", 0)))
    private val review = HealthViewState(route = WorkoutRoute(listOf(match, walk))).open(match)

    @Test
    fun healthStartsEmpty() {
        assertTrue(HealthViewState().route.workouts.isEmpty())
        assertTrue(HealthMetrics().sections.all { it.second == null })
    }

    @Test
    fun baselineGatesReadinessOnlyAndPreservesMissingValues() {
        val night = Night(420, mapOf(HrvKey("watch", HrvMethod.SDNN) to 60), 52)
        val partial = HealthDay(
            sleep = listOf(SleepRecord("night", "Watch", 0, 420, 420)),
            history = List(6) { night },
            hrvMs = night.hrvMs,
            restingBpm = 52,
            readinessKey = HrvKey("watch", HrvMethod.SDNN),
            components = VaultReadinessComponents(
                hrvScores = mapOf(HrvKey("watch", HrvMethod.SDNN) to 80),
                restingScore = 70, sleepScore = 88, readiness = 79,
            ),
        )
        assertEquals(listOf(null, "7 h 0 min", null, "60 ms", "52 bpm", null),
            HealthMetrics(partial).sections.map { it.second })
        assertEquals(79, partial.copy(history = List(7) { night }).readiness(480))
    }

    @Test
    fun mergeAndPrimaryChangeUpdateBothDetailAndList() {
        val merged = review.merge()
        assertEquals(review, merged.undo())
        assertEquals(listOf(match.copy(needsReview = false, manualPrimary = true), walk), merged.route.workouts)
        val changed = merged.pickPrimary(bike)
        assertEquals(bike, changed.route.selected?.primary)
        assertEquals(changed.route.selected, changed.route.workouts.first())
        assertEquals(merged.route, changed.open(null).undo().route)
    }

    @Test
    fun keepSeparateAndSplitPreserveSourcesAndUndoRestoresOriginalRoute() {
        for (state in listOf(review, review.merge())) {
            val result = state.separate()
            assertEquals(null, result.route.selected)
            assertEquals(listOf(watch, bike, walk.primary), result.route.workouts.map { it.primary })
            assertTrue(result.route.workouts.all { !it.needsReview && it.recordings.size == 1 })
            assertEquals(state.route, result.undo().route)
        }
    }

    @Test
    fun vitalsShareOneRouteAndDetailsReturnHome() {
        val home = HealthViewState()
        assertEquals(HealthPage.Vitals, Metric.Hrv.page)
        assertEquals(Metric.Hrv.page, Metric.RestingHr.page)
        for (page in HealthPage.entries - HealthPage.Overview) {
            val detail = home.navigate(page)
            assertTrue(detail.canGoBack)
            assertEquals(home, detail.back())
        }
    }

    @Test
    fun inboxCountTracksDecisionsAndUndo() {
        val inbox = review.navigate(HealthPage.Inbox)
        val item = inbox.open(match)
        assertEquals(1, inbox.unresolved)
        assertEquals(inbox, item.back())
        for (result in listOf(item.merge(), item.separate())) {
            assertEquals(0, result.unresolved)
            assertEquals(item, result.undo())
            assertEquals(HealthPage.Inbox, result.route.page)
        }
    }

    @Test
    fun unavailableValuesExplainBaselineAccessAndCache() {
        val state = HealthViewState(day = HealthDay(
            readinessKey = HrvKey("watch", HrvMethod.SDNN),
            sleep = listOf(SleepRecord("night", "Watch", 0, 420, 420)),
            hrvMs = mapOf(HrvKey("watch", HrvMethod.SDNN) to 60),
            restingBpm = 52,
            history = List(4) { Night(420, mapOf(HrvKey("watch", HrvMethod.SDNN) to 60), 52) },
        ))
        assertEquals("Not enough data · 4/7 nights", state.missingReason(Metric.Readiness))
        assertEquals("Can't reach your Mac vault", state.copy(offline = true).missingReason(Metric.Sleep))
        assertEquals("Health Connect permission required", state.copy(missingPermission = true).missingReason(Metric.Hrv))
        assertEquals("Baseline in 7 nights", HealthViewState().missingReason(Metric.Readiness))
        assertEquals("No sleep recorded last night", HealthViewState().missingReason(Metric.Sleep))
    }
}
