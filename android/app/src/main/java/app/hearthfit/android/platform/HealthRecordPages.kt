package app.hearthfit.android.platform

import android.database.sqlite.SQLiteDatabase
import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import app.hearthfit.android.ui.health.CachedSleep
import java.io.File
import java.io.StringWriter
import java.time.Instant
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Private no-backup storage. A row version is also the acknowledgement key. Updating a
 * record while its old version is in flight must never acknowledge the replacement. */
internal class HealthRecordPages(private val legacy: File) : AutoCloseable {
    private val json = Json { ignoreUnknownKeys = true }
    private val db: SQLiteDatabase
    init {
        legacy.parentFile?.mkdirs()
        db = SQLiteDatabase.openOrCreateDatabase(File(legacy.path + ".sqlite"), null)
        db.setForeignKeyConstraintsEnabled(true)
        try {
            transaction {
                if (db.version == 0) {
                    db.execSQL("CREATE TABLE metadata (id INTEGER PRIMARY KEY, payload TEXT NOT NULL)")
                    db.execSQL("""CREATE TABLE records (seq INTEGER PRIMARY KEY AUTOINCREMENT,
                        kind TEXT NOT NULL, id TEXT NOT NULL, start INTEGER, end INTEGER,
                        payload TEXT NOT NULL, UNIQUE(kind,id))""")
                    db.execSQL("CREATE INDEX expiry ON records(end)")
                    db.execSQL("CREATE INDEX origin ON records(id)")
                    db.execSQL("CREATE INDEX windows ON records(kind,end)")
                    db.execSQL("CREATE INDEX starts ON records(kind,start)")
                    db.execSQL("""CREATE TABLE sent (seq INTEGER REFERENCES records ON DELETE CASCADE,
                        vault TEXT NOT NULL, PRIMARY KEY(seq,vault))""")
                    if (legacy.length() > 0) migrate()
                    db.version = 1
                }
                if (db.version == 1) {
                    db.execSQL("""CREATE TABLE receipts(vault TEXT, type TEXT, counts TEXT NOT NULL,
                        PRIMARY KEY(vault,type))""")
                    db.version = 2
                }
                check(db.version == 2)
            }
            if (legacy.exists()) legacy.delete()
        } catch (error: Throwable) {
            db.close()
            throw error
        }
    }

    override fun close() = db.close()

    fun <T> transaction(block: () -> T): T {
        db.beginTransaction()
        try {
            return block().also { db.setTransactionSuccessful() }
        } finally {
            db.endTransaction()
        }
    }

    fun metadata() = db.rawQuery("SELECT payload FROM metadata WHERE id=1", null).use {
        if (it.moveToNext()) json.decodeFromString<LocalHealthConnectStoreData>(it.getString(0))
        else LocalHealthConnectStoreData()
    }

    fun metadata(value: LocalHealthConnectStoreData) =
        db.execSQL("INSERT OR REPLACE INTO metadata VALUES(1,?)", arrayOf(json.encodeToString(value)))

    fun clear() = transaction {
        db.execSQL("DELETE FROM records")
        db.execSQL("DELETE FROM metadata")
        db.execSQL("DELETE FROM receipts")
    }

    fun ingest(batch: HealthConnectVaultSyncBatch, cutoff: Long) {
        batch.rows { kind, id, start, end, payload ->
            if (kind == "tombstones") {
                db.execSQL("DELETE FROM records WHERE id=?", arrayOf(id.substringAfter(':')))
            } else {
                db.execSQL("DELETE FROM records WHERE kind='tombstones' AND id=?", arrayOf(tombstoneKey(kind, id, payload)))
            }
            put(kind, id, start, end, payload)
        }
        db.execSQL("DELETE FROM records WHERE end < ?", arrayOf(cutoff))
    }

    private fun put(kind: String, id: String, start: String?, end: String?, payload: String) {
        val first = start?.let { Instant.parse(it).toEpochMilli() }
        val last = if (start == end) first else end?.let { Instant.parse(it).toEpochMilli() }
        db.execSQL("""INSERT OR REPLACE INTO records(kind,id,start,end,payload)
            SELECT ?,?,?,?,? WHERE NOT EXISTS
            (SELECT 1 FROM records WHERE kind=? AND id=? AND payload=?)""",
            arrayOf(kind, id, first, last, payload, kind, id, payload))
    }

    private fun tombstoneKey(kind: String, id: String, payload: String): String {
        val type = when (kind) {
            "sleep" -> "sleep_session"
            "hrv" -> "hrv_rmssd"
            "rhr" -> "resting_heart_rate"
            "hr" -> "heart_rate"
            "workouts" -> "exercise_session"
            "activity" -> json.decodeFromString<RawActivitySampleDto>(payload).metricType
            "vitals" -> json.decodeFromString<RawVitalSampleDto>(payload).metric
            "body" -> json.decodeFromString<RawBodySampleDto>(payload).metric
            else -> error("Unknown Health Connect type")
        }
        return "$type:$id"
    }

    private inline fun HealthConnectVaultSyncBatch.rows(
        emit: (String, String, String?, String?, String) -> Unit,
    ) {
        rawSleepSessions.forEach { emit("sleep", it.originRecordId, it.startTimeIso, it.endTimeIso, json.encodeToString(it)) }
        rawHrvSamples.forEach { emit("hrv", it.originRecordId, it.recordedAtIso, it.recordedAtIso, json.encodeToString(it)) }
        rawRhrSamples.forEach { emit("rhr", it.originRecordId, it.recordedAtIso, it.recordedAtIso, json.encodeToString(it)) }
        rawVitalSamples.forEach { emit("vitals", it.originRecordId, it.startTimeIso, it.endTimeIso, json.encodeToString(it)) }
        rawBodySamples.forEach { emit("body", it.originRecordId, it.recordedAtIso, it.recordedAtIso, json.encodeToString(it)) }
        rawActivitySamples.forEach { emit("activity", it.originRecordId, it.startTimeIso, it.endTimeIso, json.encodeToString(it)) }
        rawHrSamples.forEach { emit("hr", it.originRecordId, it.startTimeIso, it.endTimeIso, json.encodeToString(it)) }
        rawWorkouts.forEach { emit("workouts", it.originRecordId, it.startTimeIso, it.endTimeIso, json.encodeToString(it)) }
        tombstones.forEach { emit("tombstones", "${it.recordTypeKey}:${it.originRecordId}", null, null, json.encodeToString(it)) }
    }

    class Page {
        val versions = mutableMapOf<Pair<String, String>, Long>()
        var last = 0L
        var lastTime = Long.MAX_VALUE
        val sleep = mutableMapOf<String, RawSleepSessionDto>()
        val hrv = mutableMapOf<String, RawHrvSampleDto>()
        val rhr = mutableMapOf<String, RawRhrSampleDto>()
        val vitals = mutableMapOf<String, RawVitalSampleDto>()
        val body = mutableMapOf<String, RawBodySampleDto>()
        val activity = mutableMapOf<String, RawActivitySampleDto>()
        val hr = mutableMapOf<String, RawHrSampleDto>()
        val workouts = mutableMapOf<String, RawWorkoutDto>()
        val tombstones = mutableMapOf<String, RawDeletionTombstoneDto>()

        fun batch(now: Instant) = HealthConnectVaultSyncBatch(
            capturedAtIso = now.toString(), rawSleepSessions = sleep.values.toList(),
            rawHrvSamples = hrv.values.toList(), rawRhrSamples = rhr.values.toList(),
            rawVitalSamples = vitals.values.toList(), rawBodySamples = body.values.toList(),
            rawActivitySamples = activity.values.toList(), rawHrSamples = hr.values.toList(),
            rawWorkouts = workouts.values.toList(), tombstones = tombstones.values.toList(),
        )
    }

    private fun Page.decode(kind: String, id: String, payload: String) {
        when (kind) {
            "sleep" -> sleep[id] = json.decodeFromString(payload)
            "hrv" -> hrv[id] = json.decodeFromString(payload)
            "rhr" -> rhr[id] = json.decodeFromString(payload)
            "vitals" -> vitals[id] = json.decodeFromString(payload)
            "body" -> body[id] = json.decodeFromString(payload)
            "activity" -> activity[id] = json.decodeFromString(payload)
            "hr" -> hr[id] = json.decodeFromString(payload)
            "workouts" -> workouts[id] = json.decodeFromString(payload)
            "tombstones" -> tombstones[id] = json.decodeFromString(payload)
            else -> error("Unknown Health Connect row")
        }
    }

    // Keyset pagination on the existing (kind,end,rowid) index. Never hold
    // a DB cursor or transaction across an upload. Tombstones have no end.
    fun pending(vault: String, kind: String, before: Long, seq: Long): Page {
        val page = Page()
        val boundary = if (kind == "tombstones") "seq < ?" else "(end,seq) < (?,?)"
        val args = if (kind == "tombstones") arrayOf(kind, seq.toString(), vault)
            else arrayOf(kind, before.toString(), seq.toString(), vault)
        db.rawQuery("""SELECT seq,kind,id,payload,end FROM records r WHERE kind=? AND $boundary
            AND NOT EXISTS (SELECT 1 FROM sent WHERE seq=r.seq AND vault=?)
            ORDER BY end DESC, seq DESC LIMIT 400""", args).use { cursor ->
            var bytes = 0
            while (bytes < 512 * 1024 && cursor.moveToNext()) {
                val kind = cursor.getString(1)
                val id = cursor.getString(2)
                val payload = cursor.getString(3)
                page.last = cursor.getLong(0)
                page.lastTime = cursor.getLong(4)
                page.versions[kind to id] = page.last
                page.decode(kind, id, payload)
                bytes += payload.length
            }
        }
        return page
    }

    fun receipts(vault: String, type: String): IngestCounts =
        db.rawQuery("SELECT counts FROM receipts WHERE vault=? AND type=?", arrayOf(vault, type)).use {
            if (it.moveToNext()) json.decodeFromString<IngestCounts>(it.getString(0)) else IngestCounts()
        }

    fun acknowledge(
        vault: String, page: Page, sent: HealthConnectVaultSyncBatch, type: String, receipt: IngestCounts,
    ) = transaction {
        val counts = receipts(vault, type) + receipt
        db.execSQL("INSERT OR REPLACE INTO receipts VALUES(?,?,?)", arrayOf(vault, type, json.encodeToString(counts)))
        sent.rows { kind, id, _, _, _ ->
            db.execSQL("INSERT OR IGNORE INTO sent SELECT seq,? FROM records WHERE seq=?",
                arrayOf(vault, page.versions.getValue(kind to id)))
        }
    }

    fun sleepSessions(): Map<String, RawSleepSessionDto> {
        val result = mutableMapOf<String, RawSleepSessionDto>()
        db.rawQuery("SELECT id,payload FROM records WHERE kind='sleep'", null).use { cursor ->
            while (cursor.moveToNext()) result[cursor.getString(0)] = json.decodeFromString(cursor.getString(1))
        }
        return result
    }

    fun sleepSignals(from: Long, until: Long, permitted: Set<String>, consume: (LocalHealthConnectStoreData) -> Unit) {
        for (kind in listOf("hr", "hrv", "vitals")) {
            if (kind == "hr" && "heart_rate" !in permitted || kind == "hrv" && "hrv_rmssd" !in permitted) continue
            db.rawQuery("SELECT id,payload FROM records WHERE kind=? AND end>=? AND start<?",
                arrayOf(kind, from.toString(), until.toString())).use { cursor ->
                while (!cursor.isAfterLast) {
                    val page = Page()
                    var bytes = 0
                    while (bytes < 256 * 1024 && cursor.moveToNext()) {
                        val payload = cursor.getString(1)
                        page.decode(kind, cursor.getString(0), payload)
                        bytes += payload.length
                    }
                    // Baselines and deltas can straddle both a page and the sleep window.
                    if ("skin_temperature" in permitted) {
                        val missing = page.vitals.values.asSequence()
                            .filter { it.metric == "skin_temperature" && it.valueKind == "delta" }
                            .map { it.originRecordId.substringBefore(":delta:") + ":baseline" }
                            .filterNot(page.vitals::containsKey).toSet()
                        for (id in missing) {
                            db.rawQuery("SELECT payload FROM records WHERE kind='vitals' AND id=?", arrayOf(id)).use {
                                if (it.moveToNext()) page.decode(kind, id, it.getString(0))
                            }
                        }
                    }
                    consume(LocalHealthConnectStoreData(hr = page.hr, hrv = page.hrv,
                        vitals = page.vitals.filterValues { it.metric in permitted }))
                }
            }
        }
    }

    /** Fold dense series through a cursor. Do not create a DTO map for a whole day. */
    fun dailySignals(from: Long, until: Long, consume: (String, String, Boolean, Double) -> Unit) {
        for (kind in listOf("hrv", "rhr", "activity")) {
            val column = if (kind == "activity") "start" else "end"
            db.rawQuery("SELECT payload FROM records WHERE kind=? AND $column>=? AND $column<?",
                arrayOf(kind, from.toString(), until.toString())).use { cursor ->
                while (cursor.moveToNext()) {
                    val encoded = cursor.getString(0)
                    when (kind) {
                        "hrv" -> json.decodeFromString<RawHrvSampleDto>(encoded).let {
                            consume(kind, it.deviceId.ifBlank { it.originatingApp }, it.deviceKind == "watch", it.value ?: 0.0)
                        }
                        "rhr" -> json.decodeFromString<RawRhrSampleDto>(encoded).let {
                            consume(kind, it.deviceId.ifBlank { it.originatingApp }, it.deviceKind == "watch", it.value?.toDouble() ?: 0.0)
                        }
                        else -> json.decodeFromString<RawActivitySampleDto>(encoded).let {
                            if (it.metricType == "steps") consume(kind, "", false, it.value ?: 0.0)
                        }
                    }
                }
            }
        }
    }

    // Read one v1 row at a time, including per-vault acknowledgements. The source is
    // removed only after the SQLite transaction and version marker commit together.
    private fun migrate() {
        db.execSQL("CREATE TEMP TABLE progress(kind TEXT, id TEXT, vault TEXT)")
        var data = LocalHealthConnectStoreData()
        JsonReader(legacy.bufferedReader()).use { reader ->
            reader.beginObject()
            while (reader.hasNext()) {
                when (val kind = reader.nextName()) {
                    "schema_version" -> check(reader.nextInt() == 1)
                    "consent" -> data = data.copy(consent = json.decodeFromString(reader.row()))
                    "cachedSleep" -> data = data.copy(cachedSleep = json.decodeFromString<CachedSleep?>(reader.row()))
                    "vault_progress" -> {
                        reader.beginObject()
                        while (reader.hasNext()) {
                            val vault = reader.nextName()
                            reader.beginObject()
                            while (reader.hasNext()) {
                                val key = reader.nextName().removePrefix("uploaded_").removeSuffix("_ids")
                                val bucket = when (key) {
                                    "tombstone_keys" -> "tombstones"
                                    "workout" -> "workouts"
                                    "vital" -> "vitals"
                                    else -> key
                                }
                                reader.beginArray()
                                while (reader.hasNext()) {
                                    db.execSQL("INSERT INTO progress VALUES(?,?,?)", arrayOf(bucket, reader.nextString(), vault))
                                }
                                reader.endArray()
                            }
                            reader.endObject()
                        }
                        reader.endObject()
                    }
                    "sleep", "hrv", "rhr", "hr", "vitals", "activity", "workouts", "body", "tombstones" -> {
                        reader.beginObject()
                        while (reader.hasNext()) {
                            val page = Page()
                            page.decode(kind, reader.nextName(), reader.row())
                            page.batch(Instant.EPOCH).rows(::put)
                        }
                        reader.endObject()
                    }
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
        }
        metadata(data)
        db.execSQL("INSERT OR IGNORE INTO sent SELECT seq,vault FROM progress JOIN records USING(kind,id)")
        db.execSQL("DROP TABLE progress")
    }

    private fun JsonReader.row(): String {
        if (peek() == JsonToken.NULL) {
            nextNull()
            return "null"
        }
        val buffer = StringWriter()
        JsonWriter(buffer).use { writer ->
            fun copy() {
                when (peek()) {
                    JsonToken.BEGIN_ARRAY -> {
                        beginArray()
                        writer.beginArray()
                        while (hasNext()) copy()
                        writer.endArray()
                        endArray()
                    }
                    JsonToken.BEGIN_OBJECT -> {
                        beginObject()
                        writer.beginObject()
                        while (hasNext()) {
                            writer.name(nextName())
                            copy()
                        }
                        writer.endObject()
                        endObject()
                    }
                    JsonToken.STRING -> writer.value(nextString())
                    JsonToken.NUMBER -> writer.value(nextString().toBigDecimal())
                    JsonToken.BOOLEAN -> writer.value(nextBoolean())
                    JsonToken.NULL -> { nextNull(); writer.nullValue() }
                    else -> error("Malformed legacy store")
                }
            }
            copy()
        }
        return buffer.toString()
    }
}
