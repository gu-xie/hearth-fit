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
                    db.execSQL("""CREATE TABLE $table(
                        kind TEXT NOT NULL,id TEXT NOT NULL,revision INTEGER NOT NULL,
                        day TEXT,time_ms INTEGER,active_ms INTEGER,has_sets INTEGER,value TEXT,
                        PRIMARY KEY(kind,id)) WITHOUT ROWID""")
                }
                db.execSQL("CREATE INDEX by_day ON records(kind,day,time_ms,id,active_ms)")
                db.execSQL("CREATE INDEX by_sets ON records(kind,has_sets,day)")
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
            check(db.version == 1)
        }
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
        val digest = MessageDigest.getInstance("SHA-256").apply {
            update(Json.encodeToString(expected).encodeToByteArray())
        }.digest(body.encodeToByteArray())
        val page = decodeReplicaPage(body)
        val changes = expected.changes != null
        require(page.version == 1 && page.revision >= expected.revision)
        ZoneId.of(page.reporting_time_zone)
        require(expected.highWater == null ||
            (page.revision == expected.highWater && expected.pinnedZone == page.reporting_time_zone))
        require((page.next_cursor == null) != (page.changes_cursor == null))
        require(!(page.next_cursor ?: page.changes_cursor).isNullOrBlank())
        var last = expected.last
        val records = page.records.map { row ->
            require(row.revision > (if (changes) expected.revision else 0) && row.revision <= page.revision)
            require(changes || row.data != null)
            val order = ReplicaPosition.Order(if (changes) row.revision else 0, row.kind, row.id)
            last?.let { require(it < order) }
            last = order
            row to row.normalized()
        }
        return transaction {
            val actual = position()
            if (actual != expected) {
                check(db.query("SELECT last_page FROM position").use {
                    it.moveToFirst() && !it.isNull(0) && it.getBlob(0).contentEquals(digest)
                })
                return@transaction actual
            }
            db.compileStatement("INSERT OR REPLACE INTO draft VALUES(?,?,?,?,?,?,?,?)").use { insert ->
                for ((row, data) in records) {
                    insert.clearBindings()
                    insert.bindString(1, row.kind)
                    insert.bindString(2, row.id)
                    insert.bindLong(3, row.revision)
                    data?.get("date")?.let { insert.bindString(4, it.jsonPrimitive.content) }
                    data?.get("start_ms")?.let { insert.bindLong(5, it.jsonPrimitive.long) }
                    data?.get("active_ms")?.let { insert.bindLong(6, it.jsonPrimitive.long) }
                    data?.get("sets")?.let { insert.bindLong(7, if (it.jsonArray.isEmpty()) 0 else 1) }
                    if (data != null) insert.bindString(8, data.canonicalJson())
                    insert.executeInsert()
                    if (row.replaced_by != null) {
                        db.execSQL("INSERT INTO moves(old,new) VALUES(?,?)", arrayOf(row.id, row.replaced_by))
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
        if (!changes) {
            db.execSQL("DELETE FROM records")
            db.execSQL("DELETE FROM origins")
        } else {
            db.execSQL("DELETE FROM origins WHERE workout IN (SELECT id FROM draft WHERE kind='workout')")
            db.execSQL("DELETE FROM records WHERE (kind,id) IN (SELECT kind,id FROM draft WHERE value IS NULL)")
        }
        db.execSQL("INSERT OR REPLACE INTO records SELECT * FROM draft WHERE value IS NOT NULL")
        db.execSQL("""INSERT OR IGNORE INTO origins
            SELECT json_extract(s.value,'$.ecosystem'),json_extract(s.value,'$.origin_record_id'),d.id
            FROM draft AS d,json_each(d.value,'$.sources') AS s WHERE d.kind='workout'""")
        db.query("SELECT old,new FROM moves ORDER BY seq").use {
            while (it.moveToNext()) {
                val old = it.getString(0)
                val new = it.getString(1)
                db.execSQL("UPDATE replacements SET new=? WHERE new=?", arrayOf(new, old))
                db.execSQL("INSERT OR REPLACE INTO replacements VALUES(?,?)", arrayOf(old, new))
            }
        }
        db.execSQL("DELETE FROM replacements WHERE old IN (SELECT id FROM draft WHERE kind='workout' AND value IS NOT NULL)")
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
