package app.hearthfit.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

class DataTransferAndExportTests {

    private val base = Instant.ofEpochSecond(1_760_000_000)

    @Test
    fun csvExporterHeaderRfc4180EscapingChronologicalOrderUnitsAndActiveInclusion() {
        assertEquals("date,exercise,set_type,weight,unit,reps,effort", CSVExporter.header)
        assertEquals(CSVExporter.header + "\r\n", CSVExporter.export(TrainingLog()))

        // RFC-4180 escaping
        assertEquals("Bench press", CSVExporter.escape("Bench press"))
        assertEquals("\"Press, incline\"", CSVExporter.escape("Press, incline"))
        assertEquals("\"Say \"\"hi\"\"\"", CSVExporter.escape("Say \"hi\""))
        assertEquals("\"line1\nline2\"", CSVExporter.escape("line1\nline2"))
        assertEquals("\"line1\rline2\"", CSVExporter.escape("line1\rline2"))
        assertEquals("\"A\r\nB\"", CSVExporter.escape("A\r\nB"))

        val lbMicro = Gym("LB Micro", setOf(Equipment.barbell, Equipment.bench, Equipment.rack), WeightUnit.lb)
            .withInventory(LoadRange(45.0, 0.5, 315.0), Equipment.barbell)
        val kgGym = Gym("KG Gym", setOf(Equipment.dumbbells), WeightUnit.kg)

        var log = TrainingLog().saveGym(lbMicro)
        val s1 = base.plusSeconds(30)
        val s2 = base.plusSeconds(90)
        val lbPlan = WorkoutPlan(
            lbMicro, Split.push, 30,
            listOf(PlannedLift(Exercise.benchPress, listOf(SetTarget(45.0, 10, isWarmup = true), SetTarget(135.5, 5)))),
            isReplay = true
        )
        log = log.begin(lbPlan, base)
            .let { it.record(it.active!!.next!!, 45.0, 10, null, s1) }
            .let { it.record(it.active!!.next!!, 135.5, 5, 2, s2) }
            .end(base.plusSeconds(200))

        // Newer KG session
        val s3 = base.plusSeconds(3600)
        val kgPlan = WorkoutPlan(kgGym, Split.pull, 30, listOf(PlannedLift(Exercise.curl, listOf(SetTarget(12.5, 10)))), isReplay = true)
        log = log.saveGym(kgGym).begin(kgPlan, s3)
            .let { it.record(it.active!!.next!!, 12.5, 10, 1, s3) }
            .end(s3.plusSeconds(120))

        // Active workout with 1 logged set included chronologically
        val activeAt = base.plusSeconds(7200)
        val s4 = activeAt.plusSeconds(10)
        val activePlan = WorkoutPlan(kgGym, Split.pull, 30, listOf(PlannedLift(Exercise.curl, listOf(SetTarget(12.5, 12)))), isReplay = true)
        log = log.begin(activePlan, activeAt)
            .let { it.record(it.active!!.next!!, 12.5, 12, 3, s4) }

        val csv = CSVExporter.export(log)
        assertTrue(csv.endsWith("\r\n"))
        val lines = csv.split("\r\n")
        assertEquals(6, lines.size)
        assertEquals(CSVExporter.header, lines[0])
        assertEquals("${DateTimeFormatter.ISO_INSTANT.format(s1)},Bench press,warmup,45,lb,10,", lines[1])
        assertEquals("${DateTimeFormatter.ISO_INSTANT.format(s2)},Bench press,working,135.5,lb,5,2", lines[2])
        assertEquals("${DateTimeFormatter.ISO_INSTANT.format(s3)},Dumbbell curl,working,12.5,kg,10,1", lines[3])
        assertEquals("${DateTimeFormatter.ISO_INSTANT.format(s4)},Dumbbell curl,working,12.5,kg,12,3", lines[4])
        assertEquals("", lines[5])
    }

    @Test
    fun iosSwiftCodableV1FrozenSnapshotAndAlternatingArrayRoundTrip() {
        val gymID = "11111111-1111-1111-1111-111111111111"
        val activeID = "22222222-2222-2222-2222-222222222222"
        val historyID = "33333333-3333-3333-3333-333333333333"

        // Exact frozen iOS Swift Codable v1 snapshot (Apple Reference Date doubles, alternating-array maps)
        val frozenSwiftJson = """
        {
          "version": 1,
          "gyms": [
            {
              "id": "$gymID",
              "name": "Garage 01c70c8",
              "equipment": ["barbell", "bench", "rack", "dumbbells", "pullUpBar"],
              "unit": "lb",
              "bar": { "minimum": 45, "increment": 2.5, "maximum": 365 },
              "dumbbell": { "minimum": 5, "increment": 2.5, "maximum": 75 },
              "barPlates": [45, 25, 10, 5, 2.5],
              "barPlatePairs": [45, 2, 25, 1, 10, 2, 5, 1, 2.5, 1]
            }
          ],
          "selectedGymID": "$gymID",
          "defaultSplit": "Push",
          "pausedDays": ["Upper / Lower", "Lower body"],
          "minutes": 45,
          "preferences": ["benchPress", "Preferred", "lateralRaise", "Exclude"],
          "preferenceNotes": ["lateralRaise", "Shoulder pinch"],
          "weeklyGoal": ["Push", 12, "Pull", 10, "Legs", 14],
          "active": {
            "id": "$activeID",
            "plan": {
              "gym": {
                "id": "$gymID",
                "name": "Garage 01c70c8",
                "equipment": ["barbell", "bench", "rack", "dumbbells", "pullUpBar"],
                "unit": "lb",
                "bar": { "minimum": 45, "increment": 2.5, "maximum": 365 },
                "dumbbell": { "minimum": 5, "increment": 2.5, "maximum": 75 },
                "barPlates": [45, 25, 10, 5, 2.5],
                "barPlatePairs": [45, 2, 25, 1, 10, 2, 5, 1, 2.5, 1]
              },
              "split": "Push",
              "minutes": 45,
              "lifts": [
                {
                  "exercise": "benchPress",
                  "sets": [
                    { "load": 45, "reps": 10, "isWarmup": true },
                    { "load": 95, "reps": 5, "isWarmup": false },
                    { "load": 100, "reps": 4, "isWarmup": false }
                  ]
                }
              ]
            },
            "startedAt": 800000000,
            "completed": [
              {
                "exercise": "benchPress",
                "actual": { "load": 45, "reps": 10, "isWarmup": true },
                "repsInReserve": 3,
                "loggedAt": 800000060
              }
            ],
            "restUntil": 800000120
          },
          "history": [
            {
              "id": "$historyID",
              "plan": {
                "gym": {
                  "id": "$gymID",
                  "name": "Garage 01c70c8",
                  "equipment": ["barbell", "bench", "rack", "dumbbells", "pullUpBar"],
                  "unit": "lb",
                  "bar": { "minimum": 45, "increment": 2.5, "maximum": 365 },
                  "dumbbell": { "minimum": 5, "increment": 2.5, "maximum": 75 },
                  "barPlates": [45, 25, 10, 5, 2.5],
                  "barPlatePairs": [45, 2, 25, 1, 10, 2, 5, 1, 2.5, 1]
                },
                "split": "Pull",
                "minutes": 30,
                "lifts": [
                  {
                    "exercise": "curl",
                    "sets": [{ "load": 22.5, "reps": 10, "isWarmup": false }]
                  }
                ]
              },
              "startedAt": 799900000,
              "completed": [
                {
                  "exercise": "curl",
                  "actual": { "load": 22.5, "reps": 10, "isWarmup": false },
                  "repsInReserve": 2,
                  "loggedAt": 799900120
                }
              ],
              "finishedAt": 799900600
            }
          ]
        }
        """.trimIndent()

        val decoded = LocalLog.decode(frozenSwiftJson.toByteArray(Charsets.UTF_8))
        assertTrue(decoded.isValid)
        assertEquals(1, decoded.version)
        assertNull(decoded.health)
        assertEquals(Split.push, decoded.defaultSplit)
        assertEquals(mapOf(TrainingMethod.upperLower to Split.lower), decoded.pausedDays)
        assertEquals(
            mapOf(Exercise.benchPress to Preference.preferred, Exercise.lateralRaise to Preference.excluded),
            decoded.preferences
        )
        assertEquals(mapOf(Exercise.lateralRaise to "Shoulder pinch"), decoded.preferenceNotes)
        assertEquals(
            mapOf(TrainingGroup.push to 12, TrainingGroup.pull to 10, TrainingGroup.legs to 14),
            decoded.weeklyGoal
        )
        val gym = decoded.gym!!
        assertEquals(mapOf(45.0 to 2, 25.0 to 1, 10.0 to 2, 5.0 to 1, 2.5 to 1), gym.barPlatePairs)
        assertEquals(InstantSerializer.fromAppleReferenceSeconds(800_000_120.0), decoded.active!!.restUntil)
        assertEquals(UUID.fromString(historyID), decoded.history.first().id)
        assertNull(decoded.active!!.completed.first().id)
        assertEquals("count-1", decoded.active!!.currentRestToken)
        assertEquals(true, decoded.effectiveRestAlertsEnabled)
        assertEquals(true, decoded.effectiveAnchorHeavyBarbellFirst)

        // Round-trip encode -> decode preserves 100% equality AND writes Swift-compatible alternating arrays
        val reencoded = LocalLog.encode(decoded)
        val reencodedText = String(reencoded, Charsets.UTF_8)
        assertTrue(reencodedText.contains("\"barPlatePairs\":[45.0,2,25.0,1,10.0,2,5.0,1,2.5,1]"))
        assertTrue(reencodedText.contains("\"weeklyGoal\":[\"Legs\",14,\"Pull\",10,\"Push\",12]"))
        assertEquals(decoded, LocalLog.decode(reencoded))

        // Object-form dictionaries also decode cleanly for interoperability
        val objectFormJson = """
        {
          "version": 1,
          "gyms": [{
            "id": "$gymID",
            "name": "Obj Gym",
            "equipment": ["barbell"],
            "unit": "lb",
            "bar": { "minimum": 45, "increment": 5, "maximum": 315 },
            "dumbbell": { "minimum": 5, "increment": 5, "maximum": 50 },
            "barPlates": [45, 25],
            "barPlatePairs": {"45.0": 2, "25.0": 1}
          }],
          "selectedGymID": "$gymID",
          "defaultSplit": "Full body",
          "minutes": 30,
          "preferences": {"benchPress": "Preferred"},
          "weeklyGoal": {"Push": 12, "Pull": 12, "Legs": 12},
          "health": {"importWorkouts": false, "useForRecovery": true, "saveWorkouts": true, "pending": []},
          "history": []
        }
        """.trimIndent()
        val objDecoded = LocalLog.decode(objectFormJson.toByteArray(Charsets.UTF_8))
        assertTrue(objDecoded.isValid)
        assertEquals(mapOf(45.0 to 2, 25.0 to 1), objDecoded.gym!!.barPlatePairs)
        assertEquals(mapOf(Exercise.benchPress to Preference.preferred), objDecoded.preferences)
    }

    @Test
    fun logImportPreviewValidationLimitsFutureGuardAndHealthStripping() = runBlocking {
        val dir = Files.createTempDirectory("hf-import").toFile()
        try {
            val gym = Gym("Garage", setOf(Equipment.barbell, Equipment.bench, Equipment.rack, Equipment.dumbbells))
                .withInventory(LoadRange.exact(listOf(45.0, 95.0, 135.0, 185.0))!!, Equipment.barbell)
            var source = TrainingLog().saveGym(gym)
                .chooseMethod(TrainingMethod.pushPullLegs)
                .setPreference(Preference.preferred, Exercise.benchPress, "Favorite")
                .setPreference(Preference.neutral, Exercise.curl, "Track tempo")
                .copy(
                    strengthProfile = StrengthProfile(
                        experience = StrengthProfile.Experience.regular,
                        references = mapOf(Exercise.benchPress to StrengthReference(135.0, WeightUnit.lb, 5))
                    ),
                    health = HealthSettings(importWorkouts = true, useForRecovery = true, includeMetrics = true)
                )
            val plan = WorkoutPlan(gym, Split.push, 45, listOf(PlannedLift(Exercise.benchPress, listOf(SetTarget(45.0, 10, true), SetTarget(135.0, 5)))), isReplay = true)
            source = source.begin(plan, base)
                .let { it.record(it.active!!.next!!, 45.0, 10, null, base.plusSeconds(30)) }
                .let { it.record(it.active!!.next!!, 135.0, 5, 2, base.plusSeconds(90)) }
                .end(base.plusSeconds(300))
                .saveRoutine(
                    SavedRoutine(
                        name = "Bench",
                        split = Split.push,
                        minutes = 45,
                        unit = WeightUnit.lb,
                        lifts = listOf(SavedRoutineLift(exercise = Exercise.benchPress, sets = listOf(SetTarget(135.0, 5)))),
                        updatedAt = base
                    )
                )

            val bytes = LocalLog.encode(source)
            val preview = LogImportPreview.inspect(bytes, now = base.plusSeconds(600))
            assertEquals(source.gyms.size, preview.gymCount)
            assertEquals(1, preview.workoutCount)
            assertEquals(2, preview.setCount)
            assertEquals(1, preview.routineCount)
            assertEquals(2, preview.preferenceCount) // 1 rated + 1 neutral with note
            assertTrue(preview.hasStrengthProfile)
            assertFalse(preview.hasActiveWorkout)
            assertEquals(source, preview.log)

            // Rejections: corrupt, oversized (>25 MiB), wrong version, future-dated active & recovery override
            assertThrowsTrainingError(TrainingError.incompatibleFile) {
                LogImportPreview.inspect("{bad json".toByteArray(), now = base)
            }
            assertThrowsTrainingError(TrainingError.incompatibleFile) {
                LogImportPreview.inspect(ByteArray(LogImportPreview.maxImportBytes + 1) { 0x20 }, now = base)
            }
            val wrongVersion = String(bytes, Charsets.UTF_8).replace("\"version\":1", "\"version\":99").toByteArray()
            assertThrowsTrainingError(TrainingError.incompatibleFile) {
                LogImportPreview.inspect(wrongVersion, now = base)
            }

            // Future-dated active session (tomorrow) rejected
            val bw = Gym.starters[2]
            val bwPlan = WorkoutPlan(bw, Split.full, 30, listOf(PlannedLift(Exercise.pushUp, listOf(SetTarget(0.0, 10)))))
            val futureActive = TrainingLog().saveGym(bw).begin(bwPlan, base.plusSeconds(86_400))
            assertThrowsTrainingError(TrainingError.incompatibleFile) {
                LogImportPreview.inspect(LocalLog.encode(futureActive), now = base)
            }

            // Future-dated recovery override (14 days ahead) rejected
            val futureOverride = TrainingLog().saveGym(bw).setRecoveryOverride(40, Muscle.chest, base.plusSeconds(14 * 86_400))
            assertThrowsTrainingError(TrainingError.incompatibleFile) {
                LogImportPreview.inspect(LocalLog.encode(futureOverride), now = base)
            }

            // WorkoutStore.applyImport strips health settings & refuses while active
            val store = WorkoutStore(LocalLog(File(dir, "store.json")), now = { base.plusSeconds(600) })
            assertTrue(store.choose(bw))
            store.start()
            assertFalse(store.applyImport(preview))
            assertEquals(TrainingError.active.errorDescription, store.message)
            store.end()

            assertTrue(store.applyImport(preview))
            assertNull(store.log.health) // health settings stripped!
            assertEquals(source.history, store.log.history)
            assertEquals(source.savedRoutines, store.log.savedRoutines)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun workoutExportFormatterCanonicalNamesSupersetsRpeVolumeTbdAndPrivacy() {
        // All 100 exercises have non-empty Bevel canonical names
        assertEquals(100, Exercise.entries.size)
        for (ex in Exercise.entries) {
            assertTrue("Missing Bevel name for $ex", ex.bevelCanonicalName.trim().isNotEmpty())
        }
        assertEquals("Barbell Bench Press", Exercise.benchPress.bevelCanonicalName)
        assertEquals("Dumbbell Goblet Squat", Exercise.gobletSquat.bevelCanonicalName)
        assertEquals("Kettlebell Goblet Squat", Exercise.kettlebellSquat.bevelCanonicalName)
        assertEquals("Cable Face Pull", Exercise.facePull.bevelCanonicalName)

        val secretGym = "Downtown Secret Basement Gym"
        val secretNotes = "Left shoulder pinchy after 5pm"
        val gym = Gym(secretGym, Equipment.entries.toSet(), WeightUnit.lb)
        val supersetID = UUID.randomUUID()
        val start = ZonedDateTime.of(2026, 12, 20, 12, 0, 0, 0, ZoneOffset.UTC).toInstant()

        val lifts = listOf(
            PlannedLift(Exercise.benchPress, listOf(SetTarget(45.0, 8, isWarmup = true), SetTarget(135.0, 8), SetTarget(135.0, 8))),
            PlannedLift(Exercise.lateralRaise, listOf(SetTarget(15.0, 12)), supersetID),
            PlannedLift(Exercise.cablePushdown, listOf(SetTarget(40.0, 12)), supersetID),
            PlannedLift(Exercise.pullUp, listOf(SetTarget(25.0, 8))),
            PlannedLift(Exercise.plankUpDown, listOf(SetTarget(0.0, 20)))
        )
        val efforts = listOf(null, 2, 0, 3, null, 4, null)
        var session = TrainingSession.create(WorkoutPlan(gym, Split.push, 45, lifts, isReplay = true), start)
        var i = 0
        while (session.next != null) {
            val pos = session.next!!
            session = session.recording(pos, pos.target.load, pos.target.reps, efforts[i], start.plusSeconds((i + 1) * 60L))
            i += 1
        }
        session = session.finishing(start.plusSeconds(34 * 60L))
            .withReview(WorkoutReview(split = Split.push, effort = 8, notes = secretNotes))

        val doc = WorkoutExportFormatter.format(session, WorkoutExportOptions(includeWarmups = true, includeRPE = true), ZoneOffset.UTC)
        assertEquals("Push Workout — Hearth Fit", doc.title)
        assertEquals("Dec 20, 2026 · 34 min", doc.subtitle)
        assertEquals(5, doc.exerciseCount)
        assertEquals(6, doc.workingSetCount)
        assertEquals("3,200 lb", doc.totalVolumeDisplay)
        assertEquals("2A", doc.entries[1].label)
        assertEquals("Superset with 2B", doc.entries[1].supersetPartnerLabel)
        assertEquals("15 lb each", doc.entries[1].sets[0].loadDisplay)
        assertEquals("Bodyweight + 25 lb", doc.entries[3].sets[0].loadDisplay)
        assertTrue(doc.entries[4].isCore)
        assertTrue(doc.plainText.contains("Set 1: 135 lb × 8 (RPE 8)"))
        assertTrue(doc.plainText.contains("Set 2: 135 lb × 8 (RPE 10)"))
        assertTrue(doc.plainText.contains("Summary: 6 working sets · 5 exercises · 3,200 lb total volume"))

        // Privacy: gym name and review notes NEVER appear
        assertFalse(doc.plainText.contains(secretGym))
        assertFalse(doc.plainText.contains(secretNotes))

        // includeWarmups = false & includeRPE = false
        val stripped = WorkoutExportFormatter.format(session, WorkoutExportOptions(includeWarmups = false, includeRPE = false), ZoneOffset.UTC)
        assertFalse(stripped.plainText.contains("Warm-up"))
        assertFalse(stripped.plainText.contains("RPE"))

        // Unconfirmed / unresolved lifts format as Weight TBD and are excluded from volume
        val routine = SavedRoutine(
            name = "Bench Day", split = Split.push, minutes = 30, unit = WeightUnit.lb,
            lifts = listOf(
                SavedRoutineLift(exercise = Exercise.benchPress, sets = listOf(SetTarget(0.0, 5)), weightUnconfirmed = true),
                SavedRoutineLift(exercise = Exercise.floorPress, sets = listOf(SetTarget(40.0, 8)))
            )
        )
        val routineDoc = WorkoutExportFormatter.format(routine, gym)
        assertEquals("Weight TBD", routineDoc.entries[0].sets[0].loadDisplay)
        assertEquals("640 lb", routineDoc.totalVolumeDisplay)
        assertTrue(routineDoc.plainText.contains("Set 1: Weight TBD × 5"))
    }

    @Test
    fun duplicateSessionAndSetIdsHistoricalPlateTamperingAndInvalidRestMetadataRejected() {
        val bw = Gym.starters[2]
        val plan = WorkoutPlan(
            bw, Split.push, 20,
            listOf(PlannedLift(Exercise.pushUp, listOf(SetTarget(0.0, 10), SetTarget(0.0, 10)))),
            isReplay = true
        )
        var log = TrainingLog().saveGym(bw).begin(plan, base)
        log = log.record(log.active!!.next!!, 0.0, 10, 2, base.plusSeconds(30))
        log = log.record(log.active!!.next!!, 0.0, 10, 2, base.plusSeconds(60))
        log = log.end(base.plusSeconds(120))
        assertTrue(log.isValid)
        val session = log.history.first()
        val ids = session.completed.mapNotNull { it.id }
        assertEquals(2, ids.size)
        assertEquals(2, ids.toSet().size)

        // Duplicate session UUID in history rejected
        val dupHistory = log.copy(history = listOf(session, session))
        assertFalse(dupHistory.isValid)
        assertThrowsTrainingError(TrainingError.incompatibleFile) {
            LogImportPreview.inspect(HearthJson.encodeToString(TrainingLog.serializer(), dupHistory).toByteArray(), now = base.plusSeconds(300))
        }

        // Duplicate session UUID across active & history rejected
        val dupActive = log.copy(active = session.copy(finishedAt = null))
        assertFalse(dupActive.isValid)
        assertThrowsTrainingError(TrainingError.incompatibleFile) {
            LogImportPreview.inspect(HearthJson.encodeToString(TrainingLog.serializer(), dupActive).toByteArray(), now = base.plusSeconds(300))
        }

        // Duplicate LoggedSet UUID rejected
        val dupSetSession = session.copy(completed = listOf(session.completed[0], session.completed[1].copy(id = session.completed[0].id)))
        val dupSetLog = log.copy(history = listOf(dupSetSession))
        assertFalse(dupSetLog.isValid)
        assertThrowsTrainingError(TrainingError.incompatibleFile) {
            LogImportPreview.inspect(HearthJson.encodeToString(TrainingLog.serializer(), dupSetLog).toByteArray(), now = base.plusSeconds(300))
        }

        // Active workout with selectedGymID == null or mismatched gym rejected
        val activeBase = TrainingLog().saveGym(bw).begin(plan, base)
        assertFalse(activeBase.copy(selectedGymID = null).isValid)
        val renamedGyms = activeBase.gyms.map { if (it.id == bw.id) it.copy(name = "Other") else it }
        assertFalse(activeBase.copy(gyms = renamedGyms).isValid)

        // Invalid restStartedAt > restUntil and orphan restStartedAt rejected
        val resting = activeBase.record(activeBase.active!!.next!!, 0.0, 10, 2, base.plusSeconds(30)).active!!
        assertFalse(resting.copy(restStartedAt = resting.restUntil!!.plusSeconds(10)).isValid)
        assertFalse(resting.copy(restUntil = null, restStartedAt = base).isValid)
        // Legacy restStartedAt == null is valid and backfills cleanly on adjustRest
        val legacyRest = resting.copy(restStartedAt = null)
        assertTrue(legacyRest.isValid)
        assertEquals(base.plusSeconds(30), legacyRest.adjustingRest(15, base.plusSeconds(40)).restStartedAt)

        // Historical sessions validate against their own frozen gym's plate counts
        var plateLog = TrainingLog()
        for (pairs in listOf(2, 1)) {
            val g = Gym.starters[0].copy(
                barPlates = listOf(10.0),
                barPlatePairs = mapOf(10.0 to pairs),
                usePlateIncrements = true
            )
            plateLog = plateLog.saveGym(g)
            val load = 45.0 + pairs * 20.0
            val p = WorkoutPlan(g, Split.push, 20, listOf(PlannedLift(Exercise.benchPress, listOf(SetTarget(load, 5)))))
            val t = base.plusSeconds((2 - pairs) * 3600L)
            plateLog = plateLog.begin(p, t)
                .let { it.record(it.active!!.next!!, load, 5, 2, t) }
                .end(t.plusSeconds(60))
        }
        assertTrue(plateLog.isValid)
        val tamperedNewest = plateLog.history[0].copy(
            completed = listOf(plateLog.history[0].completed[0].copy(actual = SetTarget(85.0, 5)))
        )
        val tamperedLog = plateLog.copy(history = listOf(tamperedNewest, plateLog.history[1]))
        assertFalse(tamperedLog.isValid)
        assertThrowsTrainingError(TrainingError.incompatibleFile) {
            LocalLog.decode(HearthJson.encodeToString(TrainingLog.serializer(), tamperedLog).toByteArray())
        }
    }

    @Test
    fun localLogDecodeRejectsMissingMandatoryV1KeysAndNonObjectsWhileAllowingMinimalV1() {
        val gymID = "11111111-1111-1111-1111-111111111111"
        val minimalV1 = mapOf(
            "version" to "1",
            "gyms" to """[{
                "id": "$gymID",
                "name": "Minimal",
                "equipment": ["dumbbells"],
                "unit": "lb",
                "bar": { "minimum": 45, "increment": 5, "maximum": 315 },
                "dumbbell": { "minimum": 5, "increment": 5, "maximum": 50 }
            }]""",
            "defaultSplit" to "\"Full body\"",
            "minutes" to "30",
            "preferences" to "[]",
            "weeklyGoal" to """["Push", 12, "Pull", 12, "Legs", 12]""",
            "history" to "[]"
        )

        fun buildJson(entries: Map<String, String>): String =
            entries.entries.joinToString(prefix = "{", postfix = "}") { (k, v) -> "\"$k\":$v" }

        // Minimal v1 with ONLY the 7 original mandatory keys decodes cleanly
        val decoded = LocalLog.decode(buildJson(minimalV1).toByteArray(Charsets.UTF_8))
        assertTrue(decoded.isValid)
        assertEquals(1, decoded.version)
        assertNull(decoded.selectedGymID)
        assertNull(decoded.routines)

        // Empty objects, arbitrary JSON objects, arrays, and primitives are all rejected
        val malformedPayloads = listOf(
            "{}",
            """{"version": 1}""",
            """{"foo": "bar"}""",
            "[]",
            "null",
            "42",
            "\"training\""
        )
        for (payload in malformedPayloads) {
            val bytes = payload.toByteArray(Charsets.UTF_8)
            assertThrowsTrainingError(TrainingError.incompatibleFile) {
                LocalLog.decode(bytes)
            }
            assertThrowsTrainingError(TrainingError.incompatibleFile) {
                LogImportPreview.inspect(bytes, now = base)
            }
        }

        // Omitting ANY single mandatory v1 key (including history and gyms) is rejected
        for (missingKey in minimalV1.keys) {
            val withoutKey = buildJson(minimalV1 - missingKey).toByteArray(Charsets.UTF_8)
            assertThrowsTrainingError(TrainingError.incompatibleFile) {
                LocalLog.decode(withoutKey)
            }
            assertThrowsTrainingError(TrainingError.incompatibleFile) {
                LogImportPreview.inspect(withoutKey, now = base)
            }
        }
    }

    @Test
    fun localLogSaveNonAtomicFallbackPreservesAndRestoresBackup() {
        val dir = Files.createTempDirectory("hf-bak-fallback").toFile()
        try {
            val target = File(dir, "training.json").toPath()
            val backup = File(dir, "training.json.bak").toPath()
            val originalContent = "original-snapshot"
            Files.writeString(target, originalContent)

            // Failure during non-atomic move restores previous file even if target was removed
            val failingTmp = File(dir, "tmp-fail.json").toPath()
            Files.writeString(failingTmp, "new-snapshot-fail")
            var threw = false
            try {
                LocalLog.replaceFile(
                    source = failingTmp,
                    target = target,
                    moveAtomically = { _, _ -> throw AtomicMoveNotSupportedException("src", "dst", "unsupported") },
                    moveNonAtomically = { _, to ->
                        Files.deleteIfExists(to)
                        throw IOException("simulated mid-replace failure")
                    }
                )
            } catch (_: IOException) {
                threw = true
            }
            assertTrue(threw)
            assertEquals(originalContent, Files.readString(target))
            assertFalse(Files.exists(backup))

            // Success during non-atomic move writes new content and deletes .bak
            val okTmp = File(dir, "tmp-ok.json").toPath()
            val updatedContent = "updated-snapshot"
            Files.writeString(okTmp, updatedContent)
            LocalLog.replaceFile(
                source = okTmp,
                target = target,
                moveAtomically = { _, _ -> throw AtomicMoveNotSupportedException("src", "dst", "unsupported") }
            )
            assertEquals(updatedContent, Files.readString(target))
            assertFalse(Files.exists(backup))
            assertFalse(Files.exists(okTmp))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun unicodeExtendedGraphemeClusterLimitsAcrossNotesRoutinesProfileReviewAndStation() {
        val bicep = "💪"     // 2 UTF-16 code units, 1 extended grapheme cluster
        val lifter = "🏋️"    // 3 UTF-16 code units (surrogate pair + VS16), 1 extended grapheme cluster

        assertEquals(2, bicep.length)
        assertEquals(1, bicep.graphemeCount())
        assertEquals(3, lifter.length)
        assertEquals(1, lifter.graphemeCount())
        assertEquals(100, bicep.repeat(100).graphemeCount())
        assertEquals(200, bicep.repeat(100).length)
        assertEquals(100, lifter.repeat(100).graphemeCount())
        assertEquals(300, lifter.repeat(100).length)

        // TrainingLog preference notes (noteLimit = 160)
        val hundredBiceps = bicep.repeat(100)
        val hundredLifters = lifter.repeat(100)
        val maxNote = bicep.repeat(TrainingLog.noteLimit)
        val overNote = bicep.repeat(TrainingLog.noteLimit + 1)

        val log100Bicep = TrainingLog().setPreference(Preference.preferred, Exercise.benchPress, hundredBiceps)
        assertTrue(log100Bicep.isValid)
        val log100Lifter = TrainingLog().setPreference(Preference.preferred, Exercise.benchPress, hundredLifters)
        assertTrue(log100Lifter.isValid)
        val logMaxNote = TrainingLog().setPreference(Preference.preferred, Exercise.benchPress, maxNote)
        assertTrue(logMaxNote.isValid)
        assertThrowsTrainingError(TrainingError.noteTooLong) {
            TrainingLog().setPreference(Preference.preferred, Exercise.benchPress, overNote)
        }
        assertFalse(TrainingLog(preferenceNotes = mapOf(Exercise.benchPress to overNote)).isValid)
        assertThrowsTrainingError(TrainingError.incompatibleFile) {
            LocalLog.decode(
                HearthJson.encodeToString(
                    TrainingLog.serializer(),
                    TrainingLog(preferenceNotes = mapOf(Exercise.benchPress to overNote))
                ).toByteArray(Charsets.UTF_8)
            )
        }

        // SavedRoutine.name (nameLimit = 60)
        val sampleLift = SavedRoutineLift(exercise = Exercise.pushUp, sets = listOf(SetTarget(0.0, 10)))
        val routine60 = SavedRoutine(
            name = bicep.repeat(SavedRoutine.nameLimit),
            split = Split.full,
            minutes = 30,
            unit = WeightUnit.lb,
            lifts = listOf(sampleLift),
            updatedAt = base
        )
        assertTrue(routine60.isValid)
        assertTrue(routine60.copy(name = lifter.repeat(SavedRoutine.nameLimit)).isValid)
        assertFalse(routine60.copy(name = bicep.repeat(SavedRoutine.nameLimit + 1)).isValid)
        assertFalse(routine60.copy(name = lifter.repeat(SavedRoutine.nameLimit + 1)).isValid)

        // SavedRoutine.from truncates on grapheme boundaries, preserving all 60 emoji
        val fromOverLong = SavedRoutine.from(
            name = lifter.repeat(SavedRoutine.nameLimit + 5),
            lifts = listOf(PlannedLift(Exercise.pushUp, listOf(SetTarget(0.0, 10)))),
            gym = Gym.starters[2],
            split = Split.full,
            minutes = 30,
            pinned = emptySet(),
            updatedAt = base
        )
        assertTrue(fromOverLong.isValid)
        assertEquals(SavedRoutine.nameLimit, fromOverLong.name.graphemeCount())
        assertEquals(lifter.repeat(SavedRoutine.nameLimit), fromOverLong.name)

        // StrengthProfile.preferredName (nameLimit = 32)
        assertTrue(StrengthProfile(preferredName = bicep.repeat(StrengthProfile.nameLimit)).isValid)
        assertTrue(StrengthProfile(preferredName = lifter.repeat(StrengthProfile.nameLimit)).isValid)
        assertFalse(StrengthProfile(preferredName = bicep.repeat(StrengthProfile.nameLimit + 1)).isValid)
        assertFalse(StrengthProfile(preferredName = lifter.repeat(StrengthProfile.nameLimit + 1)).isValid)

        // WorkoutReview.notes (noteLimit = 500)
        assertTrue(WorkoutReview(notes = bicep.repeat(WorkoutReview.noteLimit)).isValid)
        assertTrue(WorkoutReview(notes = lifter.repeat(WorkoutReview.noteLimit)).isValid)
        assertFalse(WorkoutReview(notes = bicep.repeat(WorkoutReview.noteLimit + 1)).isValid)
        assertFalse(WorkoutReview(notes = lifter.repeat(WorkoutReview.noteLimit + 1)).isValid)

        // StationNote.station (limit = 40)
        val gymId = Gym.starters[0].id
        assertTrue(
            StationNote(gymId, Exercise.machineChestPress, bicep.repeat(40), 5, StationNote.Grip.middle).isValid
        )
        assertTrue(
            StationNote(gymId, Exercise.machineChestPress, lifter.repeat(40), 5, StationNote.Grip.middle).isValid
        )
        assertFalse(
            StationNote(gymId, Exercise.machineChestPress, bicep.repeat(41), 5, StationNote.Grip.middle).isValid
        )
        assertFalse(
            StationNote(gymId, Exercise.machineChestPress, lifter.repeat(41), 5, StationNote.Grip.middle).isValid
        )
    }

    private fun assertThrowsTrainingError(expected: TrainingError, block: () -> Unit) {
        try {
            block()
            throw AssertionError("Expected TrainingError.$expected but succeeded")
        } catch (e: TrainingException) {
            assertEquals(expected, e.error)
        }
    }
}
