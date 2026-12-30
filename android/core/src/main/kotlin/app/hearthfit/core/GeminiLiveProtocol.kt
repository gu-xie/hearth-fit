package app.hearthfit.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Base64

sealed class CoachCommand {
    data class Reshape(val request: CoachPlanRequest) : CoachCommand()
    data class Pair(val station: CoachPair.Station) : CoachCommand()
    data class DraftSet(
        val exercise: Exercise? = null,
        val weight: Double? = null,
        val unit: WeightUnit? = null,
        val reps: Int,
        val reserve: Int? = null,
    ) : CoachCommand()

    data class Guide(
        val exercise: Exercise? = null,
        val phase: String? = null,
        val angle: String? = null,
        val halfSpeed: Boolean = false,
    ) : CoachCommand()

    data class Explain(val exercise: Exercise? = null) : CoachCommand()
    data class Prioritize(val exercise: Exercise, val split: Split? = null) : CoachCommand()
    data class Rack(val pairs: List<Double>, val unit: WeightUnit? = null) : CoachCommand()
    data class Setup(
        val exercise: Exercise,
        val station: String,
        val seat: Int,
        val grip: StationNote.Grip,
    ) : CoachCommand()

    data class Rest(val seconds: Int) : CoachCommand()
    data object Discard : CoachCommand()
}

/**
 * A small, closed set of requests. Model text and transcripts are display
 * only. Neither evaluates code, opens URLs nor directly modifies the log.
 */
object GeminiLiveProtocol {
    const val endpoint: String =
        "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    const val model: String = "gemini-live-1"

    private const val MAX_MESSAGE_BYTES = 1_048_576
    private const val MAX_PCM_BYTES = 32_000
    private const val MAX_FUNCTION_CALLS = 16
    private const val MAX_CANCELLATIONS = 64
    private const val MAX_CALL_GATE_IDS = 512

    private val strictJson = Json {
        ignoreUnknownKeys = false
        isLenient = false
    }

    sealed class Failure : Exception() {
        data object Malformed : Failure()
        data object Ended : Failure()
    }

    data class Call(
        val id: String,
        val name: String,
        val command: CoachCommand?,
    )

    data class Event(
        val setupComplete: Empty? = null,
        val serverContent: Content? = null,
        val toolCall: Tools? = null,
        val toolCallCancellation: Cancellation? = null,
        val goAway: Empty? = null,
        val error: Empty? = null,
    ) {
        data object Empty

        data class Tools(val functionCalls: List<Call>)

        data class Cancellation(val ids: List<String>)

        data class Content(
            val inputTranscription: Transcription? = null,
            val outputTranscription: Transcription? = null,
            val modelTurn: Turn? = null,
            val interrupted: Boolean? = null,
            val turnComplete: Boolean? = null,
        ) {
            data class Transcription(val text: String? = null)

            data class Turn(val parts: List<Part>? = null) {
                data class Part(val inlineData: Blob? = null) {
                    data class Blob(
                        val mimeType: String,
                        val data: ByteArray,
                    ) {
                        override fun equals(other: Any?): Boolean {
                            if (this === other) return true
                            if (other !is Blob) return false
                            return mimeType == other.mimeType && data.contentEquals(other.data)
                        }

                        override fun hashCode(): Int {
                            var result = mimeType.hashCode()
                            result = 31 * result + data.contentHashCode()
                            return result
                        }
                    }
                }
            }
        }
    }

    /**
     * Each connection has its own ID set. Even duplicate deliveries and
     * cancellations racing the tool call can never re-open the same draft.
     */
    class CallGate {
        private val handled = LinkedHashSet<String>()

        fun cancel(ids: List<String>) {
            handled.addAll(ids)
        }

        fun accept(call: Call): Boolean =
            handled.size < MAX_CALL_GATE_IDS && handled.add(call.id)
    }

    enum class Result(val rawValue: String) {
        review("review"),
        unavailable("unavailable"),
        discarded("discarded"),
        duplicate("duplicate"),
    }

    fun decode(text: String): Event = decode(text.toByteArray(Charsets.UTF_8))

    fun decode(data: ByteArray): Event {
        if (data.size > MAX_MESSAGE_BYTES) throw Failure.Malformed
        val utf8 = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(data))
                .toString()
        } catch (_: Exception) {
            throw Failure.Malformed
        }
        val root = try {
            strictJson.parseToJsonElement(utf8)
        } catch (_: Exception) {
            throw Failure.Malformed
        } as? JsonObject ?: throw Failure.Malformed

        val errorObj = parseOptionalEmpty(root, "error")
        val goAwayObj = parseOptionalEmpty(root, "goAway")
        val setupCompleteObj = parseOptionalEmpty(root, "setupComplete")
        val serverContent = parseOptionalContent(root["serverContent"])
        val toolCall = parseOptionalTools(root["toolCall"])
        val toolCallCancellation = parseOptionalCancellation(root["toolCallCancellation"])

        if (errorObj != null || goAwayObj != null) throw Failure.Ended
        if ((toolCall?.functionCalls?.size ?: 0) > MAX_FUNCTION_CALLS) throw Failure.Malformed
        if ((toolCallCancellation?.ids?.size ?: 0) > MAX_CANCELLATIONS) throw Failure.Malformed

        return Event(
            setupComplete = setupCompleteObj,
            serverContent = serverContent,
            toolCall = toolCall,
            toolCallCancellation = toolCallCancellation,
            goAway = null,
            error = null,
        )
    }

    // Fixed public vocabulary, independent of the current user and workout.
    fun setup(): String {
        fun field(type: String, description: String = ""): JsonObject = JsonObject(
            mapOf(
                "type" to JsonPrimitive(type),
                "description" to JsonPrimitive(description),
            ),
        )

        fun choice(names: List<String>): JsonObject = JsonObject(
            mapOf(
                "type" to JsonPrimitive("STRING"),
                "enum" to JsonArray(names.map { JsonPrimitive(it) }),
            ),
        )

        fun list(item: JsonObject): JsonObject = JsonObject(
            mapOf(
                "type" to JsonPrimitive("ARRAY"),
                "items" to item,
            ),
        )

        fun tool(
            name: String,
            purpose: String,
            fields: Map<String, JsonObject> = emptyMap(),
            required: List<String> = emptyList(),
        ): JsonObject {
            val declaration = LinkedHashMap<String, JsonElement>()
            declaration["name"] = JsonPrimitive(name)
            declaration["description"] = JsonPrimitive(purpose)
            if (fields.isNotEmpty()) {
                val parameters = LinkedHashMap<String, JsonElement>()
                parameters["type"] = JsonPrimitive("OBJECT")
                parameters["properties"] = JsonObject(fields)
                if (required.isNotEmpty()) {
                    parameters["required"] = JsonArray(required.map { JsonPrimitive(it) })
                }
                declaration["parameters"] = JsonObject(parameters)
            }
            return JsonObject(declaration)
        }

        val lift = field("STRING", "Exact exercise ID from the system vocabulary. Omit for current lift.")
        val unit = choice(listOf("kg", "lb"))
        val tools = listOf(
            tool(
                name = "reshape_today",
                purpose = "Replan Today for 20, 30, 45 or 60 minutes. For no cables exclude both lowCable and highCable.",
                fields = mapOf(
                    "minutes" to field("INTEGER"),
                    "keep" to list(lift),
                    "focus" to choice(Muscle.entries.map { it.rawValue }),
                    "unavailable" to list(choice(Equipment.entries.map { it.rawValue })),
                ),
                required = listOf("minutes"),
            ),
            tool(
                name = "pair_here",
                purpose = "Pair unstarted lifts at an available station while waiting for another.",
                fields = mapOf(
                    "location" to choice(CoachPair.Station.entries.map { it.rawValue }),
                ),
                required = listOf("location"),
            ),
            tool(
                name = "draft_set",
                purpose = "Draft a complete set, including any corrections. Weight is per dumbbell or total bar. Omit unspoken weight and unit.",
                fields = mapOf(
                    "exercise" to lift,
                    "weight" to field("NUMBER"),
                    "unit" to unit,
                    "reps" to field("INTEGER"),
                    "reserve" to field("INTEGER", "Explicit reps left, 0 to 4. Use 4 for four or more."),
                ),
                required = listOf("reps"),
            ),
            tool(
                name = "show_guide",
                purpose = "Open an offline demo. Omit phase for full rep.",
                fields = mapOf(
                    "exercise" to lift,
                    "phase" to field("STRING", "Named phase e.g. Lower, Press, Return"),
                    "angle" to choice(listOf("Overhead", "Side", "Front", "Rear", "Angled")),
                    "halfSpeed" to field("BOOLEAN"),
                ),
            ),
            tool(
                name = "explain_weight",
                purpose = "Open local progression reasons and compare gyms.",
                fields = mapOf("exercise" to lift),
            ),
            tool(
                name = "next_time",
                purpose = "Prioritize a lift once on a future day.",
                fields = mapOf(
                    "exercise" to lift,
                    "split" to choice(Split.entries.map { it.rawValue }),
                ),
                required = listOf("exercise"),
            ),
            tool(
                name = "review_rack",
                purpose = "Review a travel dumbbell rack or open the local photo reader. Only include explicitly spoken pair weights.",
                fields = mapOf(
                    "pairs" to list(field("NUMBER")),
                    "unit" to unit,
                ),
            ),
            tool(
                name = "machine_setup",
                purpose = "Draft seat and grip for a particular machine at the current gym.",
                fields = mapOf(
                    "exercise" to lift,
                    "station" to field("STRING", "Short location such as By the window"),
                    "seat" to field("INTEGER"),
                    "grip" to choice(StationNote.Grip.entries.map { it.rawValue }),
                ),
                required = listOf("exercise", "station", "seat", "grip"),
            ),
            tool(
                name = "adjust_rest",
                purpose = "Change current rest by -15 or +15 seconds. Use 0 only to skip.",
                fields = mapOf("seconds" to field("INTEGER")),
                required = listOf("seconds"),
            ),
            tool(
                name = "discard_draft",
                purpose = "Dismiss the unsaved proposal. Cannot undo logged work.",
            ),
        )

        val instruction = """
            You route short spoken workout requests to Hearth Fit. You have no access to logs, equipment, photos or Health.
            Use one matching tool per request. Wait for the full utterance. For a correction repeat the complete corrected
            draft, retaining only numbers the speaker supplied. If ambiguous ask a short clarifying question.
            Do not invent facts, choose weights, give medical or injury advice, or claim something is saved.
            Answer in one short sentence. Say to review on screen. Changes require a tap. Never request secrets or personal details.
            Exercise IDs: ${Exercise.entries.joinToString(", ") { it.rawValue }}.
        """.trimIndent()

        val payload = JsonObject(
            mapOf(
                "setup" to JsonObject(
                    mapOf(
                        "model" to JsonPrimitive("models/$model"),
                        "generationConfig" to JsonObject(
                            mapOf("responseModalities" to JsonArray(listOf(JsonPrimitive("AUDIO")))),
                        ),
                        "systemInstruction" to JsonObject(
                            mapOf(
                                "parts" to JsonArray(
                                    listOf(JsonObject(mapOf("text" to JsonPrimitive(instruction)))),
                                ),
                            ),
                        ),
                        "inputAudioTranscription" to JsonObject(emptyMap()),
                        "outputAudioTranscription" to JsonObject(emptyMap()),
                        "tools" to JsonArray(
                            listOf(JsonObject(mapOf("functionDeclarations" to JsonArray(tools)))),
                        ),
                    ),
                ),
            ),
        )
        return encodeSortedJson(payload)
    }

    fun audio(pcm: ByteArray): String {
        if (pcm.isEmpty() || pcm.size % 2 != 0 || pcm.size > MAX_PCM_BYTES) {
            throw Failure.Malformed
        }
        val payload = JsonObject(
            mapOf(
                "realtimeInput" to JsonObject(
                    mapOf(
                        "audio" to JsonObject(
                            mapOf(
                                "mimeType" to JsonPrimitive("audio/pcm;rate=16000"),
                                "data" to JsonPrimitive(Base64.getEncoder().encodeToString(pcm)),
                            ),
                        ),
                    ),
                ),
            ),
        )
        return encodeSortedJson(payload)
    }

    fun response(results: List<Pair<Call, Result>>): String {
        val responses = results.map { (call, result) ->
            JsonObject(
                mapOf(
                    "id" to JsonPrimitive(call.id),
                    "name" to JsonPrimitive(call.name),
                    "response" to JsonObject(mapOf("status" to JsonPrimitive(result.rawValue))),
                ),
            )
        }
        val payload = JsonObject(
            mapOf(
                "toolResponse" to JsonObject(
                    mapOf("functionResponses" to JsonArray(responses)),
                ),
            ),
        )
        return encodeSortedJson(payload)
    }

    // --- Strict decoding helpers ---

    private data class Arguments(
        val minutes: Int? = null,
        val keep: List<Exercise>? = null,
        val focus: Muscle? = null,
        val unavailable: List<Equipment>? = null,
        val location: CoachPair.Station? = null,
        val exercise: Exercise? = null,
        val weight: Double? = null,
        val unit: WeightUnit? = null,
        val reps: Int? = null,
        val reserve: Int? = null,
        val phase: String? = null,
        val angle: String? = null,
        val halfSpeed: Boolean? = null,
        val split: Split? = null,
        val pairs: List<Double>? = null,
        val station: String? = null,
        val seat: Int? = null,
        val grip: StationNote.Grip? = null,
        val seconds: Int? = null,
    ) {
        fun command(named: String): CoachCommand? = when (named) {
            "reshape_today" -> {
                if (minutes == null || minutes !in setOf(20, 30, 45, 60) || (keep?.size ?: 0) > 11) {
                    null
                } else {
                    CoachCommand.Reshape(
                        CoachPlanRequest(
                            minutes = minutes,
                            keep = keep ?: emptyList(),
                            focus = focus,
                            unavailable = (unavailable ?: emptyList()).toSet(),
                        ),
                    )
                }
            }

            "pair_here" -> location?.let { CoachCommand.Pair(it) }

            "draft_set" -> {
                val resolvedWeight = weight ?: 0.0
                if (reps == null ||
                    reps !in 1..999 ||
                    (reserve ?: 0) !in 0..4 ||
                    !resolvedWeight.isFiniteDouble() ||
                    resolvedWeight !in 0.0..2_000.0
                ) {
                    null
                } else {
                    CoachCommand.DraftSet(
                        exercise = exercise,
                        weight = weight,
                        unit = unit,
                        reps = reps,
                        reserve = reserve,
                    )
                }
            }

            "show_guide" -> {
                if ((phase?.length ?: 0) > 24 || (angle?.length ?: 0) > 16) {
                    null
                } else {
                    CoachCommand.Guide(
                        exercise = exercise,
                        phase = phase,
                        angle = angle,
                        halfSpeed = halfSpeed ?: false,
                    )
                }
            }

            "explain_weight" -> CoachCommand.Explain(exercise)

            "next_time" -> exercise?.let { CoachCommand.Prioritize(it, split) }

            "review_rack" -> {
                val labels = pairs ?: emptyList()
                if (labels.size > 60 || (labels.isNotEmpty() && LoadRange.exact(labels) == null)) {
                    null
                } else {
                    CoachCommand.Rack(labels, unit)
                }
            }

            "machine_setup" -> {
                if (exercise == null ||
                    station == null ||
                    seat == null ||
                    grip == null ||
                    seat !in 1..99 ||
                    station.graphemeCount() !in 1..40
                ) {
                    null
                } else {
                    CoachCommand.Setup(exercise, station, seat, grip)
                }
            }

            "adjust_rest" -> {
                if (seconds == null || seconds !in setOf(-15, 0, 15)) {
                    null
                } else {
                    CoachCommand.Rest(seconds)
                }
            }

            "discard_draft" -> CoachCommand.Discard

            else -> null
        }
    }

    private val exerciseByRaw: Map<String, Exercise> by lazy {
        Exercise.entries.associateBy { it.rawValue }
    }
    private val muscleByRaw: Map<String, Muscle> by lazy {
        Muscle.entries.associateBy { it.rawValue }
    }
    private val equipmentByRaw: Map<String, Equipment> by lazy {
        Equipment.entries.associateBy { it.rawValue }
    }
    private val stationByRaw: Map<String, CoachPair.Station> by lazy {
        CoachPair.Station.entries.associateBy { it.rawValue }
    }
    private val unitByRaw: Map<String, WeightUnit> by lazy {
        WeightUnit.entries.associateBy { it.rawValue }
    }
    private val splitByRaw: Map<String, Split> by lazy {
        Split.entries.associateBy { it.rawValue }
    }
    private val gripByRaw: Map<String, StationNote.Grip> by lazy {
        StationNote.Grip.entries.associateBy { it.rawValue }
    }

    private fun parseOptionalEmpty(obj: JsonObject, key: String): Event.Empty? {
        val el = obj[key] ?: return null
        if (el is JsonNull) return null
        if (el !is JsonObject) throw Failure.Malformed
        return Event.Empty
    }

    private fun parseOptionalTools(el: JsonElement?): Event.Tools? {
        if (el == null || el is JsonNull) return null
        val obj = el as? JsonObject ?: throw Failure.Malformed
        val callsEl = obj["functionCalls"] as? JsonArray ?: throw Failure.Malformed
        return Event.Tools(functionCalls = callsEl.map { parseCall(it) })
    }

    private fun parseCall(el: JsonElement): Call {
        val obj = el as? JsonObject ?: throw Failure.Malformed
        val id = parseStrictString(obj["id"]) ?: throw Failure.Malformed
        val name = parseStrictString(obj["name"]) ?: throw Failure.Malformed
        if (id.toByteArray(Charsets.UTF_8).size !in 1..256 ||
            name.toByteArray(Charsets.UTF_8).size !in 1..64
        ) {
            throw Failure.Malformed
        }
        val willContinue = parseOptionalStrictBoolean(obj, "willContinue")
        val command: CoachCommand? = when {
            willContinue == true -> null
            !obj.containsKey("args") -> Arguments().command(name)
            else -> parseArgumentsOrNull(obj["args"])?.command(name)
        }
        return Call(id = id, name = name, command = command)
    }

    private fun parseArgumentsOrNull(el: JsonElement?): Arguments? {
        val obj = el as? JsonObject ?: return null
        return try {
            Arguments(
                minutes = parseOptionalStrictInt(obj, "minutes"),
                keep = parseOptionalStrictEnumList(obj, "keep", exerciseByRaw),
                focus = parseOptionalStrictEnum(obj, "focus", muscleByRaw),
                unavailable = parseOptionalStrictEnumList(obj, "unavailable", equipmentByRaw),
                location = parseOptionalStrictEnum(obj, "location", stationByRaw),
                exercise = parseOptionalStrictEnum(obj, "exercise", exerciseByRaw),
                weight = parseOptionalStrictDouble(obj, "weight"),
                unit = parseOptionalStrictEnum(obj, "unit", unitByRaw),
                reps = parseOptionalStrictInt(obj, "reps"),
                reserve = parseOptionalStrictInt(obj, "reserve"),
                phase = parseOptionalStrictString(obj, "phase"),
                angle = parseOptionalStrictString(obj, "angle"),
                halfSpeed = parseOptionalStrictBoolean(obj, "halfSpeed"),
                split = parseOptionalStrictEnum(obj, "split", splitByRaw),
                pairs = parseOptionalStrictDoubleList(obj, "pairs"),
                station = parseOptionalStrictString(obj, "station"),
                seat = parseOptionalStrictInt(obj, "seat"),
                grip = parseOptionalStrictEnum(obj, "grip", gripByRaw),
                seconds = parseOptionalStrictInt(obj, "seconds"),
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun parseOptionalCancellation(el: JsonElement?): Event.Cancellation? {
        if (el == null || el is JsonNull) return null
        val obj = el as? JsonObject ?: throw Failure.Malformed
        val idsEl = obj["ids"] as? JsonArray ?: throw Failure.Malformed
        val ids = idsEl.map { parseStrictString(it) ?: throw Failure.Malformed }
        return Event.Cancellation(ids = ids)
    }

    private fun parseOptionalContent(el: JsonElement?): Event.Content? {
        if (el == null || el is JsonNull) return null
        val obj = el as? JsonObject ?: throw Failure.Malformed
        val inputTranscription = parseOptionalTranscription(obj["inputTranscription"])
        val outputTranscription = parseOptionalTranscription(obj["outputTranscription"])
        val modelTurn = parseOptionalTurn(obj["modelTurn"])
        val interrupted = parseOptionalStrictBoolean(obj, "interrupted")
        val turnComplete = parseOptionalStrictBoolean(obj, "turnComplete")
        return Event.Content(
            inputTranscription = inputTranscription,
            outputTranscription = outputTranscription,
            modelTurn = modelTurn,
            interrupted = interrupted,
            turnComplete = turnComplete,
        )
    }

    private fun parseOptionalTranscription(el: JsonElement?): Event.Content.Transcription? {
        if (el == null || el is JsonNull) return null
        val obj = el as? JsonObject ?: throw Failure.Malformed
        val text = parseOptionalStrictString(obj, "text")
        return Event.Content.Transcription(text = text)
    }

    private fun parseOptionalTurn(el: JsonElement?): Event.Content.Turn? {
        if (el == null || el is JsonNull) return null
        val obj = el as? JsonObject ?: throw Failure.Malformed
        val partsEl = obj["parts"]
        val parts = if (partsEl == null || partsEl is JsonNull) {
            null
        } else {
            val arr = partsEl as? JsonArray ?: throw Failure.Malformed
            arr.map { partEl ->
                val partObj = partEl as? JsonObject ?: throw Failure.Malformed
                val blobEl = partObj["inlineData"]
                val blob = if (blobEl == null || blobEl is JsonNull) {
                    null
                } else {
                    val blobObj = blobEl as? JsonObject ?: throw Failure.Malformed
                    val mimeType = parseStrictString(blobObj["mimeType"]) ?: throw Failure.Malformed
                    val dataStr = parseStrictString(blobObj["data"]) ?: throw Failure.Malformed
                    val bytes = try {
                        Base64.getDecoder().decode(dataStr)
                    } catch (_: IllegalArgumentException) {
                        throw Failure.Malformed
                    }
                    Event.Content.Turn.Part.Blob(mimeType = mimeType, data = bytes)
                }
                Event.Content.Turn.Part(inlineData = blob)
            }
        }
        return Event.Content.Turn(parts = parts)
    }

    private fun parseStrictString(el: JsonElement?): String? {
        val primitive = el as? JsonPrimitive ?: return null
        if (!primitive.isString) return null
        return primitive.content
    }

    private fun parseOptionalStrictString(obj: JsonObject, key: String): String? {
        val el = obj[key] ?: return null
        if (el is JsonNull) return null
        return parseStrictString(el) ?: throw Failure.Malformed
    }

    private fun parseOptionalStrictBoolean(obj: JsonObject, key: String): Boolean? {
        val el = obj[key] ?: return null
        if (el is JsonNull) return null
        val primitive = el as? JsonPrimitive ?: throw Failure.Malformed
        if (primitive.isString) throw Failure.Malformed
        return when (primitive.content) {
            "true" -> true
            "false" -> false
            else -> throw Failure.Malformed
        }
    }

    private fun parseOptionalStrictInt(obj: JsonObject, key: String): Int? {
        val el = obj[key] ?: return null
        if (el is JsonNull) return null
        val primitive = el as? JsonPrimitive ?: throw Failure.Malformed
        if (primitive.isString) throw Failure.Malformed
        return primitive.content.toIntOrNull() ?: throw Failure.Malformed
    }

    private fun parseStrictDouble(el: JsonElement): Double {
        val primitive = el as? JsonPrimitive ?: throw Failure.Malformed
        if (primitive.isString) throw Failure.Malformed
        if (primitive.content == "true" || primitive.content == "false") throw Failure.Malformed
        val value = primitive.content.toDoubleOrNull() ?: throw Failure.Malformed
        if (!value.isFiniteDouble()) throw Failure.Malformed
        return value
    }

    private fun parseOptionalStrictDouble(obj: JsonObject, key: String): Double? {
        val el = obj[key] ?: return null
        if (el is JsonNull) return null
        return parseStrictDouble(el)
    }

    private fun parseOptionalStrictDoubleList(obj: JsonObject, key: String): List<Double>? {
        val el = obj[key] ?: return null
        if (el is JsonNull) return null
        val arr = el as? JsonArray ?: throw Failure.Malformed
        return arr.map { parseStrictDouble(it) }
    }

    private fun <T> parseOptionalStrictEnum(obj: JsonObject, key: String, table: Map<String, T>): T? {
        val el = obj[key] ?: return null
        if (el is JsonNull) return null
        val raw = parseStrictString(el) ?: throw Failure.Malformed
        return table[raw] ?: throw Failure.Malformed
    }

    private fun <T> parseOptionalStrictEnumList(
        obj: JsonObject,
        key: String,
        table: Map<String, T>,
    ): List<T>? {
        val el = obj[key] ?: return null
        if (el is JsonNull) return null
        val arr = el as? JsonArray ?: throw Failure.Malformed
        return arr.map { item ->
            val raw = parseStrictString(item) ?: throw Failure.Malformed
            table[raw] ?: throw Failure.Malformed
        }
    }

    private fun sortKeysRecursively(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> JsonObject(
            element.entries
                .sortedBy { it.key }
                .associate { (k, v) -> k to sortKeysRecursively(v) },
        )

        is JsonArray -> JsonArray(element.map { sortKeysRecursively(it) })
        else -> element
    }

    private fun encodeSortedJson(element: JsonElement): String =
        HearthJson.encodeToString(JsonElement.serializer(), sortKeysRecursively(element))
}
