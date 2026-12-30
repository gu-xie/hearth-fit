package app.hearthfit.core

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import java.time.Instant
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

/**
 * Data embedded with the app. Each camera has one or two normalized landmark paths.
 * The exercise identifier, rather than its display name, determines the resources.
 */
@Serializable
data class MovementGuide(
    val id: Exercise,
    val angles: List<String>,
    val phase: List<String>,
    val cues: List<String>,
    val tracks: List<List<List<Point>>>,
    val timing: Timing? = null,
) {
    /**
     * A full recording has a path sample per video frame. A second pair of
     * phases covers the other side, with its own landmarks and timing.
     */
    @Serializable
    data class Timing(
        val frames: List<Int>,
        val fps: Int,
    ) {
        val frameCount: Int
            get() = frames.sum()

        val duration: Double
            get() = frameCount.toDouble() / fps.toDouble()

        /**
         * Keep subframe progress during seeks. Converting seconds directly to
         * integer ticks can truncate a frame boundary (e.g. 44/30 s) by a tick.
         */
        fun tick(at: Double, timescale: Int): Int {
            require(fps > 0 && timescale % fps == 0) {
                "timescale ($timescale) must be a multiple of fps ($fps)"
            }
            val safeSeconds = if (at.isNaN()) 0.0 else at
            val frame = min(
                (frameCount - 1).toDouble(),
                max(0.0, safeSeconds) * fps.toDouble() + 0.0001,
            )
            return (frame * (timescale / fps).toDouble()).toInt()
        }

        fun frame(at: Double): Int = tick(at = at, timescale = fps)

        fun isValid(samples: Int): Boolean =
            (fps == 30 || fps == 60) &&
                (frames.size == 2 || frames.size == 4) &&
                frames.all { it in 2..samples } &&
                frameCount == samples

        companion object {
            val symmetric: Timing = Timing(frames = listOf(60, 60), fps = 30)
        }
    }

    val clock: Timing
        get() = timing ?: Timing.symmetric

    data class Position(
        val segment: Int,
        val path: IntRange,
        val sample: Int,
    ) {
        val cue: Int get() = segment % 2
        val side: Int get() = segment / 2 + 1
    }

    @Serializable(with = PointSerializer::class)
    data class Point(
        val x: Double,
        val y: Double,
    )

    object PointSerializer : KSerializer<Point> {
        override val descriptor: SerialDescriptor =
            ListSerializer(Double.serializer()).descriptor

        override fun serialize(encoder: Encoder, value: Point) {
            if (encoder is JsonEncoder) {
                encoder.encodeJsonElement(
                    JsonArray(listOf(JsonPrimitive(value.x), JsonPrimitive(value.y))),
                )
            } else {
                val composite = encoder.beginCollection(descriptor, 2)
                composite.encodeDoubleElement(descriptor, 0, value.x)
                composite.encodeDoubleElement(descriptor, 1, value.y)
                composite.endStructure(descriptor)
            }
        }

        override fun deserialize(decoder: Decoder): Point {
            val x: Double
            val y: Double
            if (decoder is JsonDecoder) {
                val element = decoder.decodeJsonElement()
                if (element !is JsonArray || element.size != 2) {
                    throw SerializationException("Invalid path coordinate")
                }
                val first = element[0] as? JsonPrimitive
                val second = element[1] as? JsonPrimitive
                if (first == null || second == null || first.isString || second.isString) {
                    throw SerializationException("Invalid path coordinate")
                }
                x = first.doubleOrNull ?: throw SerializationException("Invalid path coordinate")
                y = second.doubleOrNull ?: throw SerializationException("Invalid path coordinate")
            } else {
                val composite = decoder.beginStructure(descriptor)
                val values = ArrayList<Double>(2)
                while (true) {
                    val index = composite.decodeElementIndex(descriptor)
                    if (index == CompositeDecoder.DECODE_DONE) break
                    values.add(composite.decodeDoubleElement(descriptor, index))
                }
                composite.endStructure(descriptor)
                if (values.size != 2) {
                    throw SerializationException("Invalid path coordinate")
                }
                x = values[0]
                y = values[1]
            }
            if (!x.isFiniteDouble() || !y.isFiniteDouble() || x !in 0.0..1.0 || y !in 0.0..1.0) {
                throw SerializationException("Invalid path coordinate")
            }
            return Point(x = x, y = y)
        }
    }

    fun position(at: Double): Position {
        val frame = clock.frame(at = at)
        val recorded = timing
        if (recorded == null) {
            return Position(
                segment = if (frame >= sideFrames) 1 else 0,
                path = 0 until (sideFrames - hold),
                sample = sample(frame = frame),
            )
        }
        var start = 0
        for ((segment, count) in recorded.frames.withIndex()) {
            if (frame < start + count) {
                return Position(
                    segment = segment,
                    path = start until (start + count),
                    sample = frame - start,
                )
            }
            start += count
        }
        error("A validated guide covers the entire movie")
    }

    fun phaseLabel(at: Position): String {
        val name = phase[at.cue]
        return if (clock.frames.size == 4) "$name · ${at.side}/2" else name
    }

    fun movie(angle: Int): String = "${cover(id)}-$angle"

    fun movieAssetPath(angle: Int): String = "motion/${movie(angle)}.mp4"

    companion object {
        private const val sideFrames: Int = 60
        private const val hold: Int = 5

        /**
         * The return phase plays the 55 rendered poses in reverse. Each phase
         * starts with a five-frame hold. Clamp the last seek inside the movie.
         */
        fun sample(at: Double): Int = sample(frame = Timing.symmetric.frame(at = at))

        private fun sample(frame: Int): Int {
            val pose = if (frame < sideFrames) frame - hold else 2 * sideFrames - 1 - frame
            return min(sideFrames - hold - 1, max(0, pose))
        }

        fun catalog(json: String): Map<Exercise, MovementGuide> {
            val guides = HearthJson.decodeFromString<List<MovementGuide>>(json)
            val result = LinkedHashMap<Exercise, MovementGuide>(guides.size)
            for (guide in guides) {
                val labelsValid = listOf(guide.angles, guide.phase, guide.cues).all { list ->
                    list.size == 2 && list.none { it.isEmpty() }
                }
                val tracksValid = guide.tracks.size == 2 && guide.tracks.all { view ->
                    view.size in 1..2 && view.all { path ->
                        guide.timing?.isValid(path.size) ?: (path.size == sideFrames - hold)
                    }
                }
                if (result.containsKey(guide.id) || !labelsValid || !tracksValid) {
                    throw SerializationException("Malformed movement guide for ${guide.id.rawValue}")
                }
                result[guide.id] = guide
            }
            return result
        }

        fun catalog(bytes: ByteArray): Map<Exercise, MovementGuide> =
            catalog(bytes.toString(Charsets.UTF_8))

        fun cover(exercise: Exercise): String = "demo-${exercise.rawValue}"

        fun coverAssetPath(exercise: Exercise): String = "motion/${cover(exercise)}.png"
    }
}

/**
 * Snapshot of playback state handed between the inline workout player and full-screen preview.
 */
data class MovementPlaybackState(
    val exercise: Exercise,
    val seconds: Double = 0.0,
    val angle: Int = 0,
    val halfSpeed: Boolean = false,
    val playing: Boolean? = null,
    val autoPaused: Boolean = false,
    val completedLoops: Int = 0,
)

/**
 * Plays repeating exercise demos `maxLoops` times (default 2) and then pauses cleanly,
 * while keeping manual pause distinct from auto-pause so advancing to the next lift
 * plays a fresh demo unless the lifter explicitly paused.
 */
class MovementPlaybackTracker(maxLoops: Int = defaultLoops) {
    val maxLoops: Int = max(1, maxLoops)

    var completedLoops: Int = 0
        private set

    var manuallyPaused: Boolean = false
        private set

    var autoPaused: Boolean = false
        private set

    val shouldAutoPlay: Boolean
        get() = !manuallyPaused

    fun resetForNewExercise() {
        completedLoops = 0
        autoPaused = false
    }

    fun userSetPlaying(playing: Boolean) {
        manuallyPaused = !playing
        autoPaused = false
        if (playing) completedLoops = 0
    }

    fun syncedFromExternal(playing: Boolean?) {
        if (playing == null) return
        manuallyPaused = !playing
        autoPaused = false
        if (playing) completedLoops = 0
    }

    fun restore(state: MovementPlaybackState) {
        completedLoops = max(0, min(maxLoops - 1, state.completedLoops))
        if (state.autoPaused) {
            autoPaused = true
            manuallyPaused = false
        } else if (state.playing != null) {
            manuallyPaused = !state.playing
            autoPaused = false
        }
    }

    fun restart() {
        completedLoops = 0
        autoPaused = false
    }

    /**
     * Record a completed animation rep. Returns `true` to loop from 0,
     * or `false` once `maxLoops` full plays have completed and playback should pause.
     */
    fun handleClipEnded(): Boolean {
        completedLoops += 1
        if (completedLoops < maxLoops) {
            return true
        }
        completedLoops = 0
        autoPaused = true
        return false
    }

    fun playbackState(
        exercise: Exercise,
        seconds: Double,
        angle: Int,
        halfSpeed: Boolean,
        playerPlaying: Boolean,
        playerFailed: Boolean,
    ): MovementPlaybackState {
        if (playerFailed) {
            return MovementPlaybackState(
                exercise = exercise,
                seconds = seconds,
                angle = angle,
                halfSpeed = halfSpeed,
                playing = null,
                autoPaused = false,
                completedLoops = 0,
            )
        }
        if (autoPaused) {
            return MovementPlaybackState(
                exercise = exercise,
                seconds = seconds,
                angle = angle,
                halfSpeed = halfSpeed,
                playing = false,
                autoPaused = true,
                completedLoops = 0,
            )
        }
        if (manuallyPaused) {
            return MovementPlaybackState(
                exercise = exercise,
                seconds = seconds,
                angle = angle,
                halfSpeed = halfSpeed,
                playing = false,
                autoPaused = false,
                completedLoops = completedLoops,
            )
        }
        return MovementPlaybackState(
            exercise = exercise,
            seconds = seconds,
            angle = angle,
            halfSpeed = halfSpeed,
            playing = playerPlaying,
            autoPaused = false,
            completedLoops = completedLoops,
        )
    }

    fun copy(): MovementPlaybackTracker = MovementPlaybackTracker(maxLoops).also {
        it.completedLoops = completedLoops
        it.manuallyPaused = manuallyPaused
        it.autoPaused = autoPaused
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MovementPlaybackTracker) return false
        return maxLoops == other.maxLoops &&
            completedLoops == other.completedLoops &&
            manuallyPaused == other.manuallyPaused &&
            autoPaused == other.autoPaused
    }

    override fun hashCode(): Int {
        var result = maxLoops
        result = 31 * result + completedLoops
        result = 31 * result + manuallyPaused.hashCode()
        result = 31 * result + autoPaused.hashCode()
        return result
    }

    override fun toString(): String =
        "MovementPlaybackTracker(maxLoops=$maxLoops, completedLoops=$completedLoops, " +
            "manuallyPaused=$manuallyPaused, autoPaused=$autoPaused)"

    companion object {
        const val defaultLoops: Int = 2
    }
}

/**
 * A read-only snapshot of a draft, a live plan, or one exercise from the library.
 * Only the presenting screen can offer to start an already verified draft.
 */
data class MovementRoutine(
    val id: UUID = UUID.randomUUID(),
    val items: List<Item>,
    val split: Split? = null,
    val minutes: Int? = null,
    val startIndex: Int = 0,
    val focusOne: Boolean = true,
    val restUntil: Instant? = null,
) {
    data class Item(
        val id: Exercise,
        val workReps: List<Int>,
        val rest: Int?,
        val targets: List<SetTarget>? = null,
        val unit: WeightUnit? = null,
    )

    val workSets: Int
        get() = items.sumOf { it.workReps.size }

    constructor(exercise: Exercise) : this(
        id = UUID.randomUUID(),
        items = listOf(Item(id = exercise, workReps = emptyList(), rest = null)),
        split = null,
        minutes = null,
        startIndex = 0,
        focusOne = true,
        restUntil = null,
    )

    companion object {
        fun from(
            lifts: List<PlannedLift>,
            split: Split,
            minutes: Int,
            focus: Exercise? = null,
            restUntil: Instant? = null,
            unit: WeightUnit? = null,
            unresolved: Set<Exercise> = emptySet(),
        ): MovementRoutine? {
            if (lifts.isEmpty()) return null
            val startIndex = if (focus != null) {
                val index = lifts.indexOfFirst { it.exercise == focus }
                if (index < 0) return null
                index
            } else {
                0
            }
            val timing = WorkoutTiming(lifts = lifts, minutes = minutes)
            val items = lifts.map { lift ->
                Item(
                    id = lift.exercise,
                    workReps = lift.sets.filter { !it.isWarmup }.map { it.reps },
                    rest = when {
                        lift.exercise.heavy -> WorkoutTiming.heavyRest
                        lift.exercise.isCore -> WorkoutTiming.coreRest
                        else -> timing.regularRest
                    },
                    targets = if (unresolved.contains(lift.exercise)) null else lift.sets,
                    unit = unit,
                )
            }
            return MovementRoutine(
                id = UUID.randomUUID(),
                items = items,
                split = split,
                minutes = minutes,
                startIndex = startIndex,
                focusOne = focus != null || items.size == 1,
                restUntil = restUntil,
            )
        }
    }
}
