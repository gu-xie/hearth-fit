package app.hearthfit.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.temporal.WeekFields
import java.util.UUID
import kotlin.math.abs

class HealthRecoveryAndAnalyticsTests {

    private val fullLB = Gym.starters[0]
    private val bwLB = Gym.starters[2]
    private val base = Instant.ofEpochSecond(1_765_195_200) // Monday 2025-12-08T12:00:00Z

    private fun makeSession(
        gym: Gym,
        split: Split = Split.full,
        lifts: List<Pair<Exercise, List<Triple<Double, Int, Pair<Boolean, Int?>>>>>,
        at: Instant,
        finish: Boolean = true
    ): TrainingSession {
        val planned = lifts.map { (ex, sets) ->
            PlannedLift(ex, sets.map { (load, reps, meta) -> SetTarget(load, reps, isWarmup = meta.first) })
        }
        val plan = WorkoutPlan(gym, split, 30, planned, isReplay = true)
        var session = TrainingSession.create(plan, at)
        var offset = 60L
        for ((_, sets) in lifts) {
            for ((load, reps, meta) in sets) {
                session = session.recording(session.next!!, load, reps, meta.second, at.plusSeconds(offset))
                offset += 60L
            }
        }
        return if (finish) session.finishing(at.plusSeconds(offset)) else session
    }

    @Test
    fun workoutReviewPrefillValidationEffortFeelingsAndMatching() {
        // Validation & emptiness
        assertFalse(WorkoutReview(split = Split.fresh).isValid)
        assertFalse(WorkoutReview(split = Split.light).isValid)
        assertFalse(WorkoutReview(split = Split.push, customMuscles = setOf(Muscle.quads)).isValid)
        assertFalse(WorkoutReview(effort = 0).isValid)
        assertFalse(WorkoutReview(effort = 11).isValid)
        assertFalse(WorkoutReview(notes = "x".repeat(WorkoutReview.noteLimit + 1)).isValid)
        assertTrue(WorkoutReview(notes = "   \n").isEmpty)
        assertEquals(1.0, WorkoutReview(effort = 5).effortFactor, 1e-9)
        assertEquals(1.4, WorkoutReview(effort = 10).effortFactor, 1e-9)

        // Feelings apply Fine -> 0, Sore -> max(existing, 40 * remaining)
        val pts = mutableMapOf(Muscle.chest to 20.0, Muscle.triceps to 30.0)
        WorkoutReview(feelings = mapOf(Muscle.chest to WorkoutReview.Feeling.sore, Muscle.triceps to WorkoutReview.Feeling.fine))
            .applyFeelings(pts, remaining = 0.5)
        assertEquals(20.0, pts[Muscle.chest]!!, 1e-9)
        assertEquals(0.0, pts[Muscle.triceps]!!, 1e-9)
        val pts2 = mutableMapOf(Muscle.chest to 10.0)
        WorkoutReview(feelings = mapOf(Muscle.chest to WorkoutReview.Feeling.sore)).applyFeelings(pts2, remaining = 1.0)
        assertEquals(40.0, pts2[Muscle.chest]!!, 1e-9)

        // Prefill: standard split, Fresh/Light inference, custom out-of-split, Core-only, RIR->RPE averaging
        val freshLegs = makeSession(bwLB, Split.fresh, listOf(Exercise.lunge to listOf(Triple(0.0, 10, false to 2))), base)
        assertEquals(Split.legs, WorkoutReview.prefill(freshLegs).split)
        assertEquals(8, WorkoutReview.prefill(freshLegs).effort)

        val lightUpper = makeSession(
            bwLB, Split.light,
            listOf(
                Exercise.pushUp to listOf(Triple(0.0, 6, false to 3)),
                Exercise.pullUp to listOf(Triple(0.0, 6, false to 1))
            ),
            base
        )
        assertEquals(Split.upper, WorkoutReview.prefill(lightUpper).split)
        assertEquals(8, WorkoutReview.prefill(lightUpper).effort) // avg(7, 9) = 8

        val custom = makeSession(
            bwLB, Split.push,
            listOf(
                Exercise.pushUp to listOf(Triple(0.0, 10, false to 2)),
                Exercise.squat to listOf(Triple(0.0, 10, false to 4))
            ),
            base
        )
        val customPrefill = WorkoutReview.prefill(custom)
        assertNull(customPrefill.split)
        assertEquals(setOf(Muscle.chest, Muscle.quads), customPrefill.customMuscles)
        assertEquals(7, customPrefill.effort) // avg(8, 6) = 7

        val coreOnly = makeSession(bwLB, Split.push, listOf(Exercise.crunch to listOf(Triple(0.0, 20, false to null))), base)
        assertEquals(listOf(Muscle.core), WorkoutReview.prefill(coreOnly).muscles)
        assertNull(WorkoutReview.prefill(coreOnly).trainingFocus)
    }

    @Test
    fun healthMatchesSixtyPercentOverlapAmbiguityAndCoreTrainingRule() {
        val end = base
        val start = end.minusSeconds(1800)
        val localPush = makeSession(bwLB, Split.push, listOf(Exercise.pushUp to listOf(Triple(0.0, 12, false to 2))), start)
            .copy(finishedAt = end)
        val localCore = makeSession(bwLB, Split.push, listOf(Exercise.crunch to listOf(Triple(0.0, 20, false to 2))), start)
            .copy(finishedAt = end)
        val localCoreWarmup = makeSession(bwLB, Split.push, listOf(Exercise.crunch to listOf(Triple(0.0, 10, true to null))), start)
            .copy(finishedAt = end)

        fun ext(activity: HealthWorkout.Activity, offset: Long = 0L) = HealthWorkout(
            id = UUID.randomUUID(),
            title = "External",
            activity = activity,
            source = "Watch",
            startedAt = start.plusSeconds(offset),
            endedAt = end.plusSeconds(offset),
            duration = 1800.0
        )

        val closeStrength = ext(HealthWorkout.Activity.strength, offset = -60) // > 60% overlap
        val farStrength = ext(HealthWorkout.Activity.strength, offset = -1200) // < 60% overlap
        val run = ext(HealthWorkout.Activity.run)

        val matched = HealthMatches(listOf(localPush), listOf(closeStrength, farStrength, run))
        assertEquals(closeStrength, matched.linked[localPush.id])
        assertEquals(listOf(farStrength, run), matched.standalone)

        // Ambiguous 2 imports overlapping 1 local -> neither matches
        val ambiguous = HealthMatches(listOf(localPush), listOf(closeStrength, ext(HealthWorkout.Activity.strength)))
        assertTrue(ambiguous.linked.isEmpty())
        assertEquals(2, ambiguous.standalone.size)

        // Core Training rule: matches logged Core working sets ONLY, never non-core or warmup-only
        val coreImport = ext(HealthWorkout.Activity.core)
        assertEquals(coreImport, HealthMatches(listOf(localCore), listOf(coreImport)).linked[localCore.id])
        assertTrue(HealthMatches(listOf(localPush), listOf(coreImport)).linked.isEmpty())
        assertTrue(HealthMatches(listOf(localCoreWarmup), listOf(coreImport)).linked.isEmpty())
    }

    @Test
    fun recoveryFortyEightHourDecayManualOverridesCoreIndependenceAndRotation() {
        val allCore = Exercise.entries.filter { it.isCore }
        assertEquals(14, allCore.size)

        // Core recovery tracks independently, honors undo/override/decay, and doesn't advance PPL rotation
        for (core in allCore) {
            var log = TrainingLog().saveGym(fullLB).chooseMethod(TrainingMethod.pushPullLegs)
            val lift = PlannedLift(core, listOf(SetTarget(0.0, 5, isWarmup = true), SetTarget(0.0, 15)))
            log = log.begin(WorkoutPlan(fullLB, Split.push, 20, listOf(lift), isCustom = true), base.minusSeconds(60))
            log = log.setRecoveryOverride(35, Muscle.core, base.minusSeconds(50))
            log = log.setRecoveryOverride(63, Muscle.back, base.minusSeconds(50))

            // Warmup doesn't clear override
            log = log.record(log.active!!.next!!, 0.0, 5, null, base.minusSeconds(30))
            assertEquals(mapOf(Muscle.core to 35, Muscle.back to 63), log.recovery(base))

            // Working set clears Core override (10 - 2 = 8 fatigue -> 92)
            log = log.record(log.active!!.next!!, 0.0, 15, 2, base)
            assertEquals(mapOf(Muscle.core to 92, Muscle.back to 63), log.recovery(base))
            assertNull(log.activeRecoveryOverride(Muscle.core, base))

            // Undo restores Core override
            log = log.undo()
            assertEquals(mapOf(Muscle.core to 35, Muscle.back to 63), log.recovery(base))

            // Re-log and finish -> 24h decay to 96, 48h decay to 100; rotation remains Push
            log = log.record(log.active!!.next!!, 0.0, 15, 2, base).end(base)
            assertEquals(96, log.recovery(base.plusSeconds(24 * 3600))[Muscle.core])
            assertEquals(100, log.recovery(base.plusSeconds(48 * 3600))[Muscle.core])
            assertEquals(Split.push, log.nextDay)
        }

        // ManualRecoveryOverride validity & 48h expiry
        assertTrue(ManualRecoveryOverride(75, base).isActive(base.plusSeconds(48 * 3600)))
        assertFalse(ManualRecoveryOverride(75, base).isActive(base.plusSeconds(48 * 3600 + 1)))
        assertFalse(ManualRecoveryOverride(75, base).isActive(base.minusSeconds(1)))
        assertFalse(ManualRecoveryOverride(-1, base).isValid)
        assertFalse(ManualRecoveryOverride(101, base).isValid)
        assertFalse(ManualRecoveryOverride(50, InstantSerializer.fromAppleReferenceSeconds(2e11)).isValid)

        // TrainingRotation across PPL / UL / FullBody & reviewed imports
        assertEquals(Split.pull, TrainingMethod.pushPullLegs.followingReview(Split.push))
        assertEquals(Split.legs, TrainingMethod.pushPullLegs.followingReview(Split.upper))
        assertEquals(Split.push, TrainingMethod.pushPullLegs.followingReview(Split.lower))
        assertEquals(Split.lower, TrainingMethod.upperLower.followingReview(Split.push))
        assertEquals(Split.upper, TrainingMethod.upperLower.followingReview(Split.legs))
        assertNull(TrainingMethod.fullBody.followingReview(Split.push))
        assertNull(TrainingMethod.pushPullLegs.followingReview(Split.full))

        val importedPush = HealthWorkout(
            id = UUID.randomUUID(), title = "Strength", activity = HealthWorkout.Activity.strength,
            source = "Watch", startedAt = base.minusSeconds(7200), endedAt = base.minusSeconds(3600),
            duration = 3600.0, review = WorkoutReview(split = Split.push)
        )
        // Core-only local session does NOT erase earlier reviewed Push recommendation
        val coreLog = TrainingLog().saveGym(bwLB).chooseMethod(TrainingMethod.pushPullLegs)
            .begin(WorkoutPlan(bwLB, Split.push, 30, listOf(PlannedLift(Exercise.crunch, listOf(SetTarget(0.0, 12)))), isCustom = true), base.minusSeconds(1800))
            .let { it.record(it.active!!.next!!, 0.0, 12, 2, base) }
            .end(base)
        val rot = coreLog.reviewedRotation(TrainingMethod.pushPullLegs, base, listOf(importedPush))
        assertEquals(Split.pull, rot?.next)
        assertEquals(TrainingRotation.Source.Imported(importedPush.id), rot?.source)

        // Newer local lifting session supersedes imported review
        val pushLog = TrainingLog().saveGym(bwLB).chooseMethod(TrainingMethod.pushPullLegs)
            .begin(WorkoutPlan(bwLB, Split.push, 30, listOf(PlannedLift(Exercise.pushUp, listOf(SetTarget(0.0, 12)))), isCustom = true), base.minusSeconds(1800))
            .let { it.record(it.active!!.next!!, 0.0, 12, 2, base) }
            .end(base)
        assertNull(pushLog.reviewedRotation(TrainingMethod.pushPullLegs, base, listOf(importedPush)))
    }

    @Test
    fun trainingWeekFirstWeekdayMidnightCrossingAndPreviousWorkSet() {
        val chicago = ZoneId.of("America/Chicago")
        val monday = ZonedDateTime.of(2026, 3, 9, 0, 0, 0, 0, chicago).toInstant()
        val sunday = monday.minusSeconds(45)

        var log = TrainingLog().saveGym(bwLB)
            .copy(weeklyGoal = mapOf(TrainingGroup.push to 1, TrainingGroup.pull to 2, TrainingGroup.legs to 3))
        val plan = Planner(bwLB, Split.push, 20, emptyMap(), emptyMap()).makePlan(listOf(Exercise.pushUp), emptyMap())
        log = log.begin(plan, sunday)
        for (delta in listOf(-1L, 1L, 60L)) {
            log = log.record(log.active!!.next!!, 0.0, 10, 2, monday.plusSeconds(delta))
        }

        val mondayWeek = WeekFields.of(DayOfWeek.MONDAY, 1)
        val prior = TrainingWeek(log, sunday, chicago, mondayWeek)
        assertEquals(7, prior.days.size)
        assertEquals(1, prior.days.last().total)
        assertEquals(mapOf(TrainingGroup.push to 1), prior.totals)

        val current = TrainingWeek(log, monday, chicago, mondayWeek)
        assertEquals(2, current.days.first().total)
        assertEquals(mapOf(TrainingGroup.push to 2), current.totals)
        assertEquals(1, current.credited)
        assertEquals(6, current.target)

        val sundayWeek = WeekFields.of(DayOfWeek.SUNDAY, 1)
        val combined = TrainingWeek(log, monday, chicago, sundayWeek)
        assertEquals(1, combined.days[0].total)
        assertEquals(2, combined.days[1].total)
        assertEquals(mapOf(TrainingGroup.push to 3), combined.totals)

        // previousWorkSet compares working-set index ignoring warmups and enforces load cap + units
        var benchLog = TrainingLog().saveGym(fullLB)
        val benchPlan = Planner(fullLB, Split.push, 20, emptyMap(), emptyMap())
            .makePlan(listOf(Exercise.benchPress), mapOf(Exercise.benchPress to 185.0))
        benchLog = benchLog.begin(benchPlan, base)
        for (i in 0..4) {
            val pos = benchLog.active!!.next!!
            val t = benchPlan.lifts[0].sets[i]
            benchLog = benchLog.record(pos, if (i == 4) 70.0 else t.load, 8, 3, base)
        }
        benchLog = benchLog.end(base.plusSeconds(300))

        fun draftAt(gym: Gym, top: Double): TrainingSession {
            val p = Planner(gym, Split.push, 20, emptyMap(), emptyMap())
                .makePlan(listOf(Exercise.benchPress), mapOf(Exercise.benchPress to top))
            var s = TrainingSession.create(p, base.plusSeconds(3600))
            assertNull(benchLog.previousWorkSet(s)) // warmup has no prior work comparison
            for (step in p.lifts[0].sets.filter { it.isWarmup }) {
                s = s.recording(s.next!!, step.load, step.reps, null, base.plusSeconds(3600))
            }
            return s
        }

        val matching = draftAt(fullLB, 100.0)
        val priorSet = benchLog.previousWorkSet(matching)!!
        assertEquals(SetTarget(70.0, 8), priorSet.target)
        assertTrue(priorSet.canMatch)
        assertFalse(benchLog.previousWorkSet(draftAt(fullLB, 55.0))!!.canMatch)
        assertFalse(benchLog.previousWorkSet(draftAt(Gym("KG", fullLB.equipment, WeightUnit.kg), 75.0))!!.canMatch)
    }

    @Test
    fun strengthAnalyticsScoresFormulaUnitInvarianceAndOverflowGuards() {
        assertEquals(0.0, StrengthAnalytics.estimatedOneRM(0.0, 5), 1e-9)
        assertEquals(0.0, StrengthAnalytics.estimatedOneRM(-10.0, 5), 1e-9)
        assertEquals(0.0, StrengthAnalytics.estimatedOneRM(Double.NaN, 5), 1e-9)
        assertEquals(0.0, StrengthAnalytics.estimatedOneRM(Double.MAX_VALUE, 30), 1e-9)
        assertEquals(225.0, StrengthAnalytics.estimatedOneRM(225.0, 1), 1e-9)
        assertEquals(100.0 * 35.0 / 30.0, StrengthAnalytics.estimatedOneRM(100.0, 5), 1e-9)
        assertEquals(200.0, StrengthAnalytics.estimatedOneRM(100.0, 30), 1e-9)
        assertEquals(200.0, StrengthAnalytics.estimatedOneRM(100.0, 50), 1e-9)

        val empty = StrengthAnalytics.scores(emptyList(), WeightUnit.lb)
        assertFalse(empty.hasData)
        assertEquals(0, empty.overall)

        val kgGym = Gym("KG", fullLB.equipment, WeightUnit.kg)
        val bench1 = makeSession(fullLB, Split.push, listOf(Exercise.benchPress to listOf(Triple(45.0, 10, true to null), Triple(100.0, 5, false to 2))), base)
        val bench2 = makeSession(kgGym, Split.push, listOf(Exercise.benchPress to listOf(Triple(60.0, 5, false to 2))), base.plusSeconds(3 * 86_400))
        val row1 = makeSession(fullLB, Split.pull, listOf(Exercise.barbellRow to listOf(Triple(150.0, 6, false to 2))), base.plusSeconds(86_400))
        val row2 = makeSession(fullLB, Split.pull, listOf(Exercise.barbellRow to listOf(Triple(150.0, 6, false to 2))), base.plusSeconds(4 * 86_400))
        val bwS = makeSession(bwLB, Split.push, listOf(Exercise.pushUp to listOf(Triple(0.0, 15, false to 2))), base.plusSeconds(2 * 86_400))

        val lbScores = StrengthAnalytics.scores(listOf(bench2, row2, bwS, row1, bench1), WeightUnit.lb)
        assertTrue(lbScores.hasData)
        assertEquals(listOf(Exercise.barbellRow, Exercise.benchPress), lbScores.lifts.map { it.exercise })
        assertEquals(88, lbScores.byGroup[TrainingGroup.push])
        assertEquals(83, lbScores.byGroup[TrainingGroup.pull])
        assertEquals(0, lbScores.byGroup[TrainingGroup.legs])
        assertEquals(86, lbScores.overall)

        // Unit invariance: kg scores match lb scores exactly
        val kgScores = StrengthAnalytics.scores(listOf(bench1, bench2, row1, row2), WeightUnit.kg)
        assertEquals(lbScores.overall, kgScores.overall)
        assertEquals(lbScores.byGroup, kgScores.byGroup)
    }

    @Test
    fun trainingJourneyBucketsSearchAndCalendarMonthGrid() {
        val chicago = ZoneId.of("America/Chicago")
        val now = ZonedDateTime.of(2026, 11, 5, 17, 0, 0, 0, chicago).toInstant()
        val old32d = ZonedDateTime.of(2026, 10, 4, 17, 0, 0, 0, chicago).toInstant()
        val twoMonthsAgo = ZonedDateTime.of(2026, 9, 6, 17, 0, 0, 0, chicago).toInstant()
        val tenMonthsAgo = ZonedDateTime.of(2026, 1, 5, 17, 0, 0, 0, chicago).toInstant()
        val threeYearsAgo = ZonedDateTime.of(2023, 11, 5, 17, 0, 0, 0, chicago).toInstant()

        fun sample(act: HealthWorkout.Activity = HealthWorkout.Activity.run, end: Instant) = HealthWorkout(
            id = UUID.randomUUID(), title = "Running", activity = act, source = "Synthetic Runner",
            startedAt = end.minusSeconds(3600), endedAt = end, duration = 3600.0
        )

        val month = TrainingJourney(
            emptyList(),
            listOf(sample(HealthWorkout.Activity.row, old32d), sample(end = now), sample(end = now.minusSeconds(3600))),
            TrainingJourney.Period.month, "", now, chicago
        )
        assertEquals(2, month.entries.size)
        assertEquals(7200.0, month.elapsed, 1e-6)
        assertEquals(1, month.days)
        assertEquals(0, month.workingSets)
        assertEquals(30, month.buckets.size)
        assertEquals(2, month.buckets.last().imported)

        assertEquals(
            TrainingJourney.BucketUnit.weekOfYear,
            TrainingJourney(emptyList(), listOf(sample(end = now), sample(end = twoMonthsAgo)), TrainingJourney.Period.all, "", now, chicago).unit
        )
        assertEquals(
            TrainingJourney.BucketUnit.month,
            TrainingJourney(emptyList(), listOf(sample(end = now), sample(end = tenMonthsAgo)), TrainingJourney.Period.all, "", now, chicago).unit
        )
        assertEquals(
            TrainingJourney.BucketUnit.year,
            TrainingJourney(emptyList(), listOf(sample(end = now), sample(end = threeYearsAgo)), TrainingJourney.Period.all, "", now, chicago).unit
        )

        // Calendar monthGrid alignment & overnight attribution
        val utc = ZoneOffset.UTC
        val monFields = WeekFields.of(DayOfWeek.MONDAY, 1)
        val dec1Late = ZonedDateTime.of(2026, 12, 1, 23, 59, 0, 0, utc).toInstant()
        val dec2Early = ZonedDateTime.of(2026, 12, 2, 0, 2, 0, 0, utc).toInstant()
        var overnight = TrainingSession.create(
            WorkoutPlan(bwLB, Split.push, 20, listOf(PlannedLift(Exercise.pushUp, listOf(SetTarget(0.0, 10)))), isReplay = true),
            dec1Late
        )
        overnight = overnight.recording(overnight.next!!, 0.0, 10, 2, dec2Early).finishing(dec2Early.plusSeconds(60))

        val hearthDup = HealthWorkout(
            id = UUID.randomUUID(), title = "HF", activity = HealthWorkout.Activity.upper,
            source = "Hearth Fit", startedAt = dec1Late, endedAt = dec2Early, duration = 180.0, fromHearthFit = true
        )
        val grid = TrainingCalendar.monthGrid(LocalDate.of(2026, 12, 15), listOf(overnight), listOf(hearthDup), utc, monFields)
        assertEquals(35, grid.size)
        assertEquals(DayOfWeek.MONDAY, grid.first().id.dayOfWeek)
        val d1 = grid.first { it.inMonth && it.dayNumber == 1 }
        val d2 = grid.first { it.inMonth && it.dayNumber == 2 }
        assertEquals(1, d1.localSessions)
        assertEquals(0, d1.workingSets)
        assertEquals(0, d1.importedWorkouts) // fromHearthFit filtered
        assertEquals(0, d2.localSessions)
        assertEquals(1, d2.workingSets)
        assertTrue(TrainingCalendar.monthTitle(LocalDate.of(2026, 12, 15)).contains("2026"))
    }

    @Test
    fun sessionRecapBaselinesPRsUnlockedGoalStreakChronologicalIsolationAndDST() {
        val utc = ZoneOffset.UTC
        val monFields = WeekFields.of(DayOfWeek.MONDAY, 1)

        // First workout: baseline cap = 2 prioritizing heavy barbell, perHand 2x volume, Core stimulated
        val s1 = makeSession(
            fullLB, Split.full,
            listOf(
                Exercise.benchPress to listOf(Triple(45.0, 10, true to null), Triple(135.0, 5, false to 2), Triple(135.0, 5, false to 2)),
                Exercise.dumbbellRow to listOf(Triple(40.0, 10, false to 2), Triple(40.0, 10, false to 2)),
                Exercise.plankUpDown to listOf(Triple(0.0, 20, false to 2))
            ),
            base
        )
        val recap1 = SessionRecap.build(s1, TrainingLog().saveGym(fullLB), base.plusSeconds(1800), utc, monFields)
        assertEquals(1, recap1.workoutNumber)
        assertEquals(1, recap1.weeklyStreak)
        assertEquals(5, recap1.workingSets)
        assertEquals(50, recap1.totalReps)
        assertEquals(2950.0, recap1.totalVolume, 1e-6)
        assertTrue(recap1.stimulatedMuscles.containsAll(listOf("Chest", "Back", "Core")))
        val baselines = recap1.milestones.filter { it.kind == SessionMilestone.Kind.firstBaseline }
        assertEquals(2, baselines.size)
        assertEquals(Exercise.benchPress, baselines.first().exercise)

        // Second workout: e1RM PR + volume delta + chronological isolation (future s2 invisible to s1 recap)
        val s2 = makeSession(
            fullLB, Split.full,
            listOf(Exercise.benchPress to listOf(Triple(145.0, 5, false to 2), Triple(145.0, 5, false to 2))),
            base.plusSeconds(2 * 86_400)
        )
        val recap2 = SessionRecap.build(s2, TrainingLog().saveGym(fullLB).isolating(listOf(s2, s1)), s2.finishedAt!!, utc, monFields)
        assertEquals(2, recap2.workoutNumber)
        assertTrue(recap2.milestones.any { it.kind == SessionMilestone.Kind.e1rmPR && it.exercise == Exercise.benchPress })
        assertTrue(recap2.headlineReward.contains("1 Personal Record"))

        val recap1WithFuture = SessionRecap.build(s1, TrainingLog().saveGym(fullLB).isolating(listOf(s2, s1)), s2.finishedAt!!, utc, monFields)
        assertEquals(recap1, recap1WithFuture)

        // Load PR when heavier weight has lower e1RM (135x10 vs 155x2)
        val l1 = makeSession(fullLB, Split.push, listOf(Exercise.benchPress to listOf(Triple(135.0, 10, false to 2))), base)
        val l2 = makeSession(fullLB, Split.push, listOf(Exercise.benchPress to listOf(Triple(155.0, 2, false to 2))), base.plusSeconds(86_400))
        val loadRecap = SessionRecap.build(l2, TrainingLog().isolating(listOf(l1)), l2.finishedAt!!, utc, monFields)
        assertFalse(loadRecap.milestones.any { it.kind == SessionMilestone.Kind.e1rmPR })
        assertTrue(loadRecap.milestones.any { it.kind == SessionMilestone.Kind.loadPR })

        // Unlocked step-up after 2 comfortable sessions
        val comfortableSets = listOf(Triple(135.0, 5, false to 3), Triple(135.0, 4, false to 3), Triple(135.0, 3, false to 3))
        val u1 = makeSession(fullLB, Split.push, listOf(Exercise.benchPress to comfortableSets), base)
        val u2 = makeSession(fullLB, Split.push, listOf(Exercise.benchPress to comfortableSets), base.plusSeconds(3 * 86_400))
        val uRecap = SessionRecap.build(u2, TrainingLog().saveGym(fullLB).isolating(listOf(u2, u1)), u2.finishedAt!!, utc, monFields)
        assertTrue(uRecap.milestones.any { it.kind == SessionMilestone.Kind.unlockedProgress && it.detail.contains("140 lb") })

        // Weekly goal hit + 3-week streak across DST transition
        val chicago = ZoneId.of("America/Chicago")
        val w1 = ZonedDateTime.of(2026, 3, 3, 9, 0, 0, 0, chicago).toInstant()
        val w2 = ZonedDateTime.of(2026, 3, 10, 9, 0, 0, 0, chicago).toInstant()
        val w3 = ZonedDateTime.of(2026, 3, 17, 9, 0, 0, 0, chicago).toInstant()
        val sp1 = makeSession(fullLB, Split.push, listOf(Exercise.benchPress to listOf(Triple(135.0, 5, false to 2))), w1)
        val sp2 = makeSession(fullLB, Split.push, listOf(Exercise.benchPress to listOf(Triple(135.0, 5, false to 2))), w2)
        val sp3 = makeSession(fullLB, Split.push, listOf(Exercise.benchPress to listOf(Triple(135.0, 5, false to 2), Triple(135.0, 5, false to 2))), w3)
        val goalLog = TrainingLog().copy(weeklyGoal = mapOf(TrainingGroup.push to 2, TrainingGroup.pull to 12, TrainingGroup.legs to 12))
            .isolating(listOf(sp3, sp2, sp1))
        val spRecap = SessionRecap.build(sp3, goalLog, sp3.finishedAt!!, chicago, monFields)
        assertEquals(3, spRecap.weeklyStreak)
        assertTrue(spRecap.milestones.any { it.kind == SessionMilestone.Kind.weeklyGoalHit && it.group == TrainingGroup.push })
        assertTrue(spRecap.milestones.any { it.kind == SessionMilestone.Kind.streak })
    }

    @Test
    fun importedReviewsSha256IsolationHealthSyncOptInMetricsAndCorruptProtection() = runBlocking {
        val dir = Files.createTempDirectory("hf-reviews").toFile()
        try {
            val logFile = File(dir, "training.json")
            val workoutId = UUID.randomUUID()
            val strength = HealthWorkout(
                id = workoutId,
                title = "Strength training",
                activity = HealthWorkout.Activity.strength,
                source = "Fixture Watch",
                startedAt = base.minusSeconds(3600),
                endedAt = base,
                duration = 3600.0,
                kilocalories = 417.0,
                averageHeartRate = 132.0,
                maximumHeartRate = 165.0,
                effortScore = 7.0
            )
            val client = object : WorkoutHealthClient {
                override val available: Boolean = true
                var samples: List<HealthWorkout> = listOf(strength)
                override suspend fun workoutReadPrompt() = WorkoutReadPrompt.unnecessary
                override suspend fun authorize(includeMetrics: Boolean) {}
                override suspend fun workouts(includeMetrics: Boolean) = samples
            }

            val store = WorkoutStore(LocalLog(logFile), healthClient = client, now = { base })
            assertTrue(store.choose(bwLB))
            store.health.set(HealthScope.read, true, store)
            assertNull(store.health.workouts.first().averageHeartRate) // metrics not yet opted in
            store.health.set(HealthScope.metrics, true, store)
            assertEquals(132.0, store.health.workouts.first().averageHeartRate)

            val review = WorkoutReview(
                split = Split.push, effort = 8,
                feelings = mapOf(Muscle.chest to WorkoutReview.Feeling.sore, Muscle.triceps to WorkoutReview.Feeling.fine),
                notes = "Incline and dips"
            )
            assertTrue(store.health.reviewWorkout(workoutId, review, store))
            assertEquals(mapOf(Muscle.chest to 60, Muscle.triceps to 100, Muscle.shoulders to 70), store.recoverySnapshot())

            // Verify SHA-256 key isolation: private review file contains notes & hashed key, NEVER workout UUID or telemetry
            val namespace = store.log.health!!.reviewStoreID!!
            val revStore = ImportedReviews(logFile, namespace)
            val localText = logFile.readText()
            val privateText = revStore.file.readText()
            assertTrue(privateText.contains("Incline and dips"))
            assertTrue(privateText.contains(revStore.key(workoutId)))
            assertFalse(localText.contains("Incline and dips"))
            for (secret in listOf(workoutId.toString(), "Fixture Watch", "averageHeartRate", "kilocalories")) {
                assertFalse("Secret $secret leaked to local log", localText.contains(secret, ignoreCase = true))
                assertFalse("Secret $secret leaked to private reviews", privateText.contains(secret, ignoreCase = true))
            }

            // Corrupt review file is never overwritten
            revStore.file.writeText("unreadable")
            assertFalse(store.health.reviewWorkout(workoutId, null, store))
            assertNotNull(store.health.reviewIssue)
            assertEquals("unreadable", revStore.file.readText())

            // Reset wipes isolated reviews directory cleanly
            assertTrue(store.resetAllLocalData())
            assertFalse(revStore.file.parentFile.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun healthSyncDeferredDraftSheetReplanInFlightImportRaceAndPromptStatus() = runBlocking {
        val dir = Files.createTempDirectory("hf-health-races").toFile()
        try {
            var clock = base
            val swim = HealthWorkout(
                id = UUID.randomUUID(), title = "Swimming", activity = HealthWorkout.Activity.swim,
                source = "Pool", startedAt = base.minusSeconds(48 * 3600),
                endedAt = base.minusSeconds(46 * 3600), duration = 7200.0
            )
            var currentPrompt = WorkoutReadPrompt.unnecessary
            var onWorkoutsHook: (() -> Unit)? = null
            val client = object : WorkoutHealthClient {
                override val available: Boolean = true
                var samples: List<HealthWorkout> = listOf(swim)
                override suspend fun workoutReadPrompt(): WorkoutReadPrompt = currentPrompt
                override suspend fun authorize(includeMetrics: Boolean) {}
                override suspend fun workouts(includeMetrics: Boolean): List<HealthWorkout> {
                    onWorkoutsHook?.invoke()
                    onWorkoutsHook = null
                    return samples
                }
            }

            // Deferred replan while draft sheet is open
            val store = WorkoutStore(LocalLog(File(dir, "deferred.json")), healthClient = client, now = { clock })
            assertTrue(store.choose(store.log.gyms[0]))
            store.switchTo(Split.fresh)
            val baseline = store.exercises
            store.beginDraftSheet()
            store.health.set(HealthScope.read, true, store)
            assertEquals(baseline, store.exercises) // deferred while sheet open
            store.endDraftSheet()
            val fatigued = store.exercises
            assertNotEquals(baseline, fatigued)

            // Advancing clock past 48h expiry restores baseline on refresh
            clock = base.plusSeconds(3 * 3600)
            store.health.refresh(store)
            assertEquals(baseline, store.exercises)

            // Prompt == needed clears snapshot
            currentPrompt = WorkoutReadPrompt.needed
            store.health.refresh(store)
            assertTrue(store.health.workouts.isEmpty())

            // In-flight refresh during applyImport cannot repopulate workouts
            currentPrompt = WorkoutReadPrompt.unnecessary
            clock = base
            store.health.refresh(store)
            assertEquals(1, store.health.workouts.size)
            val cleanPreview = LogImportPreview.inspect(LocalLog.encode(TrainingLog().saveGym(bwLB)), now = base)
            onWorkoutsHook = { store.applyImport(cleanPreview) }
            store.health.refresh(store)
            assertNull(store.log.health)
            assertTrue(store.health.workouts.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }
}
