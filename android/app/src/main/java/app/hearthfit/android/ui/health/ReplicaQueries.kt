package app.hearthfit.android.ui.health

import app.hearthfit.core.TrainingJourney
import java.security.MessageDigest
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive

internal enum class ReplicaScreen {
    Snapshot, Today, Week, Journal30, Journal12, JournalAll, Health, Muscles;

    companion object {
        fun journal(period: TrainingJourney.Period) = when (period) {
            TrainingJourney.Period.month -> Journal30
            TrainingJourney.Period.year -> Journal12
            TrainingJourney.Period.all -> JournalAll
        }
    }
}

internal data class ReplicaItem(val kind: String, val id: String, val data: String)
internal data class JournalTotals(val count: Int, val dates: Int, val activeMs: Long)
internal data class ReplicaWorkout(val id: String, val data: V1Workout, val pending: Boolean = false)

internal class ReplicaView(
    val zone: ZoneId,
    val date: LocalDate,
    val rows: List<ReplicaItem>,
    val pending: List<ReplicaWorkout>,
    val totals: JournalTotals? = null,
    val journal: JournalSections? = null,
) {
    val workouts by lazy {
        (rows.filter { it.kind == "workout" }.map { ReplicaWorkout(it.id, Json.decodeFromString(it.data)) } +
            pending).sortedByDescending { it.data.start_ms }
    }
    val days by lazy {
        rows.filter { it.kind == "day" }.associate { LocalDate.parse(it.id) to Json.decodeFromString<V1Day>(it.data) }
    }
    val today by lazy { rows.find { it.kind == "today" }?.let { Json.decodeFromString<V1Today>(it.data) } }
    val counts by lazy {
        rows.find { it.kind == "sources" }?.let { Json.decodeFromString<V1Sources>(it.data).source_counts }.orEmpty()
    }

    /** Stream normalized rows in SQLite BINARY order. Pending additions are deliberately separate. */
    fun sha256(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        fun append(part: String) = digest.update(part.encodeToByteArray())
        append("""{"records":[""")
        rows.forEachIndexed { index, row ->
            if (index != 0) append(",")
            append("""{"data":${row.data},"id":${JsonPrimitive(row.id)},"kind":${JsonPrimitive(row.kind)}}""")
        }
        append("""],"reporting_time_zone":${JsonPrimitive(zone.id)},"version":1}""")
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

internal fun CanonicalReplica.screen(
    screen: ReplicaScreen,
    through: LocalDate? = null,
    fallbackDate: LocalDate = LocalDate.now(),
    partition: LocalDate? = null,
    singletons: Boolean = false,
): ReplicaView = transaction {
    val zone = position().zone?.let(ZoneId::of) ?: ZoneId.systemDefault()
    val date = through ?: db.query("SELECT day FROM records WHERE kind='today' AND id='today'").use {
        if (it.moveToFirst()) LocalDate.parse(it.getString(0)) else fallbackDate
    }
    val start = when (screen) {
        ReplicaScreen.Journal30 -> date.minusDays(29)
        ReplicaScreen.Journal12 -> date.minusYears(1).plusDays(1)
        ReplicaScreen.Week -> date.minusDays(6)
        else -> null
    }
    val journal = screen in listOf(ReplicaScreen.Journal30, ReplicaScreen.Journal12, ReplicaScreen.JournalAll)
    val selection = when (screen) {
        ReplicaScreen.Snapshot -> "1"
        ReplicaScreen.Today -> "kind IN ('today','sources')"
        ReplicaScreen.Week -> "kind IN ('workout','day') AND day BETWEEN ? AND ?"
        ReplicaScreen.Health -> "kind IN ('day','sources')"
        ReplicaScreen.Muscles -> "kind='workout' AND has_sets=1"
        ReplicaScreen.JournalAll -> "kind='workout' AND day<=?"
        else -> "kind='workout' AND day BETWEEN ? AND ?"
    }
    require(!singletons || partition == null)
    val where = when {
        singletons -> "($selection) AND day IS NULL"
        partition != null -> "($selection) AND day=?"
        else -> selection
    }
    val bounds = when {
        start != null -> arrayOf(start.toString(), date.toString())
        journal -> arrayOf(date.toString())
        else -> emptyArray()
    }
    val args = if (partition == null) bounds else bounds + partition.toString()
    // ORDER BY the primary key can otherwise turn a seven-day query into
    // a walk of every workout payload. Sort only the matching date range.
    val index = when {
        start != null || partition != null || singletons -> "INDEXED BY by_day"
        screen == ReplicaScreen.Muscles -> "INDEXED BY by_sets"
        else -> ""
    }
    val rows = db.query("SELECT kind,id,value FROM records $index WHERE $where ORDER BY kind,id", args).use {
        buildList { while (it.moveToNext()) add(ReplicaItem(it.getString(0), it.getString(1), it.getString(2))) }
    }
    val totals = if (!journal) null else db.query(
        "SELECT count(*),count(DISTINCT day),coalesce(sum(active_ms),0) FROM records WHERE $where", args,
    ).use {
        check(it.moveToFirst())
        JournalTotals(it.getInt(0), it.getInt(1), it.getLong(2))
    }
    val pending = if (journal || screen == ReplicaScreen.Week || screen == ReplicaScreen.Muscles || screen == ReplicaScreen.Snapshot) {
        val values = if (journal || screen == ReplicaScreen.Week) {
            pending(start?.atStartOfDay(zone)?.toInstant()?.toEpochMilli() ?: Long.MIN_VALUE,
                date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
        } else pending()
        values.mapNotNull { value ->
            val w = Json.decodeFromString<V1Workout>(value)
            val local = java.time.Instant.ofEpochMilli(w.start_ms).atZone(zone).toLocalDate()
            if (screen == ReplicaScreen.Muscles && w.sets.isEmpty() ||
                screen != ReplicaScreen.Muscles && (local > date || (start != null && local < start))) null
            else ReplicaWorkout("pending:${w.sources.single().origin_record_id}", w.copy(date = local.toString()), true)
        }
    } else emptyList()
    ReplicaView(zone, date, rows, pending, totals)
}

internal fun CanonicalReplica.detail(id: String): ReplicaWorkout? = transaction {
    val key = resolve(id)
    db.query("SELECT value FROM records WHERE kind='workout' AND id=?", arrayOf(key)).use {
        if (it.moveToFirst()) ReplicaWorkout(key, Json.decodeFromString(it.getString(0))) else null
    }
}
