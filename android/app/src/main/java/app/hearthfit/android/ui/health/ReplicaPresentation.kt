package app.hearthfit.android.ui.health

import androidx.compose.runtime.*
import app.hearthfit.core.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val LocalReplica = compositionLocalOf<ReplicaView?> { null }
internal val LocalHistory = compositionLocalOf<HistoryState?> { null }

@Composable
internal fun replicaView(
    screen: ReplicaScreen,
    through: LocalDate? = null,
    state: HistoryState? = LocalHistory.current,
): ReplicaView? {
    if (state?.paired != true) return null
    val replica = state.replica
    // Changing account drops the previous view immediately. A new publication
    // retains the last complete view while its indexed query runs off the UI thread.
    return key(replica, screen, through) {
        var view by remember {
            mutableStateOf(ReplicaView(ZoneId.systemDefault(), through ?: LocalDate.now(), emptyList(), emptyList()))
        }
        LaunchedEffect(state.publication) {
            if (replica != null) view = withContext(Dispatchers.IO) {
                replica.screen(screen, through).also {
                    it.workouts
                    it.days
                }
            }
        }
        view
    }
}

internal fun sourceName(key: String) = when (key) {
    "apple_health" -> "Apple Health"
    "health_connect" -> "Health Connect"
    "hearth_fit" -> "Hearth Fit"
    else -> key
}

internal val ReplicaView.sourceSummary get() = counts.entries.joinToString(" · ") {
    "${sourceName(it.key)} ${"%,d".format(it.value)}"
}

internal val ReplicaWorkout.label get() = data.sources.map { sourceName(it.ecosystem) }
    .distinct().joinToString(" · ") + if (pending) " · Pending" else ""

internal val ReplicaWorkout.uuid: UUID get() = UUID.nameUUIDFromBytes("canonical/$id".encodeToByteArray())

internal fun ReplicaWorkout.asHealthWorkout(): HealthWorkout = with(data) {
    val type = when {
        sets.isNotEmpty() || "strength" in subtype || subtype == "weightlifting" -> HealthWorkout.Activity.strength
        "run" in subtype -> HealthWorkout.Activity.run
        "walk" in subtype -> HealthWorkout.Activity.walk
        "cycl" in subtype || "ride" in subtype || "bik" in subtype -> HealthWorkout.Activity.ride
        "swim" in subtype -> HealthWorkout.Activity.swim
        "row" in subtype -> HealthWorkout.Activity.row
        "hik" in subtype || "stair" in subtype || "elliptical" in subtype -> HealthWorkout.Activity.legs
        "core" in subtype -> HealthWorkout.Activity.core
        else -> HealthWorkout.Activity.entries.find { it.name == subtype } ?: HealthWorkout.Activity.other
    }
    HealthWorkout(
        uuid, title?.takeIf(String::isNotBlank) ?: subtype.replace('_', ' '), type, label,
        Instant.ofEpochMilli(start_ms), Instant.ofEpochMilli(end_ms), active_ms / 1000.0,
        distanceMeters = distance_mm?.div(1000.0), kilocalories = active_energy_mkcal?.div(1000.0),
        averageHeartRate = hr.mean_bpm?.toDouble(), maximumHeartRate = hr.peak_bpm?.toDouble(),
        effortScore = effort.toDouble(), indoor = "treadmill" in subtype || "stationary" in subtype,
    )
}

private val exercises = Exercise.entries.flatMap { listOf(it.rawValue.lowercase() to it, it.name.lowercase() to it) }.toMap()

/** Only the recovery algorithms need TrainingSession. Never commit these projections
 * to the editable training log or infer joins from overlapping times. */
internal fun ReplicaView.trainingLog(log: TrainingLog): TrainingLog {
    val gym = Gym(UUID(0, 0), "Hearth Fit", emptySet(), WeightUnit.kg)
    val sessions = workouts.mapNotNull { item ->
        val w = item.data
        val start = Instant.ofEpochMilli(w.start_ms)
        val sets = w.sets.mapNotNull { set ->
            val exercise = exercises[set.exercise.lowercase()] ?: when (set.exercise.lowercase()) {
                "row" -> Exercise.seatedRow
                else -> return@mapNotNull null
            }
            LoggedSet(UUID.nameUUIDFromBytes(set.id.encodeToByteArray()), exercise,
                SetTarget((set.weight_g ?: 0L) / 1000.0, set.reps), loggedAt = start)
        }
        if (sets.isEmpty()) return@mapNotNull null
        val lifts = sets.groupBy { it.exercise }.map { (exercise, work) -> PlannedLift(exercise, work.map { it.actual }) }
        val split = Split.entries.firstOrNull { it.rawValue.equals(w.title, true) } ?: Split.full
        TrainingSession(item.uuid, WorkoutPlan(gym, split, (w.active_ms / 60000).toInt(), lifts),
            start, sets, finishedAt = Instant.ofEpochMilli(w.end_ms))
    }
    return log.copy(history = sessions)
}

internal fun V1Day.trend(): VaultTrendDay {
    val method = HrvMethod.entries.find { it.name.equals(hrv_method, true) }
    val hrv = if (method != null && hrv_milli_ms != null) {
        mapOf(HrvKey("vault", method) to (hrv_milli_ms / 1000.0).roundToInt())
    } else emptyMap()
    return VaultTrendDay(readiness, sleep?.let { (it.asleep_ms / 60000.0).roundToInt() },
        strain_milli?.div(1000.0), hrv, rhr_milli_bpm?.let { (it / 1000.0).roundToInt() },
        steps, distance_mm?.div(1e6), active_energy_mkcal?.let { (it / 1000.0).roundToInt() })
}

internal fun V1Sleep.detail(date: String, zone: ZoneId): CanonicalSleepDayDetail {
    fun offset(ms: Long) = zone.rules.getOffset(Instant.ofEpochMilli(ms)).totalSeconds
    return CanonicalSleepDayDetail(date, CanonicalSleepSessionDetail(
        date, start_ms, end_ms, asleep_ms,
        stages = stages.map { CanonicalSleepStageSegment(it.start_ms, it.end_ms, it.stage) },
        startZoneOffsetSec = offset(start_ms), endZoneOffsetSec = offset(end_ms),
        tzName = zone.id, sources = listOf(sourceName(ecosystem)),
        startOffsetSupplied = true, endOffsetSupplied = true,
    ))
}

internal const val NO_LAST_NIGHT = "No sleep recorded last night"

internal fun V1Today.currentSleep(now: Instant, zone: ZoneId): V1Sleep? = sleep?.takeIf {
    val today = now.atZone(zone).toLocalDate()
    date == today.toString() && Instant.ofEpochMilli(it.end_ms).atZone(zone).toLocalDate() == today &&
        now.toEpochMilli() - it.end_ms in 0..129600000L
}

internal fun ReplicaView.health(
    ui: HealthV5UiState,
    calendar: ReplicaView,
    week: ReplicaView,
    now: Instant,
    synced: Long?,
    offline: Boolean,
): HealthV5UiState {
    val current = now.atZone(zone).toLocalDate()
    val goal = ui.core.goalMinutes
    val todayRow = today?.takeIf { it.date == current.toString() }
    val sleep = todayRow?.currentSleep(now, zone)
    val readings = calendar.days.mapValues { it.value.trend() }
    val signals = readings[current]
    val day = HealthDay(
        sleep = listOfNotNull(sleep?.let {
            SleepRecord(current.toString(), sourceName(it.ecosystem), it.start_ms / 60000,
                (it.end_ms + 59999) / 60000, (it.asleep_ms / 60000.0).roundToInt(), it.stages.size)
        }),
        components = VaultReadinessComponents(readiness = todayRow?.readiness?.takeIf { sleep != null }, goalMinutes = goal),
        hrvMs = signals?.hrv.orEmpty(), restingBpm = signals?.restingBpm, readinessKey = signals?.hrv?.keys?.firstOrNull(),
        steps = todayRow?.steps, distanceKm = signals?.distanceKm, activeKcal = signals?.activeKcal,
        history = (28L downTo 1L).map { n ->
            val d = readings[current.minusDays(n)]
            Night(d?.sleepMinutes, d?.hrv.orEmpty(), d?.restingBpm)
        },
        previousLoads = (7L downTo 1L).map { readings[current.minusDays(it)]?.strain },
        canonical = true, canonicalStrain = todayRow?.strain_milli?.div(1000.0),
    )
    val meta = mutableMapOf<Set<String>, HealthV5WorkoutMeta>()
    val route = week.workouts.filter { it.data.date == current.toString() }.map { item ->
        val w = item.data
        val workout = item.asHealthWorkout()
        val summary = w.sets.takeIf { it.isNotEmpty() }?.let { "${it.size} sets" }
        val hr = w.hr.ecosystems.joinToString(" · ") { sourceName(it) }
        val recording = Recording(item.id, item.label, summary.orEmpty(), 0,
            (w.active_ms / 60000.0).roundToInt(), startMinute = w.start_ms / 60000)
        val ids = setOf(item.id)
        meta[ids] = HealthV5WorkoutMeta(item.id, ids, workout.activity == HealthWorkout.Activity.strength,
            summary, w.distance_mm?.div(1e6), workout.kilocalories?.roundToInt(), w.hr.mean_bpm, w.hr.peak_bpm,
            item.label, w.hr.mean_bpm?.let { "Average HR $it bpm · $hr" } ?: item.label)
        UnifiedWorkout(workout.title, listOf(recording), reviewedEffort = w.effort)
    }
    val nights = calendar.days.values.filter { it.date != current.toString() }.mapNotNull {
        it.sleep?.detail(it.date, zone)
    } + listOfNotNull(sleep?.detail(current.toString(), zone))
    val wake = sleep?.let { Instant.ofEpochMilli(it.end_ms).atZone(zone).toLocalTime() }
    return ui.copy(
        wakeMinuteOfDay = wake?.toSecondOfDay()?.div(60),
        wakeTimeLabel = wake?.format(java.time.format.DateTimeFormatter.ofLocalizedTime(java.time.format.FormatStyle.SHORT)),
        overnight = null, bedtimeTimeLabel = null,
        scoreDate = current, vaultConnected = true,
        core = ui.core.copy(day = day, offline = offline, missingPermission = false,
            route = ui.core.route.copy(workouts = route, selected = route.find { it.ids == ui.core.route.selected?.ids })),
        trendPoints = readings.map { TrendPoint(it.key, it.value) }, trendBaselines = null,
        trendLoading = false, trendError = null,
        sleepNights = sleepNights(nights, current, now.toEpochMilli(), goal, synced, offline),
        feedMeta = HealthV5FeedMeta(current, workoutMetaByIds = meta, sleepSources = listOfNotNull(sleep?.let { sourceName(it.ecosystem) })),
    )
}

internal data class ReplicaHome(val today: ReplicaView, val week: ReplicaView, val calendar: ReplicaView)

// Build the actual first-frame model on the opening worker. Starting this in a
// Compose effect would serialize the database read behind a complete empty draw.
internal fun CanonicalReplica.readHome(fullCalendar: Boolean = false): ReplicaHome = transaction {
    val today = screen(ReplicaScreen.Today)
    val week = screen(ReplicaScreen.Week, today.date)
    val calendar = if (fullCalendar) screen(ReplicaScreen.Health) else week
    today.today
    today.counts
    week.workouts
    calendar.days
    ReplicaHome(today, week, calendar)
}

@Composable
internal fun replicaHome(state: HistoryState?, fullCalendar: Boolean): ReplicaHome? {
    if (state?.paired != true) return null
    val home = state.home ?: return remember {
        val empty = ReplicaView(ZoneId.systemDefault(), LocalDate.now(), emptyList(), emptyList())
        ReplicaHome(empty, empty, empty)
    }
    val replica = state.replica ?: return home
    if (!fullCalendar) return home
    return key(replica) {
        var calendar by remember { mutableStateOf(home) }
        LaunchedEffect(state.publication) {
            calendar = withContext(Dispatchers.IO) { replica.readHome(fullCalendar = true) }
        }
        calendar
    }
}

internal fun ReplicaView.journey(period: TrainingJourney.Period, query: String, fields: java.time.temporal.WeekFields): TrainingJourney {
    val selected = if (query.isBlank()) workouts else workouts.filter { item ->
        val term = query.trim()
        item.data.title.orEmpty().contains(term, true) || item.label.contains(term, true) ||
            item.data.sets.any { it.exercise.contains(term, true) }
    }
    val imports = selected.map { item ->
        item.asHealthWorkout().copy(fromHearthFit = item.data.sources.any { it.ecosystem == "hearth_fit" })
    }
    val result = TrainingJourney(emptyList(), imports, period, "", date.atStartOfDay(zone).toInstant(), zone, fields,
        canonical = true)
    val aggregate = totals?.takeIf { query.isBlank() && pending.isEmpty() }
    return result.copy(
        elapsed = aggregate?.activeMs?.div(1000.0) ?: result.elapsed,
        days = aggregate?.dates ?: result.days,
        workingSets = selected.sumOf { it.data.sets.size },
    )
}

internal val LocalSources = compositionLocalOf<String?> { null }
