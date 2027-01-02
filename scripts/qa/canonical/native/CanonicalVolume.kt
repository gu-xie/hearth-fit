package app.hearthfit.android.ui.health

import app.hearthfit.core.TrainingJourney
import java.io.File
import java.time.LocalDate
import java.time.temporal.WeekFields
import java.util.zip.GZIPOutputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive

/** Export the complete outer join in binary key order. Reporting days are
 * natural partitions of this synthetic data. The receiver verifies global
 * order, every row, every screen and the sum of all daily Journal totals. */
internal fun CanonicalReplica.exportVolume(files: File) {
    val head = position()
    val home = screen(ReplicaScreen.Today)
    val today = home.date
    check(head.zone == home.zone.id && head.revision == 242L)
    val periods = listOf("journal_30d" to TrainingJourney.Period.month,
        "journal_12m" to TrainingJourney.Period.year, "journal_all" to TrainingJourney.Period.all)
    val indexes = periods.associate { (name, period) -> name to checkNotNull(journal(period).journal) }
    val dates = indexes.mapValues { it.value.sections.associateBy { section -> section.day }.toMutableMap() }
    val totals = periods.associate { (name, period) ->
        val summary = indexes.getValue(name).journey(period, today, WeekFields.ISO)
        name to longArrayOf(summary.entries.size.toLong(), summary.days.toLong(),
            kotlin.math.round(summary.elapsed * 1000).toLong())
    }
    fun sink(role: String) = GZIPOutputStream(File(files, "$role.body.gz").outputStream().buffered()).bufferedWriter()
    sink("android_store").use { store ->
        sink("android_model").use { model ->
            fun emit(row: ReplicaItem, screens: List<String>) {
                val record = """{"data":${row.data},"id":${JsonPrimitive(row.id)},"kind":"${row.kind}"}"""
                store.append("""{"record":""").append(record).append("}\n")
                model.append("""{"record":""").append(record).append(""","screens":{""")
                screens.forEachIndexed { i, name ->
                    if (i > 0) model.append(',')
                    model.append('"').append(name).append("\":").append(record)
                }
                model.append("}}\n")
            }
            fun persisted(kind: String, day: String? = null): List<ReplicaItem> {
                val sql = if (day == null) "SELECT id,value FROM records WHERE kind=? ORDER BY id"
                    else "SELECT id,value FROM records INDEXED BY by_day WHERE kind=? AND day=? ORDER BY id"
                val args = if (day == null) arrayOf(kind) else arrayOf(kind, day)
                return db.query(sql, args).use { c ->
                    buildList { while (c.moveToNext()) add(ReplicaItem(kind,c.getString(0),c.getString(1))) }
                }
            }
            val days = db.query("SELECT DISTINCT day FROM records INDEXED BY by_day WHERE kind='day' ORDER BY day").use {
                buildList { while (it.moveToNext()) add(it.getString(0)) }
            }
            val week = screen(ReplicaScreen.Week).rows.associateBy { it.kind to it.id }.toMutableMap()
            val muscle = screen(ReplicaScreen.Muscles).rows.associateBy { it.id }.toMutableMap()
            val current = home.rows.associateBy { it.kind }.toMutableMap()
            for (day in days) {
                val row = persisted("day", day).single()
                val health = screen(ReplicaScreen.Health, partition = LocalDate.parse(day))
                check(health.rows.single() == row)
                val selected = mutableListOf("health")
                week.remove(row.kind to row.id)?.let { check(it == row); selected.add("week") }
                emit(row, selected)
            }
            for (kind in listOf("sources", "today")) {
                val row = persisted(kind).single()
                check(current.remove(kind) == row)
                val selected = mutableListOf("today")
                if (kind == "sources") {
                    check(screen(ReplicaScreen.Health, singletons = true).rows.single() == row)
                    selected.add("health")
                }
                emit(row, selected)
            }
            for (day in days) {
                val rows = persisted("workout", day)
                val selected = rows.associate { it.id to mutableListOf<String>() }
                val date = LocalDate.parse(day)
                val raw = rows.associateBy { it.id }
                for ((name, index) in indexes) {
                    val section = dates.getValue(name).remove(date) ?: continue
                    val displayed = index.readDay(date)
                    check(displayed.size == section.size && displayed.sumOf { it.data.active_ms } == section.activeMs)
                    check(displayed.sumOf { it.data.sets.size } == section.sets)
                    check(displayed.count { it.entry().workout.fromHearthFit } == section.locals)
                    check(displayed.zipWithNext().all { (a,b) -> a.data.start_ms >= b.data.start_ms })
                    for (workout in displayed) {
                        check(workout.data == Json.decodeFromString<V1Workout>(raw.getValue(workout.id).data))
                        val names = selected.getValue(workout.id)
                        check(name !in names)
                        names.add(name)
                    }
                }
                for (row in rows) {
                    val names = selected.getValue(row.id)
                    week.remove(row.kind to row.id)?.let { check(it == row); names.add("week") }
                    muscle.remove(row.id)?.let { check(it == row); names.add("muscles") }
                    val detail = checkNotNull(detail(row.id))
                    check(detail.id == row.id && detail.data == Json.decodeFromString<V1Workout>(row.data))
                    names.add("workout_details")
                    emit(row, names)
                }
            }
            check(dates.values.all { it.isEmpty() })
            check(week.isEmpty() && muscle.isEmpty() && current.isEmpty() && position() == head)
        }
    }
    val sums = totals.entries.joinToString(",") { (name, sum) ->
        """"$name":{"workouts":${sum[0]},"active_days":${sum[1]},"active_ms":${sum[2]}}"""
    }
    File(files, "volume.json").writeText(
        """{"version":1,"revision":${head.revision},"reporting_date":"$today","reporting_time_zone":${JsonPrimitive(head.zone)},"totals":{$sums}}""")
}
