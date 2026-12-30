package app.hearthfit.core

import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import java.text.BreakIterator
import java.time.Instant
import java.util.Locale
import java.util.UUID
import kotlin.math.floor
import kotlin.math.roundToLong

/**
 * Shared JSON configuration compatible with Hearth Fit iOS (Swift Codable v1 logs).
 *
 * Swift's default JSONEncoder encodes:
 * - Date as Double seconds since Apple Reference Date (2001-01-01T00:00:00Z = Unix + 978307200s)
 * - UUID as uppercase canonical string
 * - [Double: Int] and enum-keyed dictionaries as flat alternating JSON arrays [key1, value1, key2, value2]
 *   (while also accepting standard JSON objects {"key": value} on decode).
 */
val HearthJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
    coerceInputValues = false
}

const val APPLE_REFERENCE_EPOCH_SECONDS: Double = 978_307_200.0

object InstantSerializer : KSerializer<Instant> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("HearthInstant", PrimitiveKind.DOUBLE)

    override fun serialize(encoder: Encoder, value: Instant) {
        val unixSeconds = value.epochSecond.toDouble() + value.nano.toDouble() / 1_000_000_000.0
        encoder.encodeDouble(unixSeconds - APPLE_REFERENCE_EPOCH_SECONDS)
    }

    override fun deserialize(decoder: Decoder): Instant {
        if (decoder is JsonDecoder) {
            val element = decoder.decodeJsonElement()
            if (element is JsonPrimitive) {
                if (element.isString) {
                    return Instant.parse(element.content)
                }
                val refSeconds = element.doubleOrNull
                    ?: throw IllegalArgumentException("Invalid date primitive: $element")
                return fromAppleReferenceSeconds(refSeconds)
            }
        }
        return fromAppleReferenceSeconds(decoder.decodeDouble())
    }

    fun fromAppleReferenceSeconds(refSeconds: Double): Instant {
        require(refSeconds.isFiniteDouble()) { "Non-finite date value: $refSeconds" }
        val unixSeconds = refSeconds + APPLE_REFERENCE_EPOCH_SECONDS
        val wholeSeconds = floor(unixSeconds).toLong()
        val nanos = ((unixSeconds - wholeSeconds) * 1_000_000_000.0).roundToLong()
        return Instant.ofEpochSecond(wholeSeconds, nanos)
    }

    fun toAppleReferenceSeconds(instant: Instant): Double {
        return (instant.epochSecond.toDouble() + instant.nano.toDouble() / 1_000_000_000.0) -
            APPLE_REFERENCE_EPOCH_SECONDS
    }
}

object UuidSerializer : KSerializer<UUID> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("HearthUUID", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: UUID) {
        encoder.encodeString(value.toString().uppercase())
    }

    override fun deserialize(decoder: Decoder): UUID {
        return UUID.fromString(decoder.decodeString())
    }
}

/**
 * Serializes Map<Double, Int> in Swift Codable's native alternating-array form
 * `[45.0, 2, 25.0, 1]` while also decoding JSON object form `{"45.0": 2}`.
 */
object DoubleIntMapSerializer : KSerializer<Map<Double, Int>> {
    override val descriptor: SerialDescriptor =
        ListSerializer(JsonElement.serializer()).descriptor

    override fun serialize(encoder: Encoder, value: Map<Double, Int>) {
        if (encoder is JsonEncoder) {
            val items = mutableListOf<JsonElement>()
            for ((k, v) in value.entries.sortedByDescending { it.key }) {
                items.add(JsonPrimitive(k))
                items.add(JsonPrimitive(v))
            }
            encoder.encodeJsonElement(JsonArray(items))
        } else {
            error("DoubleIntMapSerializer requires JsonEncoder")
        }
    }

    override fun deserialize(decoder: Decoder): Map<Double, Int> {
        val jsonDecoder = decoder as? JsonDecoder
            ?: error("DoubleIntMapSerializer requires JsonDecoder")
        val element = jsonDecoder.decodeJsonElement()
        return when (element) {
            is JsonArray -> {
                require(element.size % 2 == 0) { "Malformed Double:Int array" }
                val map = LinkedHashMap<Double, Int>()
                var i = 0
                while (i < element.size) {
                    val key = (element[i] as JsonPrimitive).double
                    val value = (element[i + 1] as JsonPrimitive).int
                    map[key] = value
                    i += 2
                }
                map
            }
            is JsonObject -> {
                val map = LinkedHashMap<Double, Int>()
                for ((k, v) in element) {
                    val key = k.toDoubleOrNull()
                        ?: throw IllegalArgumentException("Invalid Double key: $k")
                    val value = (v as JsonPrimitive).intOrNull
                        ?: throw IllegalArgumentException("Invalid Int value: $v")
                    map[key] = value
                }
                map
            }
            else -> throw IllegalArgumentException("Expected array or object for Double:Int map")
        }
    }
}

/**
 * Serializes Map<K, V> (where K is a Swift enum without CodingKeyRepresentable)
 * in Swift Codable's native flat alternating-array form `[key1, value1, key2, value2]`
 * while also decoding JSON object form `{"key1": value1}` for cross-format compatibility.
 */
class SwiftMapSerializer<K, V>(
    private val keySerializer: KSerializer<K>,
    private val valueSerializer: KSerializer<V>
) : KSerializer<Map<K, V>> {
    override val descriptor: SerialDescriptor =
        ListSerializer(JsonElement.serializer()).descriptor

    override fun serialize(encoder: Encoder, value: Map<K, V>) {
        val jsonEncoder = encoder as? JsonEncoder
            ?: error("SwiftMapSerializer requires JsonEncoder")
        val pairs = value.entries.map { (k, v) ->
            val keyEl = jsonEncoder.json.encodeToJsonElement(keySerializer, k)
            val valEl = jsonEncoder.json.encodeToJsonElement(valueSerializer, v)
            keyEl to valEl
        }.sortedBy { (keyEl, _) ->
            (keyEl as? JsonPrimitive)?.content ?: keyEl.toString()
        }
        val items = ArrayList<JsonElement>(pairs.size * 2)
        for ((k, v) in pairs) {
            items.add(k)
            items.add(v)
        }
        jsonEncoder.encodeJsonElement(JsonArray(items))
    }

    override fun deserialize(decoder: Decoder): Map<K, V> {
        val jsonDecoder = decoder as? JsonDecoder
            ?: error("SwiftMapSerializer requires JsonDecoder")
        val element = jsonDecoder.decodeJsonElement()
        return when (element) {
            is JsonArray -> {
                require(element.size % 2 == 0) { "Malformed Swift alternating map array" }
                val map = LinkedHashMap<K, V>(element.size / 2)
                var i = 0
                while (i < element.size) {
                    val k = jsonDecoder.json.decodeFromJsonElement(keySerializer, element[i])
                    val v = jsonDecoder.json.decodeFromJsonElement(valueSerializer, element[i + 1])
                    map[k] = v
                    i += 2
                }
                map
            }
            is JsonObject -> {
                val map = LinkedHashMap<K, V>(element.size)
                for ((rawKey, rawVal) in element) {
                    val k = jsonDecoder.json.decodeFromJsonElement(keySerializer, JsonPrimitive(rawKey))
                    val v = jsonDecoder.json.decodeFromJsonElement(valueSerializer, rawVal)
                    map[k] = v
                }
                map
            }
            else -> throw IllegalArgumentException("Expected array or object for Swift map")
        }
    }
}

fun Double.isFiniteDouble(): Boolean = !isNaN() && !isInfinite()

fun Double.formatLoadLabel(): String {
    if (!isFiniteDouble()) return "0"
    val rounded = kotlin.math.round(this * 100.0) / 100.0
    val asLong = rounded.toLong()
    if (kotlin.math.abs(rounded - asLong.toDouble()) < 1e-7) {
        return asLong.toString()
    }
    val formatted = String.format(Locale.US, "%.2f", rounded)
    return formatted.trimEnd('0').trimEnd('.')
}

/**
 * Counts Unicode extended grapheme clusters using [BreakIterator.getCharacterInstance]
 * with [Locale.ROOT], matching Swift `String.count` for supplementary-plane emoji and
 * combining sequences.
 */
fun String.graphemeCount(): Int {
    if (isEmpty()) return 0
    val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
    iterator.setText(this)
    var count = 0
    while (iterator.next() != BreakIterator.DONE) {
        count += 1
    }
    return count
}

/**
 * Returns a prefix containing at most [limit] Unicode extended grapheme clusters,
 * matching Swift `String.prefix(_:)` without splitting surrogate pairs or combining sequences.
 */
fun String.takeGraphemes(limit: Int): String {
    if (limit <= 0 || isEmpty()) return ""
    val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
    iterator.setText(this)
    var count = 0
    var endIndex = 0
    while (count < limit) {
        val next = iterator.next()
        if (next == BreakIterator.DONE) return this
        endIndex = next
        count += 1
    }
    return substring(0, endIndex)
}
