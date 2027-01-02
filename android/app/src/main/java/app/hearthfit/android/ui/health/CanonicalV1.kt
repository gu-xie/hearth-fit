package app.hearthfit.android.ui.health

import android.util.JsonReader
import android.util.JsonToken
import java.time.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable
internal data class ReplicaPage(
    val version: Int,
    val revision: Long,
    val reporting_time_zone: String,
    val records: List<ReplicaEvent>,
    val next_cursor: String?,
    val changes_cursor: String?,
)

@Serializable
internal data class ReplicaEvent(
    val kind: String,
    val id: String,
    val revision: Long,
    val data: JsonObject?,
    val replaced_by: String?,
)

@Serializable
internal data class V1Workout(
    val date: String,
    val start_ms: Long,
    val end_ms: Long,
    val active_ms: Long,
    val title: String?,
    val subtype: String,
    val sources: List<Source>,
    val sets: List<Set>,
    val review_ids: List<String>,
    val effort: Int,
    val effort_method: String,
    val distance_mm: Long?,
    val active_energy_mkcal: Long?,
    val hr: HR,
) {
    @Serializable data class Source(
        val ecosystem: String, val origin_record_id: String, val device_id: String, val revision: Long,
    )
    @Serializable data class Set(val id: String, val exercise: String, val reps: Int, val weight_g: Long?)
    @Serializable data class HR(
        val sample_count: Int, val mean_bpm: Int?, val peak_bpm: Int?, val ecosystems: List<String>,
    )
}

@Serializable
internal data class V1Sleep(
    val start_ms: Long, val end_ms: Long, val asleep_ms: Long, val ecosystem: String,
    val stages: List<Stage>,
) {
    @Serializable data class Stage(val start_ms: Long, val end_ms: Long, val stage: String)
}

@Serializable
internal data class V1Day(
    val date: String, val steps: Int?, val distance_mm: Long?, val active_energy_mkcal: Long?,
    val sleep: V1Sleep?, val hrv_milli_ms: Long?, val hrv_method: String?, val rhr_milli_bpm: Long?,
    val readiness: Int?, val strain_milli: Long?, val workout_efforts: List<Effort>,
    val source_counts: Map<String, Int>,
) {
    @Serializable data class Effort(val id: String, val effort: Int)
}

@Serializable
internal data class V1Today(
    val date: String, val steps: Int?, val strain_milli: Long?, val sleep: V1Sleep?,
    val readiness: Int?, val message: String?,
)

@Serializable
internal data class V1Sources(val source_counts: Map<String, Int>)

// Json.decodeFromString alone accepts duplicate names (last value wins). Check the
// authenticated stream before turning objects into maps, including escaped names.
internal fun decodeReplicaPage(body: String): ReplicaPage {
    JsonReader(body.reader()).use { reader ->
        fun checkValue() {
            when (reader.peek()) {
                JsonToken.BEGIN_OBJECT -> {
                    reader.beginObject()
                    val names = HashSet<String>()
                    while (reader.hasNext()) {
                        require(names.add(reader.nextName()))
                        checkValue()
                    }
                    reader.endObject()
                }
                JsonToken.BEGIN_ARRAY -> {
                    reader.beginArray()
                    while (reader.hasNext()) checkValue()
                    reader.endArray()
                }
                JsonToken.NUMBER -> require(reader.nextString().toLong() in -9007199254740991L..9007199254740991L)
                JsonToken.STRING -> require(reader.nextString().let { it == it.encodeToByteArray().decodeToString() })
                else -> reader.skipValue()
            }
        }
        checkValue()
        require(reader.peek() == JsonToken.END_DOCUMENT)
    }
    return Json.decodeFromString(body)
}

internal val utf8Order = Comparator<String> { a, b ->
    // For well-formed scalar values code point order is UTF-8 byte order.
    var i = 0
    while (i < minOf(a.length, b.length)) {
        val c = a.codePointAt(i)
        val d = b.codePointAt(i)
        if (c != d) return@Comparator c.compareTo(d)
        i += Character.charCount(c)
    }
    a.length.compareTo(b.length)
}

private fun V1Sleep.normalized() = copy(stages = stages.sortedWith(
    compareBy<V1Sleep.Stage> { it.start_ms }.thenBy { it.end_ms }.thenBy(utf8Order) { it.stage },
))

/** Normalize once on arrival, not on every screen read. */
internal fun ReplicaEvent.normalized(): JsonObject? {
    require(kind in setOf("day", "workout", "today", "sources") && id.isNotBlank())
    require(replaced_by == null || (kind == "workout" && data == null && replaced_by.isNotBlank() && replaced_by != id))
    if (data == null) return null
    if (kind != "sources") LocalDate.parse(data.getValue("date").jsonPrimitive.content)
    return when (kind) {
        "workout" -> {
            val w = Json.decodeFromJsonElement<V1Workout>(data)
            require(w.start_ms <= w.end_ms && w.active_ms >= 0 && w.sources.isNotEmpty())
            Json.encodeToJsonElement(w.copy(
                sources = w.sources.sortedWith(compareBy(utf8Order, V1Workout.Source::ecosystem)
                    .thenBy(utf8Order) { it.origin_record_id }.thenBy(utf8Order) { it.device_id }),
                sets = w.sets.sortedWith(compareBy(utf8Order, V1Workout.Set::id)),
                review_ids = w.review_ids.sortedWith(utf8Order),
                hr = w.hr.copy(ecosystems = w.hr.ecosystems.sortedWith(utf8Order)),
            ))
        }
        "day" -> {
            val d = Json.decodeFromJsonElement<V1Day>(data)
            require(d.date == id)
            Json.encodeToJsonElement(d.copy(sleep = d.sleep?.normalized(),
                workout_efforts = d.workout_efforts.sortedWith(compareBy(utf8Order, V1Day.Effort::id))))
        }
        "today" -> {
            require(id == "today")
            val t = Json.decodeFromJsonElement<V1Today>(data)
            Json.encodeToJsonElement(t.copy(sleep = t.sleep?.normalized()))
        }
        else -> {
            require(id == "all")
            Json.encodeToJsonElement(Json.decodeFromJsonElement<V1Sources>(data))
        }
    }.jsonObject
}

internal fun JsonElement.canonicalJson(): String = when (this) {
    is JsonObject -> keys.sortedWith(utf8Order).joinToString(",", "{", "}") {
        "${JsonPrimitive(it)}:${getValue(it).canonicalJson()}"
    }
    is JsonArray -> joinToString(",", "[", "]") { it.canonicalJson() }
    is JsonPrimitive -> toString()
}
