package app.hearthfit.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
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
import java.util.Base64
import java.util.UUID

class LiveCoachAndWorkoutStoreTests {

    private val coachTime = Instant.ofEpochSecond(1_795_000_000)

    private fun resolveGuidesCatalog(): Map<Exercise, MovementGuide> {
        val candidates = listOf(
            File("../app/src/main/assets/motion/ExerciseGuides.json"),
            File("app/src/main/assets/motion/ExerciseGuides.json"),
            File("android/app/src/main/assets/motion/ExerciseGuides.json")
        )
        val file = candidates.first { it.isFile }
        return MovementGuide.catalog(file.readBytes())
    }

    private fun liveCall(name: String, argsJson: String, id: String = "request"): GeminiLiveProtocol.Call {
        val payload = """{"toolCall":{"functionCalls":[{"id":"$id","name":"$name","args":$argsJson}]}}"""
        return GeminiLiveProtocol.decode(payload).toolCall!!.functionCalls.first()
    }

    private fun coachLift(exercise: Exercise, load: Double = 0.0, sets: Int = 3, reps: Int = 10): PlannedLift =
        PlannedLift(exercise, List(sets) { SetTarget(load, reps) })

    private fun withCoachStore(block: (WorkoutStore, CoachReview) -> Unit) {
        val dir = Files.createTempDirectory("hf-coach").toFile()
        try {
            val store = WorkoutStore(LocalLog(File(dir, "workout.json")), now = { coachTime })
            val setup = TrainingSetup(store.log).copy(days = 3, minutes = 30, startWithSuggestions = true)
            assertTrue(store.finishSetup(setup))
            val guides = resolveGuidesCatalog()
            block(store, CoachReview(store, guide = { guides[it] }))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun geminiLiveProtocolSetupAudioDecodeAllTenCommandsMalformedRejectionAndCallGate() {
        // Setup payload uses only public catalog, all 10 tools, deterministic sorted JSON, no secrets
        val setup = GeminiLiveProtocol.setup()
        assertEquals(setup, GeminiLiveProtocol.setup())
        assertFalse(setup.contains("apiKey"))
        assertFalse(setup.contains("HealthKit"))
        assertFalse(setup.contains("training.json"))
        assertTrue(GeminiLiveProtocol.endpoint.startsWith("wss://generativelanguage.googleapis.com/ws/"))
        assertFalse(GeminiLiveProtocol.endpoint.contains("?"))

        val root = Json.parseToJsonElement(setup) as JsonObject
        assertEquals(1, root.size)
        val settings = root["setup"] as JsonObject
        assertEquals(
            setOf("model", "systemInstruction", "generationConfig", "tools", "inputAudioTranscription", "outputAudioTranscription"),
            settings.keys
        )
        assertEquals("models/gemini-live-1", settings["model"]!!.jsonPrimitive.content)
        val decls = ((settings["tools"] as JsonArray)[0] as JsonObject)["functionDeclarations"] as JsonArray
        val toolNames = decls.map { (it as JsonObject)["name"]!!.jsonPrimitive.content }.toSet()
        assertEquals(
            setOf(
                "reshape_today", "pair_here", "show_guide", "explain_weight", "machine_setup",
                "review_rack", "next_time", "draft_set", "adjust_rest", "discard_draft"
            ),
            toolNames
        )

        // All 10 typed commands
        assertEquals(
            CoachCommand.Reshape(CoachPlanRequest(20, listOf(Exercise.benchPress), Muscle.triceps, setOf(Equipment.highCable, Equipment.lowCable))),
            liveCall("reshape_today", """{"minutes":20,"keep":["benchPress"],"focus":"Triceps","unavailable":["highCable","lowCable"]}""").command
        )
        assertEquals(CoachCommand.Pair(CoachPair.Station.cable), liveCall("pair_here", """{"location":"cable"}""").command)
        assertEquals(CoachCommand.DraftSet(null, 155.0, null, 5, 2), liveCall("draft_set", """{"weight":155,"reps":5,"reserve":2}""").command)
        assertEquals(
            CoachCommand.Guide(null, "Lower", "Overhead", true),
            liveCall("show_guide", """{"angle":"Overhead","phase":"Lower","halfSpeed":true}""").command
        )
        assertEquals(CoachCommand.Explain(Exercise.shoulderPress), liveCall("explain_weight", """{"exercise":"shoulderPress"}""").command)
        assertEquals(CoachCommand.Prioritize(Exercise.lateralRaise, Split.push), liveCall("next_time", """{"exercise":"lateralRaise","split":"Push"}""").command)
        assertEquals(CoachCommand.Rack(listOf(10.0, 15.0, 20.0), WeightUnit.lb), liveCall("review_rack", """{"pairs":[10,15,20],"unit":"lb"}""").command)
        assertEquals(
            CoachCommand.Setup(Exercise.machineChestPress, "Window", 4, StationNote.Grip.middle),
            liveCall("machine_setup", """{"exercise":"machineChestPress","station":"Window","seat":4,"grip":"middle"}""").command
        )
        assertEquals(CoachCommand.Rest(15), liveCall("adjust_rest", """{"seconds":15}""").command)
        assertEquals(CoachCommand.Discard, liveCall("discard_draft", "{}").command)

        // Malformed calls fail closed
        for (badArgs in listOf(
            """{"reps":false}""", """{"reps":1.2}""", """{"reps":1,"weight":"135"}""",
            """{"reps":1,"weight":-1}""", """{"reps":1,"reserve":5}""", """{"reps":10,"unit":"stone"}""",
            """{"reps":1000}""", """{"reps":0}""", """{"reps":8,"exercise":"unknown"}""", "{}"
        )) {
            assertNull("Expected null command for $badArgs", liveCall("draft_set", badArgs).command)
        }
        assertNull(liveCall("reshape_today", """{"minutes":12}""").command)
        assertNull(liveCall("adjust_rest", """{"seconds":300}""").command)
        assertNull(liveCall("review_rack", """{"pairs":[-5,2]}""").command)
        assertNull(liveCall("write_health_data", "{}").command)
        assertNull(liveCall("save_set", """{"reps":5}""").command)
        assertNull(
            GeminiLiveProtocol.decode("""{"toolCall":{"functionCalls":[{"id":"a","name":"draft_set","args":{"reps":5},"willContinue":true}]}}""")
                .toolCall!!.functionCalls.first().command
        )

        // Empty ID, goAway, error, malformed JSON throw Failure
        assertThrowsFailure(GeminiLiveProtocol.Failure.Malformed) { liveCall("draft_set", """{"reps":5}""", id = "") }
        assertThrowsFailure(GeminiLiveProtocol.Failure.Ended) { GeminiLiveProtocol.decode("""{"goAway":{"timeLeft":"2s"}}""") }
        assertThrowsFailure(GeminiLiveProtocol.Failure.Ended) { GeminiLiveProtocol.decode("""{"error":{"message":"sensitive"}}""") }
        assertThrowsFailure(GeminiLiveProtocol.Failure.Malformed) { GeminiLiveProtocol.decode("broken") }

        // CallGate deduplication & cancellation + response ack contains no user data
        val gate = GeminiLiveProtocol.CallGate()
        val req = liveCall("draft_set", """{"reps":4}""")
        assertTrue(gate.accept(req))
        assertFalse(gate.accept(req))
        gate.cancel(listOf("later"))
        val cancelled = liveCall("draft_set", """{"reps":6}""", id = "later")
        assertFalse(gate.accept(cancelled))
        val ack = GeminiLiveProtocol.response(listOf(req to GeminiLiveProtocol.Result.review, cancelled to GeminiLiveProtocol.Result.duplicate))
        assertTrue(ack.contains(""""id":"request"""") && ack.contains(""""status":"review""""))
        assertFalse(ack.contains("reps") || ack.contains("weight"))

        // PCM audio encoding, invalid sizes, and serverContent decode
        val pcm = byteArrayOf(0x00, 0x80.toByte(), 0xFF.toByte(), 0x7F)
        val packet = GeminiLiveProtocol.audio(pcm)
        assertTrue(packet.contains(Base64.getEncoder().encodeToString(pcm)))
        assertTrue(packet.contains("audio/pcm;rate=16000"))
        for (badSize in listOf(0, 1, 3, 32_002)) {
            assertThrowsFailure(GeminiLiveProtocol.Failure.Malformed) { GeminiLiveProtocol.audio(ByteArray(badSize)) }
        }
        val incoming = """{"serverContent":{"modelTurn":{"parts":[{"inlineData":{"data":"${Base64.getEncoder().encodeToString(pcm)}","mimeType":"audio/pcm;rate=24000"}}]},"inputTranscription":{"text":"five"},"outputTranscription":{"text":"review"},"interrupted":true,"turnComplete":true}}"""
        val content = GeminiLiveProtocol.decode(incoming).serverContent!!
        assertArrayEquals(pcm, content.modelTurn!!.parts!!.first().inlineData!!.data)
        assertEquals(true, content.interrupted)
        assertEquals(true, content.turnComplete)
        assertEquals("five", content.inputTranscription?.text)
        assertEquals("review", content.outputTranscription?.text)
        assertNotNull(GeminiLiveProtocol.decode("""{"setupComplete":{"sessionId":"demo"}}""").setupComplete)
        assertEquals(listOf("a"), GeminiLiveProtocol.decode("""{"toolCallCancellation":{"ids":["a"]}}""").toolCallCancellation?.ids)
    }

    @Test
    fun pinAndReleasePublishDistinctSnapshotsWithoutChangingTheLineup() {
        withCoachStore { store, _ ->
            val original = store.state.value
            val lift = original.exercises.first()
            store.toggleHold(lift)
            val pinned = store.state.value
            store.toggleHold(lift)
            val released = store.state.value

            assertTrue(original.held.isEmpty())
            assertEquals(setOf(lift), pinned.held)
            assertEquals(original.held, released.held)
            assertEquals(original.exercises, released.exercises)
            assertTrue(original.revision < pinned.revision && pinned.revision < released.revision)
        }
    }

    @Test
    fun coachPlanReshapeKeepsPinsWarmupsTimeBudgetAndUndo() {
        withCoachStore { store, review ->
            val original = store.exercises
            assertEquals(Split.push, store.split)
            assertEquals(Exercise.benchPress, original.first())
            store.useWeights(mapOf(Exercise.benchPress to 185.0))
            store.toggleHold(Exercise.benchPress)
            val unchanged = store.log
            val request = CoachPlanRequest(20, listOf(Exercise.benchPress), Muscle.triceps, setOf(Equipment.lowCable, Equipment.highCable))
            assertEquals(GeminiLiveProtocol.Result.review, review.propose(CoachCommand.Reshape(request)))
            val planProposal = review.proposal!!
            val plan = (planProposal.item as CoachReview.Item.Plan).plan
            assertTrue(plan.timing.seconds <= 1_200)
            assertEquals(4, plan.lifts.first().warmups)
            assertEquals(Exercise.benchPress, plan.exercises.first())
            assertTrue(plan.exercises.any { it.muscle == Muscle.triceps })
            assertTrue(plan.exercises.all { it.gear.intersect(request.unavailable).isEmpty() })
            assertTrue(review.confirm(planProposal.id))
            assertEquals(20, store.minutes)
            assertEquals(30, store.log.minutes)
            review.undo()
            assertEquals(30, store.minutes)
            assertEquals(original, store.exercises)
            assertEquals(setOf(Exercise.benchPress), store.held)
            assertEquals(unchanged, store.log)

            // Unavailable required gear for pinned lift fails cleanly; stale plan rejected after pin change
            assertEquals(
                GeminiLiveProtocol.Result.unavailable,
                review.propose(CoachCommand.Reshape(CoachPlanRequest(20, unavailable = setOf(Equipment.bench))))
            )
            val stale = store.coachPlan(request)
            store.toggleHold(Exercise.benchPress)
            try {
                store.applyCoachPlan(stale)
                throw AssertionError("Expected TrainingException")
            } catch (e: TrainingException) {
                assertEquals(TrainingError.staleSet, e.error)
            }
        }
    }

    @Test
    fun coachPriorityStationNoteAndTravelRackEndToEnd() {
        withCoachStore { store, review ->
            // CoachPriority promoted to Slot 2 and consumed only by non-replay working set on matching split
            val prior = store.log
            assertEquals(GeminiLiveProtocol.Result.review, review.propose(CoachCommand.Prioritize(Exercise.lateralRaise, Split.push)))
            assertTrue(review.confirm(review.proposal!!.id))
            assertEquals(Exercise.lateralRaise, store.log.coachPriority?.exercise)
            assertEquals(Exercise.benchPress, store.exercises[0])
            assertEquals(Exercise.lateralRaise, store.exercises[1])
            review.undo()
            assertEquals(prior, store.log)

            assertTrue(store.savePriority(CoachPriority(Split.push, Exercise.lateralRaise)))
            val gym = store.log.gym!!
            for (mode in 0..3) {
                val ex = if (mode == 0) Exercise.curl else Exercise.lateralRaise
                val plan = WorkoutPlan(
                    gym, if (mode == 0) Split.pull else Split.push, 30,
                    listOf(coachLift(ex, 10.0)), isReplay = if (mode == 1) true else null
                )
                assertTrue(store.save { it.begin(plan, coachTime) })
                if (mode != 2) {
                    val pos = store.log.active!!.next!!
                    assertTrue(store.save { it.record(pos, 10.0, 10, null, coachTime) })
                }
                store.end()
                assertEquals(mode != 3, store.log.coachPriority != null)
            }
            val completion = CoachPriority(Split.push, Exercise.lateralRaise).completion(store.log)
            assertEquals(2, completion.planned)
            assertEquals(2, completion.finished)

            // StationNote machine-only validation, case-insensitive upsert, undo, gym isolation
            assertEquals(
                GeminiLiveProtocol.Result.unavailable,
                review.propose(CoachCommand.Setup(Exercise.benchPress, "Window", 4, StationNote.Grip.middle))
            )
            assertEquals(
                GeminiLiveProtocol.Result.review,
                review.propose(CoachCommand.Setup(Exercise.machineChestPress, "Window", 4, StationNote.Grip.middle))
            )
            assertTrue(review.confirm(review.proposal!!.id))
            assertEquals(4, store.log.notes(Exercise.machineChestPress).first().seat)
            assertEquals(
                GeminiLiveProtocol.Result.review,
                review.propose(CoachCommand.Setup(Exercise.machineChestPress, " window ", 6, StationNote.Grip.outer))
            )
            assertTrue(review.confirm(review.proposal!!.id))
            assertEquals(1, store.log.notes(Exercise.machineChestPress).size)
            assertEquals(6, store.log.notes(Exercise.machineChestPress).first().seat)
            review.undo()
            assertEquals(4, store.log.notes(Exercise.machineChestPress).first().seat)

            // TravelRack candidates, travelDraft, beginTravel, relaunch survival & original gym restoration
            val ocrLines = listOf("10 lb", "15", "20", "20 KG", "25?", "2,5kg", "seat 4", "∞", "1e2", "0x20", "1e999")
            assertEquals(listOf(2.5, 10.0, 15.0, 20.0), TravelRack.candidates(ocrLines))
            val rack = TravelRack(WeightUnit.lb, listOf(20.0, 10.0, 15.0, 10.0))
            assertEquals(listOf(10.0, 15.0, 20.0), rack.weights)
            val preTravelGym = store.log.gym!!
            val draft = store.travelDraft(rack)
            val readyDraft = draft.copy(
                weights = draft.exercises.filter { Equipment.dumbbells in it.gear }.associateWith { 15.0 }
            )
            assertEquals(GeminiLiveProtocol.Result.review, review.propose(CoachCommand.Rack(rack.weights, WeightUnit.lb)))
            val rackProposal = review.proposal!!
            assertFalse(review.confirm(rackProposal.id)) // requires TravelDraft
            assertTrue(review.confirm(rackProposal.id, travel = readyDraft))
            store.reload() // survives relaunch
            assertEquals(rack.weights, store.log.active!!.plan.gym.dumbbell.available)
            assertEquals(preTravelGym.id, store.log.temporaryGymReturnID)
            assertTrue(store.log.isValid && store.log.isolating(emptyList()).isValid)
            store.end()
            assertEquals(preTravelGym, store.log.gym)
            assertNull(store.log.temporaryGymReturnID)
        }
    }

    @Test
    fun coachSetPairGuideRestStaleRejectionAndEditedTarget() {
        withCoachStore { store, review ->
            val gym = store.log.gym!!
            val activePlan = WorkoutPlan(
                gym, Split.full, 30,
                listOf(
                    coachLift(Exercise.cablePushdown, 20.0, sets = 1),
                    coachLift(Exercise.benchPress, 155.0, sets = 3, reps = 5),
                    coachLift(Exercise.calfRaise),
                    coachLift(Exercise.facePull, 20.0)
                )
            )
            assertTrue(store.save { it.begin(activePlan, coachTime) })
            assertEquals(GeminiLiveProtocol.Result.review, review.propose(CoachCommand.DraftSet(Exercise.cablePushdown, 20.0, WeightUnit.lb, 8, 2), callID = "c1"))
            val firstDraftId = review.proposal!!.id
            // Voice correction inherits weight (20.0) & reserve (2) from prior draft
            assertEquals(GeminiLiveProtocol.Result.review, review.propose(CoachCommand.DraftSet(null, null, null, 10, null), callID = "c2"))
            val correctedId = review.proposal!!.id
            review.cancel(listOf("c1"))
            assertFalse(review.confirm(firstDraftId))
            assertTrue(review.confirm(correctedId))
            assertFalse(review.confirm(correctedId)) // cannot double-confirm
            assertEquals(SetTarget(20.0, 10), store.log.active!!.completed.last().actual)
            assertEquals(2, store.log.active!!.completed.last().repsInReserve)

            // CoachReview Guide clip
            assertEquals(GeminiLiveProtocol.Result.review, review.propose(CoachCommand.Guide(Exercise.benchPress, "Lower", "Overhead", true)))
            val clip = (review.proposal!!.item as CoachReview.Item.Guide).clip
            assertEquals(1, clip.angle)
            assertEquals(0, clip.phase)
            assertTrue(clip.halfSpeed)
            review.discard()

            // CoachPair pairs unstarted cable/bodyweight lifts and supports undo until A1 is logged
            assertEquals(GeminiLiveProtocol.Result.review, review.propose(CoachCommand.Pair(CoachPair.Station.cable)))
            assertTrue(review.confirm(review.proposal!!.id))
            assertEquals(
                listOf(Exercise.cablePushdown, Exercise.facePull, Exercise.calfRaise, Exercise.benchPress),
                store.log.active!!.plan.lifts.map { it.exercise }
            )
            assertEquals(2, store.log.active!!.plan.supersetPartner(1))
            review.undo()
            assertEquals(activePlan, store.log.active!!.plan)

            // Stale Rest proposal rejected after manual rest adjustment
            assertEquals(GeminiLiveProtocol.Result.review, review.propose(CoachCommand.Rest(0)))
            val staleRest = review.proposal!!.id
            assertTrue(store.adjustRest(15))
            assertFalse(review.confirm(staleRest))
            assertNotNull(store.log.active!!.restUntil)
            assertEquals(GeminiLiveProtocol.Result.review, review.propose(CoachCommand.Rest(0)))
            assertTrue(review.confirm(review.proposal!!.id))
            assertNull(store.log.active!!.restUntil)

            // Edited target override applies only to matching position; manual correction invalidates set undo
            val pos = store.log.active!!.next!!
            val editedTarget = SetTarget(150.0, 8)
            val editedReview = CoachReview(store, edited = pos to editedTarget, guide = { null })
            assertEquals(editedTarget, editedReview.displayedTarget(pos))
            assertEquals(GeminiLiveProtocol.Result.review, editedReview.propose(CoachCommand.DraftSet(null, null, null, 6, 1)))
            val drafted = (editedReview.proposal!!.item as CoachReview.Item.Set).set
            assertEquals(150.0, drafted.load, 1e-9)
            assertEquals(6, drafted.reps)
            assertTrue(editedReview.confirm(editedReview.proposal!!.id))
            assertTrue(editedReview.canUndo)
            val logged = store.log.active!!.completed.last()
            assertTrue(store.save { it.correctLastSet(store.log.active!!.id, logged, 155.0, 5, 2) })
            assertFalse(editedReview.canUndo)
        }
    }

    @Test
    fun liveConversationLifecycleUnder18DenialStreamingInterruptionAndToolAck() = runBlocking {
        val dir = Files.createTempDirectory("hf-live").toFile()
        try {
            val store = WorkoutStore(LocalLog(File(dir, "live.json")), now = { coachTime })
            assertTrue(store.choose(Gym("Private fixture gym", setOf(Equipment.dumbbells))))
            val review = CoachReview(store, guide = { null })
            val live = LiveConversation(review)

            val granted = java.util.concurrent.atomic.AtomicBoolean(false)
            val foreground = java.util.concurrent.atomic.AtomicBoolean(true)
            val connections = java.util.concurrent.atomic.AtomicInteger(0)
            val audioStarts = java.util.concurrent.atomic.AtomicInteger(0)
            val audioStops = java.util.concurrent.atomic.AtomicInteger(0)
            val interruptions = java.util.concurrent.atomic.AtomicInteger(0)
            val playback = java.util.concurrent.CopyOnWriteArrayList<ByteArray>()
            val sent = java.util.concurrent.CopyOnWriteArrayList<String>()
            val socketClosed = java.util.concurrent.atomic.AtomicBoolean(false)
            var openGate = CompletableDeferred<Unit>()
            var incoming = Channel<GeminiLiveProtocol.Event>(Channel.UNLIMITED)
            var micChannel = Channel<ByteArray>(Channel.UNLIMITED)

            fun services() = CoachServices(
                available = { foreground.get() },
                permission = { granted.get() },
                connect = {
                    connections.incrementAndGet()
                    socketClosed.set(false)
                    val localGate = openGate
                    val localIncoming = incoming
                    object : LiveSocketClient {
                        override suspend fun open() { localGate.await() }
                        override suspend fun send(text: String) { sent.add(text) }
                        override suspend fun receive(): GeminiLiveProtocol.Event = localIncoming.receive()
                        override fun close() { socketClosed.set(true); localIncoming.close() }
                    }
                },
                microphone = {
                    val localMic = micChannel
                    object : LiveAudioClient {
                        override fun start(): Flow<ByteArray> { audioStarts.incrementAndGet(); return localMic.consumeAsFlow() }
                        override fun play(data: ByteArray) { playback.add(data) }
                        override fun interruptPlayback() { interruptions.incrementAndGet() }
                        override fun stop() { audioStops.incrementAndGet(); localMic.close() }
                    }
                }
            )

            // 1. Permission denied -> failure == permission, no socket/mic opened
            live.start(services())
            eventually { !live.running }
            assertEquals(LiveError.permission, live.failure)
            assertEquals(0, connections.get())
            assertEquals(0, audioStarts.get())

            // 2. Under-18 guard refuses start immediately
            assertTrue(store.save { it.copy(strengthProfile = StrengthProfile(age = StrengthProfile.AgeBand.under18)) })
            granted.set(true)
            live.start(services())
            assertEquals(LiveConversation.State.off, live.state)
            assertEquals(0, connections.get())
            assertTrue(store.save { it.copy(strengthProfile = null) })

            // 3. Connected streaming, audio playback, interruption, tool call dedup/cancel, privacy, stop
            val beforeLog = store.log
            openGate = CompletableDeferred()
            incoming = Channel(Channel.UNLIMITED)
            micChannel = Channel(Channel.UNLIMITED)
            live.start(services())
            eventually { live.state == LiveConversation.State.connecting }
            openGate.complete(Unit)
            eventually { live.state == LiveConversation.State.listening }
            assertEquals(1, audioStarts.get())

            // Send PCM frame
            micChannel.send(byteArrayOf(1, 2, 3, 4))
            eventually { sent.isNotEmpty() }
            assertTrue(sent.first().contains("realtimeInput"))

            // Receive serverContent with transcription + 24kHz audio
            incoming.send(
                GeminiLiveProtocol.decode(
                    """{"serverContent":{"inputTranscription":{"text":"local example"},"outputTranscription":{"text":"reply"},"modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"AQIDBA=="}}]}}}"""
                )
            )
            eventually { playback.size == 1 }
            assertArrayEquals(byteArrayOf(1, 2, 3, 4), playback.first())
            assertEquals("local example", live.heard)
            assertEquals("reply", live.reply)

            // Interruption stops playback & clears reply
            incoming.send(GeminiLiveProtocol.decode("""{"serverContent":{"interrupted":true}}"""))
            eventually { interruptions.get() == 1 }
            assertTrue(live.reply.isEmpty())

            // Tool call proposed, duplicate rejected, cancelled clears proposal, multi-call rejected, no private leak
            val toolJson = """{"toolCall":{"functionCalls":[{"id":"first","name":"next_time","args":{"exercise":"lateralRaise","split":"Push"}}]}}"""
            incoming.send(GeminiLiveProtocol.decode(toolJson))
            eventually { sent.size >= 2 }
            val propId = review.proposal!!.id
            incoming.send(GeminiLiveProtocol.decode(toolJson))
            eventually { sent.size >= 3 }
            assertEquals(propId, review.proposal?.id)
            assertTrue(sent[2].contains("duplicate"))

            incoming.send(GeminiLiveProtocol.decode("""{"toolCallCancellation":{"ids":["first"]}}"""))
            eventually { review.proposal == null }
            assertFalse(review.confirm(propId))

            incoming.send(GeminiLiveProtocol.decode("""{"toolCall":{"functionCalls":[{"id":"x","name":"discard_draft"},{"id":"y","name":"explain_weight"}]}}"""))
            eventually { sent.size >= 4 }
            assertTrue(sent[3].contains("unavailable"))
            assertTrue(sent.none { it.contains("Private fixture gym") })
            assertEquals(beforeLog, store.log)

            live.stop()
            assertEquals(LiveConversation.State.off, live.state)
            assertTrue(socketClosed.get())
            assertEquals(1, audioStops.get())
            assertTrue(live.heard.isEmpty() && live.reply.isEmpty())

            // 4. Stop during handshake & repeated start never opens audio; background loses connection without sending
            openGate = CompletableDeferred()
            incoming = Channel(Channel.UNLIMITED)
            micChannel = Channel(Channel.UNLIMITED)
            val prevConnections = connections.get()
            val prevStarts = audioStarts.get()
            live.start(services())
            live.start(services()) // idempotent while running
            eventually { connections.get() == prevConnections + 1 && live.state == LiveConversation.State.connecting }
            assertEquals(prevConnections + 1, connections.get())
            assertEquals(prevStarts, audioStarts.get())
            live.stop()
            openGate.complete(Unit)
            delay(20L)
            assertEquals(LiveConversation.State.off, live.state)
            assertEquals(prevStarts, audioStarts.get())

            // Losing foreground drops connection before buffered frame leaves
            openGate = CompletableDeferred()
            incoming = Channel(Channel.UNLIMITED)
            micChannel = Channel(Channel.UNLIMITED)
            sent.clear()
            live.start(services())
            openGate.complete(Unit)
            eventually { live.state == LiveConversation.State.listening }
            foreground.set(false)
            micChannel.send(byteArrayOf(1, 2, 3, 4))
            eventually { !live.running && socketClosed.get() }
            assertTrue(sent.isEmpty())
            assertTrue(socketClosed.get())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun workoutStoreEndToEndDraftSupersetsSummaryStateFlowAndReset() {
        val dir = Files.createTempDirectory("hf-store-e2e").toFile()
        try {
            val file = LocalLog(File(dir, "workout.json"))
            val store = WorkoutStore(file, now = { coachTime })
            val rev0 = store.revision.value
            assertTrue(store.choose(store.log.gyms[0]))
            assertTrue(store.revision.value > rev0)
            assertEquals(store.log, store.state.value.log)

            // Superset moves as an intact block & undoLineupChange restores everything
            val ssBW = UUID.randomUUID()
            val ssDB = UUID.randomUUID()
            val pyramid = listOf(SetTarget(20.0, 12), SetTarget(25.0, 10), SetTarget(30.0, 8))
            val routine = SavedRoutine(
                name = "Pairs", split = Split.full, minutes = 45, unit = WeightUnit.lb,
                lifts = listOf(
                    SavedRoutineLift(exercise = Exercise.pushUp, pinned = true, sets = listOf(SetTarget(0.0, 10)), supersetID = ssBW),
                    SavedRoutineLift(exercise = Exercise.squat, sets = listOf(SetTarget(0.0, 12)), supersetID = ssBW),
                    SavedRoutineLift(exercise = Exercise.floorPress, sets = pyramid, supersetID = ssDB),
                    SavedRoutineLift(exercise = Exercise.dumbbellRow, pinned = true, sets = listOf(SetTarget(20.0, 8)), supersetID = ssDB)
                )
            )
            assertTrue(store.save { it.saveRoutine(routine) })
            assertTrue(store.applyRoutine(store.adaptRoutine(routine, RoutineReloadMode.exact)!!))
            val originalOrder = store.exercises
            assertFalse(store.moveDraftExercise(1, 0)) // within same pair is no-op
            assertTrue(store.moveDraftExercise(3, 0)) // moves intact DB pair to top
            assertEquals(listOf(Exercise.floorPress, Exercise.dumbbellRow, Exercise.pushUp, Exercise.squat), store.exercises)
            assertEquals(1, store.preview(Exercise.floorPress)?.warmups) // hero warmup regenerated at Slot 1
            store.undoLineupChange()
            assertEquals(originalOrder, store.exercises)

            // While routine is staged, direct choose(otherGym) is refused; resumeRotation clears it
            assertFalse(store.choose(store.log.gyms[2]))
            store.resumeRotation()
            assertTrue(store.choose(store.log.gyms[2])) // BW
            store.start()
            val activeId = store.log.active!!.id
            assertTrue(store.save { it.record(it.active!!.next!!, 0.0, 10, 2, coachTime) })
            store.end(showSummary = true)
            assertEquals(activeId, store.completedSummarySession?.id)
            store.dismissCompletedSummary()
            assertNull(store.completedSummarySession)

            // Preference notes, replayOnboarding keeps history/routines, resetAllLocalData wipes all
            assertTrue(store.setPreference(Preference.excluded, Exercise.pushUp, note = "  Rest wrist  "))
            assertEquals("Rest wrist", file.load().preferenceNotes?.get(Exercise.pushUp))
            assertTrue(store.replayOnboarding())
            assertNull(store.log.selectedGymID)
            assertEquals(1, store.log.history.size)
            assertEquals(1, store.savedRoutines.size)

            assertTrue(store.resetAllLocalData())
            assertNull(store.log.selectedGymID)
            assertTrue(store.log.history.isEmpty())
            assertTrue(store.savedRoutines.isEmpty())

            // Corrupt file triggers loadFailed and refuses overwrites
            file.file.writeText("invalid-json")
            val failed = WorkoutStore(file)
            assertTrue(failed.loadFailed)
            assertFalse(failed.choose(failed.log.gyms[0]))
            assertEquals("invalid-json", file.file.readText())
        } finally {
            dir.deleteRecursively()
        }
    }

    private suspend fun eventually(timeoutMs: Long = 3_000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition() && System.currentTimeMillis() < deadline) {
            delay(5L)
        }
        assertTrue("Condition timed out after ${timeoutMs}ms", condition())
    }

    private fun assertThrowsFailure(expected: GeminiLiveProtocol.Failure, block: () -> Unit) {
        try {
            block()
            throw AssertionError("Expected $expected but succeeded")
        } catch (e: GeminiLiveProtocol.Failure) {
            assertEquals(expected, e)
        }
    }
}
