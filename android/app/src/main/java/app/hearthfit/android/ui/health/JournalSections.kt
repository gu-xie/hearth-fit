package app.hearthfit.android.ui.health

import app.hearthfit.core.JournalWorkout
import app.hearthfit.core.TrainingJourney
import java.time.LocalDate
import java.time.temporal.WeekFields
import kotlinx.serialization.json.Json

// Order statistics for the virtual list. Every published workout belongs
// to one date. A row moving across midnight changes both ranks in the same
// transaction as its payload, origins and checkpoint.
internal fun CanonicalReplica.indexSections(changes: Boolean) {
    if (changes) {
        db.execSQL("DELETE FROM journal_sections WHERE day IN (SELECT day FROM changed_dates)")
    } else {
        db.execSQL("DELETE FROM journal_sections")
    }
    val filter = if (changes) "AND day IN (SELECT day FROM changed_dates)" else ""
    // Count the ordered range using only the covering index. Read JSON
    // exclusively for rows that actually contribute working sets. Walk
    // the Hearth Fit origin range once, not once per imported workout.
    db.execSQL("""INSERT INTO journal_sections
        SELECT day, count(*), sum(active_ms), 0, 0 FROM records INDEXED BY by_day
        WHERE kind='workout' $filter GROUP BY day""")
    db.execSQL("""UPDATE journal_sections SET sets=s.n FROM (
        SELECT day, sum(json_array_length(value,'$.sets')) n FROM records INDEXED BY by_sets
        WHERE kind='workout' AND has_sets=1 $filter GROUP BY day
    ) s WHERE journal_sections.day=s.day""")
    val localRows = if (changes) """
        SELECT day, count(*) n FROM records r INDEXED BY by_day
        WHERE kind='workout' $filter AND EXISTS (SELECT 1 FROM origins INDEXED BY contributed
            WHERE ecosystem='hearth_fit' AND workout=r.id) GROUP BY day"""
    else """
        SELECT day, count(DISTINCT r.id) n FROM origins o CROSS JOIN records r
        WHERE o.ecosystem='hearth_fit' AND r.kind='workout' AND r.id=o.workout GROUP BY day"""
    db.execSQL("UPDATE journal_sections SET local=s.n FROM ($localRows) s WHERE journal_sections.day=s.day")
    if (changes) db.execSQL("DELETE FROM changed_dates")
}

internal fun CanonicalReplica.changedDates() {
    db.execSQL("""INSERT OR IGNORE INTO changed_dates
        SELECT day FROM draft WHERE kind='workout' AND day IS NOT NULL
        UNION SELECT r.day FROM draft d CROSS JOIN records r
        WHERE d.kind='workout' AND r.kind=d.kind AND r.id=d.id""")
}

internal class JournalSections(
    val sections: List<TrainingJourney.Section>,
    val readDay: (LocalDate) -> List<ReplicaWorkout>,
    private val readAt: (LocalDate, Int) -> ReplicaWorkout?,
) : AbstractList<JournalWorkout>() {
    private val ends = IntArray(sections.size)
    override val size: Int
    init {
        var n = 0
        sections.forEachIndexed { i, section ->
            n = Math.addExact(n, section.size)
            ends[i] = n
        }
        size = n
    }
    // Compose compares lists on re-composition. Identity is the result of
    // a single versioned query, never walk millions of elements for equals.
    override fun equals(other: Any?) = this === other
    override fun hashCode() = System.identityHashCode(this)

    fun section(index: Int): Int {
        require(index in indices)
        val match = ends.binarySearch(index + 1)
        return if (match < 0) match.inv() else match
    }

    fun day(date: LocalDate) = JournalSections(sections.filter { it.day == date }, readDay, readAt)

    fun workout(index: Int): ReplicaWorkout? {
        val i = section(index)
        val offset = index - if (i == 0) 0 else ends[i - 1]
        return readAt(sections[i].day, offset)
    }

    fun pair(index: Int): Pair<ReplicaWorkout, JournalWorkout?>? {
        val item = workout(index) ?: return null
        val previous = if (index > 0) workout(index - 1) else null
        return item to previous?.entry()
    }

    override fun get(index: Int): JournalWorkout = checkNotNull(workout(index)).entry()

    fun journey(period: TrainingJourney.Period, today: LocalDate, fields: WeekFields) =
        TrainingJourney.ranked(this, sections, period, today, fields)
}

internal fun ReplicaWorkout.entry() = JournalWorkout.Imported(
    asHealthWorkout().copy(fromHearthFit = data.sources.any { it.ecosystem == "hearth_fit" }))

internal fun CanonicalReplica.journal(period: TrainingJourney.Period, search: String = ""): ReplicaView = transaction {
    val revision = position()
    val today = screen(ReplicaScreen.Today)
    val through = today.date
    val lower = when (period) {
        TrainingJourney.Period.month -> through.minusDays(29).toString()
        TrainingJourney.Period.year -> through.minusYears(1).plusDays(1).toString()
        TrainingJourney.Period.all -> ""
    }
    val from = if (lower.isEmpty()) Long.MIN_VALUE
        else LocalDate.parse(lower).atStartOfDay(today.zone).toInstant().toEpochMilli()
    val end = through.plusDays(1).atStartOfDay(today.zone).toInstant().toEpochMilli()
    val pending = pending(from, end).map { value ->
        val data = Json.decodeFromString<V1Workout>(value)
        val date = java.time.Instant.ofEpochMilli(data.start_ms).atZone(today.zone).toLocalDate()
        ReplicaWorkout("pending:" + data.sources.single().origin_record_id, data.copy(date = date.toString()), true)
    }.filter { it.data.date >= lower && it.data.date <= through.toString() }.groupBy { LocalDate.parse(it.data.date) }
    val ranks = mutableMapOf<LocalDate, TrainingJourney.Section>()
    db.query("""SELECT day,workouts,active_ms,sets,local FROM journal_sections
        WHERE day BETWEEN ? AND ? ORDER BY day DESC""", arrayOf(lower, through.toString())).use {
        while (it.moveToNext()) {
            val date = LocalDate.parse(it.getString(0))
            ranks[date] = TrainingJourney.Section(date, it.getInt(1), it.getLong(2), it.getInt(3), it.getInt(4))
        }
    }
    val term = search.trim()
    fun read(day: LocalDate): List<ReplicaWorkout> {
        val rows = db.query("""SELECT id,value FROM records INDEXED BY by_day
            WHERE kind='workout' AND day=? ORDER BY time_ms DESC,id""", arrayOf(day.toString())).use {
            buildList {
                while (it.moveToNext()) add(ReplicaWorkout(it.getString(0), Json.decodeFromString(it.getString(1))))
            }
        }
        return (rows + pending[day].orEmpty()).sortedByDescending { it.data.start_ms }.filter { item ->
            term.isEmpty() || item.data.title.orEmpty().contains(term, true) ||
                item.label.contains(term, true) || item.data.sets.any { it.exercise.contains(term, true) }
        }
    }
    fun replace(date: LocalDate) {
        val matches = read(date)
        if (matches.isEmpty()) ranks.remove(date)
        else ranks[date] = TrainingJourney.Section(date, matches.size, matches.sumOf { it.data.active_ms },
            matches.sumOf { it.data.sets.size }, matches.count { w -> w.data.sources.any { it.ecosystem == "hearth_fit" } })
    }
    if (term.isNotEmpty()) (ranks.keys + pending.keys).forEach(::replace)
    else pending.keys.forEach(::replace)
    val ordered = if (pending.isEmpty()) ranks.values.toList() else ranks.values.sortedByDescending { it.day }
    // A change to a transfer cursor doesn't invalidate the published
    // generation. A new publication always gets a new Compose model.
    fun current() = position().let { it.revision == revision.revision && it.zone == revision.zone }
    val index = JournalSections(ordered, { day ->
        transaction { if (current()) read(day) else emptyList() }
    }) { day, offset ->
        transaction {
            if (!current()) return@transaction null
            if (term.isNotEmpty() || day in pending) return@transaction read(day).getOrNull(offset)
            // The rank identifies the reporting date. Decode only the row
            // Compose requested, without scanning earlier dates or payloads.
            db.query("""SELECT id,value FROM records INDEXED BY by_day
                WHERE kind='workout' AND day=? ORDER BY time_ms DESC,id""", arrayOf(day.toString())).use {
                if (it.moveToPosition(offset)) ReplicaWorkout(it.getString(0), Json.decodeFromString(it.getString(1)))
                else null
            }
        }
    }
    ReplicaView(today.zone, through, emptyList(), emptyList(), journal = index)
}
