package app.hearthfit.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.util.UUID
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.hypot

class MovementGuideAndRestTests {

    private fun resolveAssetsDir(sub: String): File {
        val candidates = listOf(
            File("../app/src/main/assets/$sub"),
            File("app/src/main/assets/$sub"),
            File("android/app/src/main/assets/$sub")
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate assets/$sub from ${File(".").absolutePath}")
    }

    @Test
    fun realExerciseGuidesJsonValidatesAllHundredExercisesAssetsPositionsAndAlternatingSides() {
        val motionDir = resolveAssetsDir("motion")
        val jsonFile = File(motionDir, "ExerciseGuides.json")
        assertTrue("ExerciseGuides.json must exist at ${jsonFile.absolutePath}", jsonFile.isFile)

        val catalog = MovementGuide.catalog(jsonFile.readBytes())
        assertEquals(Exercise.entries.toSet(), catalog.keys)
        assertEquals(100, catalog.size)

        val alternating = setOf(
            Exercise.bicycleCrunch, Exercise.birdDog, Exercise.crossBodyCurl, Exercise.deadBug,
            Exercise.lateralLunge, Exercise.mountainClimber, Exercise.plankShoulderTap, Exercise.swimmer
        )
        assertEquals(alternating, catalog.values.filter { it.clock.frames.size == 4 }.map { it.id }.toSet())

        val stageWidth = 260.0
        for (exercise in Exercise.entries) {
            val guide = catalog[exercise]!!
            assertEquals(2, guide.angles.toSet().size)
            assertEquals(2, guide.cues.toSet().size)
            assertEquals(2, guide.phase.toSet().size)

            // Verify real motion cover PNG (RGBA color type 6) and distinct MP4 angle files exist
            val coverFile = File(motionDir, "${MovementGuide.cover(exercise)}.png")
            assertTrue("Missing cover ${coverFile.name}", coverFile.isFile)
            val poster = coverFile.readBytes()
            assertTrue(poster.size > 26)
            assertEquals(6, poster[25].toInt() and 0xFF) // RGBA PNG

            val mp4A = File(motionDir, "${guide.movie(0)}.mp4")
            val mp4B = File(motionDir, "${guide.movie(1)}.mp4")
            assertTrue("Missing ${mp4A.name}", mp4A.isFile && mp4A.length() > 0)
            assertTrue("Missing ${mp4B.name}", mp4B.isFile && mp4B.length() > 0)
            assertFalse("${mp4A.name} and ${mp4B.name} should differ", mp4A.readBytes().contentEquals(mp4B.readBytes()))

            // Non-trivial landmark paths clear of lower-corner controls
            for (angleTracks in guide.tracks) {
                for (path in angleTracks) {
                    val start = path.first()
                    assertTrue(path.any { abs(it.x - start.x) > 0.005 || abs(it.y - start.y) > 0.005 })
                    assertTrue(
                        "Path overlaps corner button for ${exercise.title}",
                        path.all { pt ->
                            val x = minOf(pt.x, 1.0 - pt.x) * stageWidth
                            val y = (1.0 - pt.y) * stageWidth / 1.2
                            hypot(x - 26.0, y - 26.0) > 29.0
                        }
                    )
                }
            }

            // Positions and phase labels across every frame
            val clock = guide.clock
            var startFrame = 0
            for ((segment, count) in clock.frames.withIndex()) {
                val range = startFrame until (startFrame + count)
                for (frame in range) {
                    val seconds = frame.toDouble() / clock.fps.toDouble()
                    val pos = guide.position(seconds)
                    assertEquals(segment % 2, pos.cue)
                    assertEquals(segment / 2 + 1, pos.side)
                    val label = guide.phaseLabel(pos)
                    if (exercise in alternating) {
                        assertTrue("Expected side suffix in $label", label.endsWith("· ${pos.side}/2"))
                    } else {
                        assertEquals(guide.phase[pos.cue], label)
                    }
                    if (guide.timing != null) {
                        assertEquals(range, pos.path)
                        assertEquals(frame, pos.path.first + pos.sample)
                    } else {
                        assertEquals(MovementGuide.sample(seconds), pos.sample)
                    }
                }
                startFrame += count
            }

            // Clamped endpoints
            assertEquals(0, guide.position(-1.0).sample)
            val endPos = guide.position(clock.duration)
            assertEquals(clock.frames.size - 1, endPos.segment)
            assertEquals(if (guide.timing == null) 0 else endPos.path.count() - 1, endPos.sample)

            // Alternating guides show two visibly distinct sides
            if (exercise in alternating) {
                val first = clock.frames[0] - 1
                val second = clock.frames.take(3).sum() - 1
                for (angle in guide.tracks) {
                    assertTrue(
                        "$exercise should show two distinct sides",
                        angle.any { path -> hypot(path[first].x - path[second].x, path[first].y - path[second].y) > 0.01 }
                    )
                }
            }
        }

        // Subframe seek ticks and symmetric sample boundaries
        for (ex in listOf(Exercise.benchPress, Exercise.kettlebellRow, Exercise.crossBodyCurl, Exercise.mountainClimber)) {
            val clock = catalog[ex]!!.clock
            val lastTick = (clock.frameCount - 1) * (600 / clock.fps)
            for (tick in 0..lastTick step 5) {
                val t = tick.toDouble() / 600.0
                assertEquals(tick, clock.tick(t, 600))
                assertEquals(tick / (600 / clock.fps), clock.frame(t))
            }
            assertEquals(0, clock.tick(-1.0, 600))
            assertEquals(lastTick, clock.tick(clock.duration, 600))
        }

        // Symmetric 5-frame hold and reverse sample curve
        assertEquals(0, MovementGuide.sample(-1.0))
        assertEquals(0, MovementGuide.sample(5.0 / 30.0))
        assertEquals(1, MovementGuide.sample(6.0 / 30.0))
        assertEquals(54, MovementGuide.sample(59.0 / 30.0))
        assertEquals(54, MovementGuide.sample(65.0 / 30.0))
        assertEquals(53, MovementGuide.sample(66.0 / 30.0))
        assertEquals(0, MovementGuide.sample(4.0))

        // Timing validation & malformed guides/points rejected
        assertTrue(MovementGuide.Timing(listOf(42, 54), 30).isValid(96))
        assertTrue(MovementGuide.Timing(listOf(38, 40, 38, 40), 60).isValid(156))
        assertFalse(MovementGuide.Timing(listOf(0, 96), 30).isValid(96))
        assertFalse(MovementGuide.Timing(listOf(42, 54), 0).isValid(96))
        assertFalse(MovementGuide.Timing(listOf(42, 54, 42), 30).isValid(138))
        assertFalse(MovementGuide.Timing(listOf(42, 54), 30).isValid(95))

        assertThrowsSerialization {
            MovementGuide.catalog("""[{"id":"curl","angles":["Front"],"phase":[],"cues":[],"tracks":[]}]""")
        }
        for (badPoint in listOf("[-1,0]", "[0.3]", "[0,0.4,0]", "[0,1.1]")) {
            assertThrowsSerialization {
                HearthJson.decodeFromString(MovementGuide.Point.serializer(), badPoint)
            }
        }
    }

    @Test
    fun movementPlaybackTrackerTwoLoopAutoPauseManualPauseAndStateRoundtrip() {
        val tracker = MovementPlaybackTracker()
        assertEquals(2, tracker.maxLoops)
        assertEquals(0, tracker.completedLoops)
        assertFalse(tracker.manuallyPaused)
        assertTrue(tracker.shouldAutoPlay)

        // 2-loop auto-pause without setting manuallyPaused
        assertTrue(tracker.handleClipEnded())
        assertEquals(1, tracker.completedLoops)
        assertFalse(tracker.handleClipEnded())
        assertEquals(0, tracker.completedLoops)
        assertTrue(tracker.autoPaused)
        assertFalse(tracker.manuallyPaused)
        assertTrue(tracker.shouldAutoPlay)

        // Manual pause persists across resetForNewExercise
        tracker.userSetPlaying(false)
        assertTrue(tracker.manuallyPaused)
        assertFalse(tracker.shouldAutoPlay)
        tracker.resetForNewExercise()
        assertTrue(tracker.manuallyPaused)
        assertFalse(tracker.shouldAutoPlay)

        // Resuming resets completedLoops for two fresh plays
        tracker.userSetPlaying(true)
        assertFalse(tracker.manuallyPaused)
        assertTrue(tracker.handleClipEnded())
        assertFalse(tracker.handleClipEnded())

        // Inline -> full-screen preview -> inline roundtrip preserves completedLoops & autoPaused
        val inline = MovementPlaybackTracker()
        assertTrue(inline.handleClipEnded())
        val midState = inline.playbackState(Exercise.benchPress, 1.5, 1, true, playerPlaying = true, playerFailed = false)
        assertEquals(1, midState.completedLoops)
        assertFalse(midState.autoPaused)
        assertEquals(true, midState.playing)

        val preview = MovementPlaybackTracker()
        preview.restore(midState)
        assertEquals(1, preview.completedLoops)
        assertFalse(preview.handleClipEnded()) // 2nd loop finishes -> autoPaused
        val pausedState = preview.playbackState(Exercise.benchPress, 0.0, 1, true, playerPlaying = false, playerFailed = false)
        assertTrue(pausedState.autoPaused)
        assertEquals(false, pausedState.playing)

        inline.restore(pausedState)
        assertTrue(inline.autoPaused)
        assertFalse(inline.manuallyPaused)
        inline.resetForNewExercise()
        assertFalse(inline.autoPaused)
        assertTrue(inline.handleClipEnded())
        assertFalse(inline.handleClipEnded())

        // Failed player produces playing = null
        val failed = inline.playbackState(Exercise.benchPress, 0.0, 0, false, playerPlaying = false, playerFailed = true)
        assertNull(failed.playing)

        // MovementRoutine construction & focus index
        val gym = Gym.starters[0]
        val bench = PlannedLift.build(Exercise.benchPress, gym, 135.0, false)
        val row = PlannedLift.build(Exercise.dumbbellRow, gym, 35.0, false)
        val routine = MovementRoutine.from(listOf(bench, row), Split.full, 30, focus = Exercise.dumbbellRow)!!
        assertEquals(1, routine.startIndex)
        assertTrue(routine.focusOne)
        assertNull(MovementRoutine.from(listOf(bench, row), Split.full, 30, focus = Exercise.pullUp))
        assertNull(MovementRoutine.from(emptyList(), Split.full, 30))
        assertNull(MovementRoutine(Exercise.pullUp).items.first().rest)
    }

    @Test
    fun recoveryAtlasOrderAndMuscleHitMapSyntheticAndRealMasks() {
        // Coverage & sorting
        assertEquals(Muscle.entries.toSet(), RecoverySide.entries.flatMap { it.groups }.toSet())
        assertEquals(setOf(Muscle.shoulders), RecoverySide.front.groups.toSet().intersect(RecoverySide.back.groups.toSet()))

        val levels = mapOf(
            Muscle.glutes to 62, Muscle.back to 62, Muscle.shoulders to 0,
            Muscle.core to 38, Muscle.calves to 100
        )
        val latest = mapOf(
            Muscle.chest to Instant.ofEpochSecond(20),
            Muscle.quads to Instant.ofEpochSecond(30),
            Muscle.core to Instant.ofEpochSecond(40)
        )
        assertEquals(Muscle.entries.toList(), RecoveryOrder.group.sorted(levels, latest))
        assertEquals(
            listOf(
                Muscle.shoulders, Muscle.core, Muscle.back, Muscle.glutes, Muscle.calves,
                Muscle.chest, Muscle.triceps, Muscle.biceps, Muscle.quads, Muscle.hamstrings
            ),
            RecoveryOrder.lowest.sorted(levels, latest)
        )
        assertEquals(
            listOf(
                Muscle.core, Muscle.quads, Muscle.chest, Muscle.shoulders, Muscle.triceps,
                Muscle.back, Muscle.biceps, Muscle.glutes, Muscle.hamstrings, Muscle.calves
            ),
            RecoveryOrder.recent.sorted(levels, latest)
        )

        // Synthetic alpha mask hit-testing (stronger alpha wins, reach padding, out-of-bounds null)
        val w = MuscleHitMap.GRID_WIDTH
        val h = MuscleHitMap.GRID_HEIGHT
        val chestMask = ByteArray(w * h)
        val coreMask = ByteArray(w * h)
        for (y in 20 until 50) for (x in 30 until 66) chestMask[y * w + x] = 255.toByte()
        for (y in 45 until 90) for (x in 30 until 66) coreMask[y * w + x] = if (y < 50) 150.toByte() else 255.toByte()

        val syntheticMap = MuscleHitMap(RecoverySide.front) { muscle ->
            when (muscle) {
                Muscle.chest -> AlphaMask(w, h, chestMask)
                Muscle.core -> AlphaMask(w, h, coreMask)
                else -> null
            }
        }
        assertEquals(Muscle.chest, syntheticMap.muscle(48.0, 30.0, w.toDouble(), h.toDouble()))
        assertEquals(Muscle.chest, syntheticMap.muscle(48.0, 47.0, w.toDouble(), h.toDouble())) // 255 beats 150
        assertEquals(Muscle.core, syntheticMap.muscle(48.0, 70.0, w.toDouble(), h.toDouble()))
        assertNull(syntheticMap.muscle(5.0, 5.0, w.toDouble(), h.toDouble())) // background
        assertNull(syntheticMap.muscle(-1.0, 30.0, w.toDouble(), h.toDouble()))
        assertNull(syntheticMap.muscle(0.0, 0.0, 0.0, 0.0))

        // Real recovery PNG alpha masks across all 6 atlases (front/back x neutral/female/male)
        val recoveryDir = resolveAssetsDir("recovery")
        val atlases = RecoverySide.entries.flatMap { side ->
            listOf(null, StrengthProfile.Sex.female, StrengthProfile.Sex.male).map { sex ->
                RecoveryAtlas(side, sex)
            }
        }

        fun loadAlphaMask(file: File): AlphaMask {
            val img = ImageIO.read(file)
            assertEquals(600, img.width)
            assertEquals(1200, img.height)
            val argb = IntArray(img.width * img.height)
            img.getRGB(0, 0, img.width, img.height, argb, 0, img.width)
            val alpha = ByteArray(argb.size) { ((argb[it] ushr 24) and 0xFF).toByte() }
            return AlphaMask(img.width, img.height, alpha)
        }

        for (atlas in atlases) {
            assertTrue(File(recoveryDir, atlas.filename()).isFile)
            val map = MuscleHitMap(atlas.side) { muscle ->
                val f = File(recoveryDir, atlas.filename(muscle))
                assertTrue("Missing ${f.name}", f.isFile)
                loadAlphaMask(f)
            }
            val inset = when (atlas.sex) {
                StrengthProfile.Sex.male -> 0.0
                null -> 0.016
                StrengthProfile.Sex.female -> 0.032
            }
            val probes = when (atlas.side) {
                RecoverySide.front -> listOf(
                    Triple(Muscle.chest, 0.40, 0.23),
                    Triple(Muscle.shoulders, 0.26 + inset, 0.21),
                    Triple(Muscle.biceps, 0.23 + inset, 0.30),
                    Triple(Muscle.core, 0.45, 0.36),
                    Triple(Muscle.quads, 0.38, 0.56)
                )
                RecoverySide.back -> listOf(
                    Triple(Muscle.back, 0.40, 0.27),
                    Triple(Muscle.shoulders, 0.26 + inset, 0.22),
                    Triple(Muscle.triceps, 0.23 + inset, 0.29),
                    Triple(Muscle.glutes, 0.40, 0.47),
                    Triple(Muscle.hamstrings, 0.39, 0.58),
                    Triple(Muscle.calves, 0.36, 0.79)
                )
            }
            val sizeW = 205.0
            val sizeH = sizeW * 2.0
            for ((expected, nx, ny) in probes) {
                for (col in listOf(nx, 1.0 - nx)) {
                    assertEquals(
                        "$expected on ${atlas.filename()} at ($col,$ny)",
                        expected,
                        map.muscle(col * sizeW, ny * sizeH, sizeW, sizeH)
                    )
                }
            }
            // Background points return null
            for ((bx, by) in listOf(0.50 to 0.07, 0.02 to 0.02, 0.50 to 0.80, 0.90 to 0.80)) {
                assertNull(
                    "Unexpected hit at ($bx,$by) on ${atlas.filename()}",
                    map.muscle(bx * sizeW, by * sizeH, sizeW, sizeH)
                )
            }
        }
    }

    @Test
    fun restActivityCoordinatorSerializedTransitionsDeduplicationAndFallbacks() = runBlocking {
        val dir = Files.createTempDirectory("hf-rest-act").toFile()
        try {
            val now = Instant.ofEpochSecond(1_778_307_200)
            val activities = mutableListOf<RestActivityRecord>()
            val events = mutableListOf<String>()
            var overlap = 0
            var maxOverlap = 0
            val startEntered = CompletableDeferred<Unit>()
            val startGate = CompletableDeferred<Unit>()
            var gateFirstStart = false

            val client = object : RestActivityClient {
                override var isSupported: Boolean = true
                override var areActivitiesEnabled: Boolean = true
                var updateError: Throwable? = null
                var nextId = 1

                override fun existingActivities(): List<RestActivityRecord> = activities.toList()
                override suspend fun start(snapshot: RestActivitySnapshot): String {
                    overlap += 1; maxOverlap = maxOf(maxOverlap, overlap)
                    try {
                        events.add("start")
                        if (gateFirstStart) {
                            gateFirstStart = false
                            startEntered.complete(Unit)
                            startGate.await()
                        }
                        val id = "act-${nextId++}"
                        activities.add(RestActivityRecord(id, snapshot.sessionID, snapshot))
                        return id
                    } finally {
                        overlap -= 1
                    }
                }
                override suspend fun update(id: String, snapshot: RestActivitySnapshot) {
                    overlap += 1; maxOverlap = maxOf(maxOverlap, overlap)
                    try {
                        events.add("update:$id")
                        updateError?.let { throw it }
                        val idx = activities.indexOfFirst { it.id == id }
                        if (idx >= 0) activities[idx] = RestActivityRecord(id, snapshot.sessionID, snapshot)
                    } finally {
                        overlap -= 1
                    }
                }
                override suspend fun end(id: String) {
                    overlap += 1; maxOverlap = maxOf(maxOverlap, overlap)
                    try {
                        events.add("end:$id")
                        activities.removeAll { it.id == id }
                    } finally {
                        overlap -= 1
                    }
                }
            }

            val store = WorkoutStore(LocalLog(File(dir, "training.json")), restActivityClient = client, now = { now })
            val customGym = Gym("SecretHomeGym42", emptySet())
            assertTrue(store.choose(customGym))
            assertTrue(store.setStrengthProfile(StrengthProfile(preferredName = "PrivateTestName")))
            store.switchTo(Split.push)
            store.start()
            store.restActivity.flush()
            assertEquals(RestActivityStatus.idle, store.restActivity.status)

            // Gate first start to verify rapid serialized adjust/skip/undo has maxOverlap == 1 and zero orphans
            gateFirstStart = true
            val first = store.log.active!!.next!!
            assertTrue(store.save { it.record(first, 0.0, 10, null, now) })
            startEntered.await()
            assertTrue(store.adjustRest(15))
            assertTrue(store.skipRest())
            assertTrue(store.save { it.undo() })
            startGate.complete(Unit)
            store.restActivity.flush()
            assertEquals(1, maxOverlap)
            assertTrue(activities.isEmpty())
            assertEquals(RestActivityStatus.idle, store.restActivity.status)

            // Re-log and verify privacy-safe snapshot
            assertTrue(store.save { it.record(store.log.active!!.next!!, 0.0, 10, null, now) })
            store.restActivity.flush()
            val snap = store.restActivity.activeSnapshot!!
            assertEquals(RestActivityStatus.active, store.restActivity.status)
            assertFalse(snap.toString().contains("SecretHomeGym42"))
            assertFalse(snap.toString().contains("PrivateTestName"))

            // Orphan cleanup & deduplication on relaunch
            val session = store.log.active!!
            val orphanId = UUID.randomUUID()
            activities.clear()
            activities.add(RestActivityRecord("orphan-1", orphanId, null))
            activities.add(RestActivityRecord("keep-1", session.id, snap))
            activities.add(RestActivityRecord("dup-1", session.id, snap))
            events.clear()
            store.syncRestActivity()
            store.restActivity.flush()
            assertEquals(listOf("keep-1"), activities.map { it.id })
            assertEquals(listOf("end:orphan-1", "end:dup-1"), events)

            // Update failure ends old record and starts fresh
            client.updateError = RuntimeException("dismissed")
            assertTrue(store.adjustRest(15))
            store.restActivity.flush()
            assertEquals(RestActivityStatus.active, store.restActivity.status)
            assertEquals(1, activities.size)
            assertNotEquals("keep-1", activities.first().id)

            // Null client -> unsupported
            val unsupported = RestActivityCoordinator(client = null)
            unsupported.reconcile(store.log.active, now)
            unsupported.flush()
            assertEquals(RestActivityStatus.unsupported, unsupported.status)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun restAlertCoordinatorSerializedTransitionsPromptOnceAndIntentTokenGuards() = runBlocking {
        val dir = Files.createTempDirectory("hf-rest-alert").toFile()
        try {
            var clock = Instant.ofEpochSecond(1_778_307_200)
            var auth = RestAlertAuthorization.notDetermined
            var grantOnRequest = true
            var requestCount = 0
            var scheduled: RestAlertSnapshot? = null
            var scheduleError: Throwable? = null
            var onRequestAuth: (suspend () -> Unit)? = null

            val client = object : RestAlertClient {
                override suspend fun authorizationStatus(): RestAlertAuthorization = auth
                override suspend fun requestAuthorization(): Boolean {
                    requestCount += 1
                    onRequestAuth?.invoke()
                    auth = if (grantOnRequest) RestAlertAuthorization.authorized else RestAlertAuthorization.denied
                    return grantOnRequest
                }
                override suspend fun schedule(snapshot: RestAlertSnapshot, now: Instant) {
                    scheduleError?.let { throw it }
                    scheduled = snapshot
                }
                override suspend fun cancelAll() {
                    scheduled = null
                }
            }

            val store = WorkoutStore(LocalLog(File(dir, "training.json")), restAlertClient = client, now = { clock })
            assertTrue(store.choose(Gym.starters[2]))
            store.switchTo(Split.push)
            store.start()

            // Passive log does NOT prompt
            val first = store.log.active!!.next!!
            assertTrue(store.save { it.record(first, 0.0, 10, null, clock) })
            store.restAlerts.flush()
            assertEquals(0, requestCount)
            assertNull(scheduled)
            assertTrue(store.canRequestRestNotifications)

            // Explicit prompt grants & schedules
            store.requestRestNotifications()
            store.restAlerts.flush()
            assertEquals(1, requestCount)
            assertEquals(RestAlertAuthorization.authorized, store.restAlerts.status)
            assertNotNull(scheduled)
            val snap1 = scheduled!!
            assertEquals("Rest complete", snap1.title)

            // +15s reschedules; stale intent token is ignored; valid token skips
            val sessionId = store.log.active!!.id.toString()
            val token1 = store.log.active!!.currentRestToken!!
            store.adjustRestFromIntent(15, sessionId, "wrong-token")
            assertEquals(snap1.fireAt, store.log.active!!.restUntil)
            store.adjustRestFromIntent(15, sessionId, token1)
            assertEquals(snap1.fireAt.plusSeconds(15), store.log.active!!.restUntil)
            assertEquals(snap1.fireAt.plusSeconds(15), scheduled!!.fireAt)

            store.skipRestFromIntent(sessionId, token1)
            assertNull(store.log.active!!.restUntil)
            assertNull(scheduled)

            // Throwing schedule doesn't cache scheduledSnapshot and retries cleanly
            scheduleError = RuntimeException("transient")
            assertTrue(store.save { it.record(store.log.active!!.next!!, 0.0, 10, null, clock) })
            store.restAlerts.flush()
            assertNull(store.restAlerts.scheduledSnapshot)
            scheduleError = null
            store.syncRestActivity()
            store.restAlerts.flush()
            assertNotNull(store.restAlerts.scheduledSnapshot)

            // Disabling rest alerts cancels immediately and persists false
            assertTrue(store.setRestAlertsEnabled(false))
            store.restAlerts.flush()
            assertNull(scheduled)
            assertEquals(false, store.log.restAlertsEnabled)
            assertFalse(store.log.effectiveRestAlertsEnabled)

            // Delayed authorization prompt taking longer than rest discards expired alert
            val delayedCoord = RestAlertCoordinator(client, now = { clock })
            auth = RestAlertAuthorization.notDetermined
            grantOnRequest = true
            val fireAt = store.log.active!!.restUntil!!
            onRequestAuth = { clock = fireAt.plusSeconds(5) }
            delayedCoord.reconcile(store.log.active, enabled = true, at = clock, requestPermissionIfNeeded = true)
            delayedCoord.flush()
            assertNull(scheduled)
            assertNull(delayedCoord.scheduledSnapshot)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun restAlertCoordinatorDistinguishesNaturalExpiryFromExplicitCancellation() = runBlocking {
        val dir = Files.createTempDirectory("hf-rest-expiry").toFile()
        try {
            var clock = Instant.ofEpochSecond(1_778_307_200)
            var scheduled: RestAlertSnapshot? = null
            var cancelAllCalls = 0
            val naturalExpiries = mutableListOf<RestAlertSnapshot>()
            var onAuthCheck: (suspend () -> Unit)? = null

            val client = object : RestAlertClient {
                override suspend fun authorizationStatus(): RestAlertAuthorization {
                    onAuthCheck?.invoke()
                    return RestAlertAuthorization.authorized
                }
                override suspend fun requestAuthorization(): Boolean = true
                override suspend fun schedule(snapshot: RestAlertSnapshot, now: Instant) {
                    scheduled = snapshot
                }
                override suspend fun cancelAll() {
                    cancelAllCalls += 1
                    scheduled = null
                }
                override suspend fun onNaturalExpiry(snapshot: RestAlertSnapshot) {
                    naturalExpiries.add(snapshot)
                }
            }

            val store = WorkoutStore(LocalLog(File(dir, "training.json")), restAlertClient = client, now = { clock })
            assertTrue(store.choose(Gym.starters[2]))
            store.switchTo(Split.push)
            store.start()
            store.restAlerts.flush()

            // 1) Natural expiration (fireAt <= now) invokes onNaturalExpiry and NOT cancelAll
            val set1 = store.log.active!!.next!!
            assertTrue(store.save { it.record(set1, 0.0, 10, null, clock) })
            store.restAlerts.flush()
            val snap1 = store.restAlerts.scheduledSnapshot!!
            assertEquals(snap1, scheduled)

            val cancelsBeforeExpiry = cancelAllCalls
            clock = snap1.fireAt
            assertTrue(store.expireRestIfNeeded())
            store.restAlerts.flush()

            assertEquals(cancelsBeforeExpiry, cancelAllCalls)
            assertEquals(listOf(snap1), naturalExpiries)
            assertNull(store.restAlerts.scheduledSnapshot)
            assertEquals(snap1, scheduled) // delivered/inexact OS alert was preserved

            // 2) Explicit skip BEFORE fireAt MUST still call cancelAll and NOT onNaturalExpiry
            val set2 = store.log.active!!.next!!
            assertTrue(store.save { it.record(set2, 0.0, 10, null, clock) })
            store.restAlerts.flush()
            val snap2 = store.restAlerts.scheduledSnapshot!!
            assertEquals(snap2, scheduled)

            clock = snap2.fireAt.minusSeconds(10)
            val cancelsBeforeSkip = cancelAllCalls
            assertTrue(store.skipRest())
            store.restAlerts.flush()

            assertEquals(cancelsBeforeSkip + 1, cancelAllCalls)
            assertEquals(listOf(snap1), naturalExpiries)
            assertNull(scheduled)
            assertNull(store.restAlerts.scheduledSnapshot)

            // 3) Explicit undo BEFORE fireAt calls cancelAll
            val set3 = store.log.active!!.next!!
            assertTrue(store.save { it.record(set3, 0.0, 10, null, clock) })
            store.restAlerts.flush()
            val snap3 = store.restAlerts.scheduledSnapshot!!
            clock = snap3.fireAt.minusSeconds(20)
            val cancelsBeforeUndo = cancelAllCalls
            assertTrue(store.save { it.undo() })
            store.restAlerts.flush()
            assertEquals(cancelsBeforeUndo + 1, cancelAllCalls)
            assertEquals(listOf(snap1), naturalExpiries)
            assertNull(scheduled)

            // 4) Disabling alerts calls cancelAll even if fireAt <= now
            val set3Retry = store.log.active!!.next!!
            assertTrue(store.save { it.record(set3Retry, 0.0, 10, null, clock) })
            store.restAlerts.flush()
            val snap4 = store.restAlerts.scheduledSnapshot!!
            clock = snap4.fireAt.plusSeconds(5)
            val cancelsBeforeDisable = cancelAllCalls
            assertTrue(store.setRestAlertsEnabled(false))
            store.restAlerts.flush()
            assertEquals(cancelsBeforeDisable + 1, cancelAllCalls)
            assertEquals(listOf(snap1), naturalExpiries)
            assertNull(scheduled)

            // 5) Re-enabling, scheduling, and crossing fireAt during async auth check preserves natural expiry
            assertTrue(store.setRestAlertsEnabled(true))
            val set4 = store.log.active!!.next!!
            assertTrue(store.save { it.record(set4, 0.0, 10, null, clock) })
            store.restAlerts.flush()
            val snap5 = store.restAlerts.scheduledSnapshot!!
            val cancelsBeforeRace = cancelAllCalls
            val preExpiryTime = snap5.fireAt.minusSeconds(1)
            onAuthCheck = { clock = snap5.fireAt.plusSeconds(1) }
            store.restAlerts.reconcile(store.log.active, enabled = true, at = preExpiryTime)
            store.restAlerts.flush()
            onAuthCheck = null
            assertEquals(cancelsBeforeRace, cancelAllCalls)
            assertEquals(listOf(snap1, snap5), naturalExpiries)
            assertNull(store.restAlerts.scheduledSnapshot)

            // 6) Explicit finish BEFORE fireAt calls cancelAll
            val set5 = store.log.active!!.next!!
            assertTrue(store.save { it.record(set5, 0.0, 10, null, clock) })
            store.restAlerts.flush()
            val snap6 = store.restAlerts.scheduledSnapshot!!
            clock = snap6.fireAt.minusSeconds(15)
            val cancelsBeforeEnd = cancelAllCalls
            store.end()
            store.restAlerts.flush()
            assertEquals(cancelsBeforeEnd + 1, cancelAllCalls)
            assertEquals(listOf(snap1, snap5), naturalExpiries)
            assertNull(scheduled)

            // 7) Cold-process alarm wake: brand-new WorkoutStore + empty RestAlertCoordinator
            //    reloading a persisted session whose restUntil has already expired must NOT call
            //    cancelAll() before Android's BroadcastReceiver delivers the pending alarm.
            val coldDir = Files.createTempDirectory("hf-rest-cold").toFile()
            try {
                val coldFile = LocalLog(File(coldDir, "training.json"))
                val startClock = Instant.ofEpochSecond(1_778_400_000)
                val writer = WorkoutStore(coldFile, now = { startClock })
                assertTrue(writer.choose(Gym.starters[2]))
                writer.switchTo(Split.push)
                writer.start()
                val firstColdSet = writer.log.active!!.next!!
                assertTrue(writer.save { it.record(firstColdSet, 0.0, 10, null, startClock) })
                val expiredDeadline = writer.log.active!!.restUntil!!

                var coldCancels = 0
                val coldNatural = mutableListOf<RestAlertSnapshot>()
                val coldClient = object : RestAlertClient {
                    override suspend fun authorizationStatus(): RestAlertAuthorization =
                        RestAlertAuthorization.authorized
                    override suspend fun requestAuthorization(): Boolean = true
                    override suspend fun schedule(snapshot: RestAlertSnapshot, now: Instant) {}
                    override suspend fun cancelAll() { coldCancels++ }
                    override suspend fun onNaturalExpiry(snapshot: RestAlertSnapshot) {
                        coldNatural.add(snapshot)
                    }
                }
                val wakeClock = expiredDeadline.plusSeconds(3)
                val coldStore = WorkoutStore(coldFile, restAlertClient = coldClient, now = { wakeClock })
                coldStore.restAlerts.flush()
                assertEquals(0, coldCancels)
                assertEquals(1, coldNatural.size)
                assertEquals(expiredDeadline, coldNatural.single().fireAt)

                // 8) Cold-process wake where deadline passes BETWEEN reconcile() and authorizationStatus()
                //    completion must also invoke onNaturalExpiry() and NOT cancelAll().
                var boundaryClock = expiredDeadline.minusMillis(200)
                var boundaryCancels = 0
                val boundaryNatural = mutableListOf<RestAlertSnapshot>()
                val boundaryClient = object : RestAlertClient {
                    override suspend fun authorizationStatus(): RestAlertAuthorization {
                        boundaryClock = expiredDeadline.plusMillis(200)
                        return RestAlertAuthorization.authorized
                    }
                    override suspend fun requestAuthorization(): Boolean = true
                    override suspend fun schedule(snapshot: RestAlertSnapshot, now: Instant) {}
                    override suspend fun cancelAll() { boundaryCancels++ }
                    override suspend fun onNaturalExpiry(snapshot: RestAlertSnapshot) {
                        boundaryNatural.add(snapshot)
                    }
                }
                val boundaryStore = WorkoutStore(
                    coldFile,
                    restAlertClient = boundaryClient,
                    now = { boundaryClock },
                )
                boundaryStore.restAlerts.flush()
                assertEquals(0, boundaryCancels)
                assertEquals(1, boundaryNatural.size)
                assertEquals(expiredDeadline, boundaryNatural.single().fireAt)
            } finally {
                coldDir.deleteRecursively()
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun assertThrowsSerialization(block: () -> Unit) {
        try {
            block()
            throw AssertionError("Expected SerializationException but succeeded")
        } catch (_: SerializationException) {
            // expected
        }
    }
}
