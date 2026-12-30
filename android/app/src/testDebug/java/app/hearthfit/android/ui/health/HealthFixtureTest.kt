package app.hearthfit.android.ui.health

import org.junit.Assert.*
import org.junit.Test

class HealthFixtureTest {
    private val normal = HealthFixture.Normal.state()
    private val day = checkNotNull(normal.day)
    private val push = normal.route.workouts.first()
    private val ride = normal.route.workouts.last()

    private fun assertLoad(expected: Double, state: HealthViewState) {
        assertEquals(expected, checkNotNull(state.metrics?.strain), 0.00001)
    }

    @Test fun normalLowAndOffline() {
        assertEquals(28, day.baselineNights)
        assertEquals(480, normal.goalMinutes)
        assertEquals(82, normal.metrics?.readiness)
        assertEquals(84.0, day.averageLoad)
        assertLoad(91.42, normal)
        assertEquals("91.4", normal.metrics?.sections?.toMap()?.get(Metric.Strain))
        val offline = HealthFixture.Offline.state()
        assertTrue(offline.offline)
        assertEquals(normal.metrics, offline.metrics)
        assertFalse(normal.suggestLighterDay)
        val low = HealthFixture.Low.state()
        assertEquals(41, low.metrics?.readiness)
        assertLoad(87.48, low)
        assertTrue(low.suggestLighterDay)
        assertTrue(low.previewLighter().lighterPreview)
        assertFalse(low.previewLighter().keepPlanned().suggestLighterDay)
        assertEquals(low.route, low.previewLighter().keepPlanned().route)
    }

    @Test fun globalGoalRoundsHalfUpAndCapsSleep() {
        assertEquals(83, normal.setGoal(360).metrics?.readiness)
        assertEquals(76, normal.setGoal(600).navigate(HealthPage.Sleep).metrics?.readiness)
        assertEquals(480, normal.setGoal(495).setGoal(DEFAULT_SLEEP_GOAL).goalMinutes)
        assertThrows(IllegalArgumentException::class.java) { normal.setGoal(481) }
        assertThrows(IllegalArgumentException::class.java) { normal.setGoal(615) }
        val exactlyHalf = day.copy(sleep = listOf(SleepRecord("s", "Watch", 0, 440, 440)))
        assertEquals(81, exactlyHalf.readiness(480))
    }

    @Test fun everyInputIsRequiredEvenAfterGoalChange() {
        for (partial in listOf(
            day.copy(sleep = emptyList()),
            day.copy(hrvMs = mapOf(HrvKey("tracker", HrvMethod.RMSSD) to 71)),
            day.copy(restingBpm = null),
            day.copy(components = day.components.copy(hrvScores = emptyMap())),
            day.copy(components = day.components.copy(restingScore = null)),
            day.copy(components = day.components.copy(restingScore = 101)),
            day.copy(history = day.history.take(6) + Night()),
            day.copy(history = day.history.take(6) + List(22) { Night(460, mapOf(HrvKey("tracker", HrvMethod.RMSSD) to 70), 51) }),
        )) {
            assertNull(partial.readiness(495))
            assertFalse(partial.readinessReason.isNullOrBlank())
        }
        for (scenario in listOf(HealthFixture.Permission, HealthFixture.Empty, HealthFixture.Building)) {
            val state = scenario.state().setGoal(525)
            assertNull(state.metrics?.readiness)
            assertFalse(state.missingReason(Metric.Readiness).isBlank())
            assertFalse(state.suggestLighterDay)
        }
        val building = HealthFixture.Building.state()
        assertEquals(5, building.day?.baselineNights)
        assertEquals(450, building.day?.mainSleep?.asleepMinutes)
        assertNull(building.day?.averageLoad)
        assertLoad(90.14, building)
        val permission = HealthFixture.Permission.state()
        assertEquals(52, permission.day?.restingBpm)
        assertLoad(91.42, permission)
        assertNull(normal.copy(missingPermission = true).metrics?.readiness)
        assertNull(day.copy(previousLoads = day.previousLoads + null).averageLoad)
        assertNull(normal.copy(day = day.copy(steps = null)).metrics?.strain)
    }

    @Test fun methodsAndSleepSessionsStayDistinct() {
        assertEquals(58.0, day.hrvMedian(HrvKey("watch", HrvMethod.SDNN)))
        assertEquals(66.0, day.hrvMedian(HrvKey("tracker", HrvMethod.RMSSD)))
        assertNull(day.copy(readinessKey = HrvKey("tracker", HrvMethod.RMSSD)).readiness(480))
        assertEquals(2, day.sleepTimeline.size)
        assertEquals(2, day.sleepTimeline.first().records.size)
        assertEquals("Ultra 3", day.mainSleep?.source)
        assertEquals(28, day.sleepTimeline.last().primary.asleepMinutes)
        val records = listOf(
            SleepRecord("a", "Watch", 0, 50, 50),
            SleepRecord("b", "Tracker", 40, 80, 40),
            SleepRecord("c", "Phone", 70, 90, 20),
            SleepRecord("d", "Watch", 90, 110, 20),
        )
        assertEquals(listOf(3, 1), sleepEntries(records.reversed()).map { it.records.size })
    }

    @Test fun reviewRecalculatesAndSurvivesRefresh() {
        val detail = normal.open(push)
        assertEquals("Effort 5/10 (default) · Add review", push.effortLabel)
        assertLoad(91.42, detail.back())
        assertThrows(IllegalArgumentException::class.java) { detail.review(0) }
        assertThrows(IllegalArgumentException::class.java) { detail.review(11) }
        val reviewed = detail.review(8)
        assertLoad(122.62, reviewed)
        assertEquals("Effort 8/10 · Edit review", reviewed.route.selected?.effortLabel)
        assertLoad(122.62, reviewed.resync(normal.route.workouts))
        assertEquals(detail, reviewed.undo())
    }

    @Test fun deterministicRankingOverridesAndAttribution() {
        assertEquals(listOf(5, 5), push.recordings.map { it.richness })
        assertEquals(listOf(6, 3), ride.recordings.map { it.richness })
        assertEquals("watch", UnifiedWorkout(push.title, push.recordings.reversed()).primary.id)
        assertEquals("sets", push.sourceFor(RecordedField.CompletedSets)?.id)
        assertNull(push.sourceFor(RecordedField.Distance))
        val a = Recording("a", "A", "", 0, startMinute = 60)
        val b = a.copy(id = "b")
        fun winner(other: Recording) = UnifiedWorkout("Test", listOf(other, a)).primary.id
        assertEquals("a", winner(b))
        assertEquals("b", winner(b.copy(startMinute = 59)))
        val watch = a.copy(watch = true)
        val active = b.copy(watch = true, activeWatch = true, startMinute = 61)
        assertEquals(active, UnifiedWorkout("Test", listOf(watch, active)).primary)
        val manual = normal.open(ride).pickPrimary(ride.recordings.last()).resync(normal.route.workouts)
        assertEquals("pixel", manual.route.selected?.primary?.id)
        assertEquals("bike", manual.route.selected?.sourceFor(RecordedField.HeartRateSeries)?.id)
        assertLoad(91.42, manual)
    }

    @Test fun fallbackMinutesUseHighestRankedAvailableSource() {
        val missing = Recording("other", "Other", "", 0, watch = true)
        val fallback = UnifiedWorkout("Mixed", ride.recordings.reversed() + missing, primary = missing)
        assertEquals("bike", fallback.minutesSource?.id)
        assertEquals(30.0, fallback.load)
        assertNull(UnifiedWorkout("Unknown", listOf(missing)).load)
        assertNull(normal.resync(listOf(UnifiedWorkout("Unknown", listOf(missing)))).metrics?.strain)
    }

    @Test fun unresolvedAndSplitCountSeparatelyAcrossRefresh() {
        val state = HealthFixture.Triage.state()
        val raw = state.route.workouts
        assertEquals(2, state.unresolved)
        assertEquals(6, state.route.timeline.size)
        assertLoad(232.42, state)
        val merged = state.open(raw[2]).merge()
        assertEquals(1, merged.unresolved)
        assertLoad(204.42, merged.resync(raw))
        val split = merged.separate()
        assertLoad(232.42, split.resync(raw))
        assertEquals(merged.route, split.undo().route)
        assertEquals(raw.flatMap { it.ids }.sorted(), split.route.workouts.flatMap { it.ids }.sorted())
    }

    @Test fun conflictRequiresExplicitChoiceAndUndoRestoresBoth() {
        val state = HealthFixture.Conflict.state()
        val pair = state.conflicts.single()
        val detail = state.open(pair)
        assertEquals(detail, detail.merge())
        assertEquals(detail, detail.separate())
        assertEquals(detail, detail.pickPrimary(pair.primary))
        assertLoad(149.42, state)
        val choices = checkNotNull(pair.conflict).choices
        assertEquals("iPhone · 08:10 · Merge with Peloton primary", pair.choiceLabel(choices.first()))
        assertEquals("Pixel · 08:24 · Keep separate", pair.choiceLabel(choices.last()))
        for (choice in choices) {
            val result = detail.resolve(choice)
            assertEquals(0, result.unresolved)
            assertEquals(choices, result.route.edits[pair.ids]?.resolvedConflict?.choices)
            assertEquals(detail, result.undo())
            val refreshed = result.resync(state.route.workouts)
            assertLoad(if (choice.decision == Decision.Separate) 149.42 else 121.42, refreshed)
            val newConflict = Conflict(choices.map { it.copy(time = "09:10") })
            assertEquals(1, result.resync(listOf(pair.copy(conflict = newConflict))).unresolved)
        }
    }

    @Test fun pendingConflictSurvivesStaleSnapshotsBeforeAndAfterUndo() {
        val state = HealthFixture.Conflict.state()
        val pair = state.conflicts.single()
        val detail = state.open(pair)
        val choices = checkNotNull(pair.conflict).choices
        val stale = pair.copy(needsReview = false, conflict = null, manualPrimary = true)
        val older = state.route.workouts - pair
        for (pending in listOf(detail, detail.resolve(choices.first()).undo(), detail.resolve(choices.last()).undo())) {
            for (snapshot in listOf(older + stale, older + stale.separate(), older, older + pair.copy(conflict = null))) {
                val refreshed = pending.resync(snapshot)
                assertEquals(choices, refreshed.route.selected?.conflict?.choices)
                assertEquals(1, refreshed.unresolved)
                assertLoad(149.42, refreshed)
                assertLoad(121.42, refreshed.resolve(choices.first()))
                assertEquals(0, refreshed.resolve(choices.last()).unresolved)
            }
        }
    }
}
