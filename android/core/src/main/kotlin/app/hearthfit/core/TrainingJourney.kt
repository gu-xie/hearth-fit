package app.hearthfit.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.time.temporal.WeekFields
import java.util.Locale
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

sealed class JournalWorkout {
    data class Local(val session: TrainingSession) : JournalWorkout()
    data class Imported(val workout: HealthWorkout) : JournalWorkout()

    val id: String
        get() = when (this) {
            is Local -> "local." + session.id.toString().uppercase()
            is Imported -> "health." + workout.id.toString().uppercase()
        }

    val start: Instant
        get() = when (this) {
            is Local -> session.startedAt
            is Imported -> workout.startedAt
        }

    val elapsed: Double
        get() = when (this) {
            is Local -> session.elapsed
            is Imported -> workout.duration
        }

    fun matches(term: String): Boolean {
        if (term.isEmpty()) return true
        return when (this) {
            is Local -> session.review?.matches(term) == true ||
                session.plan.split.rawValue.contains(term, ignoreCase = true) ||
                session.plan.gym.name.contains(term, ignoreCase = true) ||
                session.completed.any {
                    it.exercise.title.contains(term, ignoreCase = true) ||
                        it.exercise.muscle.rawValue.contains(term, ignoreCase = true)
                }

            is Imported -> workout.review?.matches(term) == true ||
                workout.title.contains(term, ignoreCase = true) ||
                workout.source.contains(term, ignoreCase = true) ||
                "Apple Health".contains(term, ignoreCase = true)
        }
    }
}

val TrainingSession.elapsed: Double
    get() = max(0.0, (finishedAt ?: startedAt).secondsSince(startedAt))

data class TrainingJourney(
    val linked: Map<UUID, HealthWorkout>,
    val entries: List<JournalWorkout>,
    val buckets: List<Bucket>,
    val unit: BucketUnit,
    val elapsed: Double,
    val workingSets: Int,
    val days: Int,
    val localCount: Int,
    val importedCount: Int
) {
    enum class Period(val rawValue: String) {
        month("30 days"),
        year("12 months"),
        all("All time")
    }

    enum class BucketUnit {
        day,
        weekOfYear,
        month,
        year
    }

    data class Bucket(
        val id: LocalDate,
        val local: Int = 0,
        val imported: Int = 0
    ) {
        val total: Int
            get() = local + imported
    }

    data class Section(val day: LocalDate, val size: Int, val activeMs: Long, val sets: Int, val locals: Int)

    companion object {
        private fun buckets(period: Period, today: LocalDate, oldestDay: LocalDate,
                            weekFields: WeekFields, canonical: Boolean): Pair<BucketUnit, MutableList<Bucket>> {
            val component: BucketUnit
            val length: Int
            when (period) {
                Period.month -> {
                    component = BucketUnit.day
                    length = 30
                }
                Period.year -> {
                    component = BucketUnit.month
                    length = if (canonical && today.minusYears(1).plusDays(1).dayOfMonth != 1) 13 else 12
                }
                Period.all -> {
                    val monthStart = oldestDay.withDayOfMonth(1)
                    val months = ChronoUnit.MONTHS.between(monthStart, today).toInt()
                    val daySpan = ChronoUnit.DAYS.between(oldestDay, today).toInt()
                    component = when {
                        daySpan < 21 -> BucketUnit.day
                        months < 4 -> BucketUnit.weekOfYear
                        months >= 24 -> BucketUnit.year
                        else -> BucketUnit.month
                    }
                    val firstDate = bucketStart(oldestDay, component, weekFields)
                    val count = bucketDiff(firstDate, today, component)
                    length = min(100, max(if (component == BucketUnit.day) 14 else 6, count + 1))
                }
            }

            val end = bucketStart(today, component, weekFields)
            val bins = ((length - 1) downTo 0)
                .map { offset -> Bucket(id = bucketAdd(end, component, -offset.toLong())) }
                .toMutableList()
            return component to bins
        }

        /** The same chart and totals for a ranked list, without reading all workout payloads. */
        fun ranked(entries: List<JournalWorkout>, sections: List<Section>, period: Period,
                   today: LocalDate, weekFields: WeekFields): TrainingJourney {
            val (unit, bins) = buckets(period, today, sections.lastOrNull()?.day ?: today, weekFields, true)
            val first = bins.first().id
            var local = 0
            var sets = 0
            var duration = 0L
            for (section in sections) {
                local += section.locals
                sets += section.sets
                duration += section.activeMs
                val bucket = bucketStart(section.day, unit, weekFields)
                val i = bucketDiff(first, bucket, unit)
                if (i in bins.indices) {
                    val previous = bins[i]
                    bins[i] = previous.copy(local = previous.local + section.locals,
                        imported = previous.imported + section.size - section.locals)
                }
            }
            return TrainingJourney(emptyMap(), entries, bins, unit, duration / 1000.0, sets,
                sections.size, local, entries.size - local)
        }

        private fun bucketStart(date: LocalDate, unit: BucketUnit, weekFields: WeekFields): LocalDate = when (unit) {
            BucketUnit.day -> date
            BucketUnit.weekOfYear -> startOfWeek(date, weekFields)
            BucketUnit.month -> date.withDayOfMonth(1)
            BucketUnit.year -> date.withDayOfYear(1)
        }

        private fun bucketAdd(date: LocalDate, unit: BucketUnit, offset: Long): LocalDate = when (unit) {
            BucketUnit.day -> date.plusDays(offset)
            BucketUnit.weekOfYear -> date.plusWeeks(offset)
            BucketUnit.month -> date.plusMonths(offset)
            BucketUnit.year -> date.plusYears(offset)
        }

        private fun bucketDiff(from: LocalDate, to: LocalDate, unit: BucketUnit): Int = when (unit) {
            BucketUnit.day -> ChronoUnit.DAYS.between(from, to).toInt()
            BucketUnit.weekOfYear -> ChronoUnit.WEEKS.between(from, to).toInt()
            BucketUnit.month -> ChronoUnit.MONTHS.between(from, to).toInt()
            BucketUnit.year -> ChronoUnit.YEARS.between(from, to).toInt()
        }

        operator fun invoke(
            sessions: List<TrainingSession>,
            imports: List<HealthWorkout>,
            period: Period,
            search: String,
            at: Instant = Instant.now(),
            zone: ZoneId = ZoneId.systemDefault(),
            weekFields: WeekFields = WeekFields.of(Locale.getDefault()),
            canonical: Boolean = false,
        ): TrainingJourney {
            val term = search.trimSwiftWhitespace()
            val matches = HealthMatches(sessions, imports)
            val linked = matches.linked
            val all = (sessions.map { JournalWorkout.Local(it) } + matches.standalone.map { JournalWorkout.Imported(it) })
                .filter { entry ->
                    if (entry.matches(term)) return@filter true
                    if (entry is JournalWorkout.Local) {
                        val workout = matches.linked[entry.session.id]
                        if (workout != null) return@filter JournalWorkout.Imported(workout).matches(term)
                    }
                    false
                }
                .sortedByDescending { it.start }

            val today = at.atZone(zone).toLocalDate()
            val oldest = (all.lastOrNull()?.start ?: at).atZone(zone).toLocalDate()
            val (component, bins) = buckets(period, today, oldest, weekFields, canonical)
            val first = bins.firstOrNull()?.id ?: today
            val firstInstant = first.atStartOfDay(zone).toInstant()
            val entries = if (canonical || period == Period.all) all else all.filter { !it.start.isBefore(firstInstant) }

            var work = 0
            var locals = 0
            var importsCount = 0
            var interval = 0.0
            val activeDays = HashSet<LocalDate>()

            for (item in entries) {
                interval += item.elapsed
                val itemDay = item.start.atZone(zone).toLocalDate()
                activeDays.add(itemDay)
                val itemBucket = bucketStart(itemDay, component, weekFields)
                val index = if (itemBucket.isBefore(first)) -1 else bucketDiff(first, itemBucket, component)
                when (item) {
                    is JournalWorkout.Local -> {
                        locals += 1
                        work += item.session.workingSets.size
                        if (index in bins.indices) {
                            bins[index] = bins[index].copy(local = bins[index].local + 1)
                        }
                    }
                    is JournalWorkout.Imported -> {
                        if (canonical && item.workout.fromHearthFit) {
                            locals += 1
                            if (index in bins.indices) bins[index] = bins[index].copy(local = bins[index].local + 1)
                        } else {
                            importsCount += 1
                            if (index in bins.indices) bins[index] = bins[index].copy(imported = bins[index].imported + 1)
                        }
                    }
                }
            }

            return TrainingJourney(
                linked = linked,
                entries = entries,
                buckets = bins,
                unit = component,
                elapsed = interval,
                workingSets = work,
                days = activeDays.size,
                localCount = locals,
                importedCount = importsCount
            )
        }
    }
}
