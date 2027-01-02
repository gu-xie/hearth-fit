package app.hearthfit.android.ui.health

import androidx.sqlite.db.SupportSQLiteDatabase
import java.security.MessageDigest
import java.time.ZoneId
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

@Serializable
internal data class ReplicaPosition(
    val revision: Long = 0,
    val zone: String? = null,
    val publishedMs: Long? = null,
    val changes: String? = null,
    val next: String? = null,
    val highWater: Long? = null,
    val pinnedZone: String? = null,
    val last: Order? = null,
) {
    val cursor get() = next ?: changes
    val operation get() = if (changes == null) "snapshot" else "changes"

    @Serializable
    data class Order(val revision: Long, val kind: String, val id: String) : Comparable<Order> {
        override fun compareTo(other: Order) = revision.compareTo(other.revision).takeIf { it != 0 }
            ?: utf8Order.compare(kind, other.kind).takeIf { it != 0 } ?: utf8Order.compare(id, other.id)
    }
}

private object CanonicalWire {
    init { System.loadLibrary("canonicalwire") }
    external fun scan(bytes: ByteArray): LongArray?
}

private data class Mutation(
    val kind: String, val id: String, val revision: Long,
    val date: String?, val start: Long?, val active: Long?, val hasSets: Long?,
    val value: String?, val replacement: String?,
)

private fun ReplicaEvent.mutation(): Mutation {
    val normalized = normalized()
    return Mutation(kind, id, revision, normalized?.get("date")?.jsonPrimitive?.content,
        normalized?.get("start_ms")?.jsonPrimitive?.long,
        normalized?.get("active_ms")?.jsonPrimitive?.long,
        normalized?.get("sets")?.let { if (it.jsonArray.isEmpty()) 0L else 1L },
        normalized?.canonicalJson(), replaced_by)
}

// One JNI call per page. Spans are valid only for the exact bytes scanned.
// Escaped strings, changes with tombstones and noncanonical pages use the
// ordinary strict decoder and the same transaction and ordering checks.
private fun mutations(body: String, bytes: ByteArray): Pair<ReplicaPage, List<Mutation>> {
    // Host JVM tests run without the APK native libraries.
    val spans = if (System.getProperty("java.vm.name") == "Dalvik") CanonicalWire.scan(bytes) else null
    if (spans == null || body.length != bytes.size) {
        val page = decodeReplicaPage(body)
        return page to page.records.map { it.mutation() }
    }
    fun text(index: Int) = body.substring(spans[index].toInt(), spans[index + 1].toInt())
    fun optional(index: Int) = if (spans[index] == spans[index + 1]) null else text(index)
    val page = ReplicaPage(1, spans[0], text(1), emptyList(), optional(3), optional(5))
    val rows = ArrayList<Mutation>((spans.size - 7) / 12)
    for (offset in 7 until spans.size step 12) {
        val kind = text(offset)
        val workout = kind == "workout"
        rows.add(Mutation(kind, text(offset + 2), spans[offset + 8], optional(offset + 4),
            if (workout) spans[offset + 9] else null, if (workout) spans[offset + 10] else null,
            if (workout) spans[offset + 11] else null, text(offset + 6), null))
    }
    return page to rows
}

/** Draft contains only this transfer's writes. Changes never copy the previous
 * generation. The last page publishes all upserts, deletes and metadata together.
 */
internal class CanonicalReplica(internal val db: SupportSQLiteDatabase) {
    init {
        transaction {
            if (db.version == 0) {
                db.execSQL("CREATE TABLE position(state TEXT NOT NULL, last_page BLOB)")
                db.execSQL("INSERT INTO position(state) VALUES('{}')")
                db.execSQL("CREATE TABLE cursors(token TEXT PRIMARY KEY) WITHOUT ROWID")
                for (table in listOf("records", "draft")) {
                    createRows(table)
                }
                createIndexes()
                db.execSQL("CREATE TABLE moves(seq INTEGER PRIMARY KEY, old TEXT NOT NULL,new TEXT NOT NULL)")
                db.execSQL("CREATE TABLE replacements(old TEXT PRIMARY KEY,new TEXT NOT NULL) WITHOUT ROWID")
                db.execSQL("CREATE INDEX redirects ON replacements(new)")
                db.execSQL("""CREATE TABLE origins(ecosystem TEXT,origin_id TEXT,workout TEXT,
                    PRIMARY KEY(ecosystem,origin_id,workout)) WITHOUT ROWID""")
                db.execSQL("CREATE INDEX contributed ON origins(workout)")
                db.execSQL("""CREATE TABLE outbox(
                    ecosystem TEXT,origin_id TEXT,time_ms INTEGER NOT NULL,value TEXT NOT NULL,
                    PRIMARY KEY(ecosystem,origin_id)) WITHOUT ROWID""")
                db.execSQL("CREATE INDEX pending_time ON outbox(time_ms)")
                db.version = 1
            }
            if (db.version == 1) {
                db.execSQL("""CREATE TABLE journal_sections(day TEXT PRIMARY KEY, workouts INTEGER NOT NULL,
                    active_ms INTEGER NOT NULL, sets INTEGER NOT NULL, local INTEGER NOT NULL) WITHOUT ROWID""")
                db.execSQL("CREATE TABLE changed_dates(day TEXT PRIMARY KEY) WITHOUT ROWID")
                indexSections(false)
                db.version = 2
            }
            check(db.version == 2)
        }
    }

    private fun createRows(table: String) {
        db.execSQL("""CREATE TABLE $table(
            kind TEXT NOT NULL,id TEXT NOT NULL,revision INTEGER NOT NULL,
            day TEXT,time_ms INTEGER,active_ms INTEGER,has_sets INTEGER,value TEXT,
            PRIMARY KEY(kind,id)) WITHOUT ROWID""")
    }

    private fun createIndexes() {
        db.execSQL("CREATE INDEX by_day ON records(kind,day,time_ms,id,active_ms)")
        db.execSQL("CREATE INDEX by_sets ON records(kind,has_sets,day)")
    }

    internal inline fun <T> transaction(block: () -> T): T {
        db.beginTransaction()
        try {
            val result = block()
            db.setTransactionSuccessful()
            return result
        } finally {
            db.endTransaction()
        }
    }

    fun position(): ReplicaPosition = db.query("SELECT state FROM position").use {
        check(it.moveToFirst())
        Json.decodeFromString(it.getString(0))
    }

    /** An identical replay is harmless. Never let an old response advance a newer cursor. */
    fun applyPage(expected: ReplicaPosition, body: String): ReplicaPosition {
        // ART's reporting CharsetEncoder builds an intermediate UTF-16
        // buffer for every page. The platform UTF-8 encoder substitutes '?'
        // for lone surrogates. Check such pages with the strict encoder.
        val bytes = body.encodeToByteArray()
        if (bytes.indexOf(63.toByte()) >= 0) body.encodeToByteArray(throwOnInvalidSequence = true)
        val digest = MessageDigest.getInstance("SHA-256").apply {
            update(Json.encodeToString(expected).encodeToByteArray())
        }.digest(bytes)
        val (page, records) = mutations(body, bytes)
        val changes = expected.changes != null
        require(page.version == 1 && page.revision >= expected.revision)
        ZoneId.of(page.reporting_time_zone)
        require(expected.highWater == null ||
            (page.revision == expected.highWater && expected.pinnedZone == page.reporting_time_zone))
        require((page.next_cursor == null) != (page.changes_cursor == null))
        require(!(page.next_cursor ?: page.changes_cursor).isNullOrBlank())
        var last = expected.last
        for (row in records) {
            require(row.revision > (if (changes) expected.revision else 0) && row.revision <= page.revision)
            require(changes || row.value != null)
            val order = ReplicaPosition.Order(if (changes) row.revision else 0, row.kind, row.id)
            last?.let { require(it < order) }
            last = order
        }
        return transaction {
            val actual = position()
            if (actual != expected) {
                check(db.query("SELECT last_page FROM position").use {
                    it.moveToFirst() && !it.isNull(0) && it.getBlob(0).contentEquals(digest)
                })
                return@transaction actual
            }
            if (changes && expected.next == null && records.isEmpty() &&
                page.revision == expected.revision && page.reporting_time_zone == expected.zone &&
                page.changes_cursor == expected.changes) {
                return@transaction actual
            }
            db.compileStatement("INSERT OR REPLACE INTO draft VALUES(?,?,?,?,?,?,?,?)").use { insert ->
                for (row in records) {
                    insert.clearBindings()
                    insert.bindString(1, row.kind)
                    insert.bindString(2, row.id)
                    insert.bindLong(3, row.revision)
                    row.date?.let { insert.bindString(4, it) }
                    row.start?.let { insert.bindLong(5, it) }
                    row.active?.let { insert.bindLong(6, it) }
                    row.hasSets?.let { insert.bindLong(7, it) }
                    row.value?.let { insert.bindString(8, it) }
                    insert.executeInsert()
                    if (row.replacement != null) {
                        db.execSQL("INSERT INTO moves(old,new) VALUES(?,?)", arrayOf(row.id, row.replacement))
                    }
                }
            }
            val after = if (page.next_cursor != null) {
                require(page.next_cursor != expected.cursor && page.next_cursor != expected.changes)
                db.execSQL("INSERT INTO cursors VALUES(?)", arrayOf(page.next_cursor))
                expected.copy(next = page.next_cursor, highWater = page.revision,
                    pinnedZone = page.reporting_time_zone, last = last)
            } else {
                publish(changes)
                ReplicaPosition(page.revision, page.reporting_time_zone, System.currentTimeMillis(), page.changes_cursor)
            }
            db.execSQL("UPDATE position SET state=?,last_page=?", arrayOf(Json.encodeToString(after), digest))
            after
        }
    }

    private fun publish(changes: Boolean) {
        // Reuse the durable draft B-tree on snapshots. The schema change
        // rolls back together with the rows, indexes and checkpoint.
        if (!changes) {
            db.execSQL("DROP TABLE records")
            db.execSQL("ALTER TABLE draft RENAME TO records")
            createRows("draft")
            createIndexes()
            db.execSQL("DELETE FROM origins")
        } else {
            changedDates()
            db.execSQL("DELETE FROM origins WHERE workout IN (SELECT id FROM draft WHERE kind='workout')")
            db.execSQL("DELETE FROM records WHERE (kind,id) IN (SELECT kind,id FROM draft WHERE value IS NULL)")
            db.execSQL("INSERT OR REPLACE INTO records SELECT * FROM draft WHERE value IS NOT NULL")
        }
        val source = if (changes) "draft" else "records"
        db.execSQL("""INSERT OR IGNORE INTO origins
            SELECT json_extract(s.value,'$.ecosystem'),json_extract(s.value,'$.origin_record_id'),d.id
            FROM $source AS d,json_each(d.value,'$.sources') AS s WHERE d.kind='workout'""")
        indexSections(changes)
        db.query("SELECT old,new FROM moves ORDER BY seq").use {
            while (it.moveToNext()) {
                val old = it.getString(0)
                val new = it.getString(1)
                db.execSQL("UPDATE replacements SET new=? WHERE new=?", arrayOf(new, old))
                db.execSQL("INSERT OR REPLACE INTO replacements VALUES(?,?)", arrayOf(old, new))
            }
        }
        db.execSQL("DELETE FROM replacements WHERE old IN (SELECT id FROM $source WHERE kind='workout' AND value IS NOT NULL)")
        require(db.query("SELECT count(*) FROM records WHERE kind IN ('today','sources')").use {
            it.moveToFirst() && it.getInt(0) == 2
        })
        reconcile()
        clearDraft()
    }

    fun resolve(id: String): String = db.query("SELECT new FROM replacements WHERE old=?", arrayOf(id)).use {
        if (it.moveToFirst()) it.getString(0) else id
    }

    private fun clearDraft() {
        db.execSQL("DELETE FROM draft")
        db.execSQL("DELETE FROM moves")
        db.execSQL("DELETE FROM cursors")
    }

    fun resetTransfer(expected: ReplicaPosition, expired: Boolean) = transaction {
        check(position() == expected)
        clearDraft()
        val reset = ReplicaPosition(expected.revision, expected.zone, expected.publishedMs,
            if (expired) null else expected.changes)
        db.execSQL("UPDATE position SET state=?,last_page=NULL", arrayOf(Json.encodeToString(reset)))
    }

    fun enqueue(ecosystem: String, origin: String, time: Long, payload: String) {
        db.execSQL("""INSERT OR REPLACE INTO outbox SELECT ?,?,?,?
            WHERE NOT EXISTS(SELECT 1 FROM origins WHERE ecosystem=? AND origin_id=?)""",
            arrayOf(ecosystem, origin, time, payload, ecosystem, origin))
    }

    private fun reconcile() {
        db.execSQL("""DELETE FROM outbox WHERE EXISTS (SELECT 1 FROM origins
            WHERE ecosystem=outbox.ecosystem AND origin_id=outbox.origin_id)""")
    }

    fun pending(from: Long = Long.MIN_VALUE, until: Long = Long.MAX_VALUE): List<String> = db.query(
        "SELECT value FROM outbox WHERE time_ms>=? AND time_ms<? ORDER BY time_ms DESC", arrayOf(from, until),
    ).use {
        buildList { while (it.moveToNext()) add(it.getString(0)) }
    }
}
