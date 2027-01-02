package app.hearthfit.android.ui.health

import android.content.Context
import android.content.Intent
import app.hearthfit.android.HearthFitApplication
import app.hearthfit.android.platform.DisabledRestActivityClient
import app.hearthfit.core.Gym
import app.hearthfit.core.LocalLog
import app.hearthfit.core.TrainingGoal
import app.hearthfit.core.TrainingSetup
import app.hearthfit.core.WorkoutStore
import java.io.File
import java.time.LocalDate
import java.util.Locale
import java.util.UUID

internal data class HealthV5DebugLaunchConfig(
    val tabName: String?,
    val darkThemeOverride: Boolean?,
    val seedGym: Boolean,
    val scenarioName: String?,
    val pageName: String?,
    val openTrends: Boolean,
    val trendWindow: TrendWindow?,
    val whyTopic: WhyTopic?,
    val workoutExpanded: Boolean,
    val alertsExpanded: Boolean,
    val showBedtimeSheet: Boolean,
    val showPostWorkoutSummary: Boolean,
    val workoutId: String?,
    val effortWorkoutId: String?,
    val conflictFailOnce: Boolean,
) {
    val hasHealthOverrides: Boolean
        get() = scenarioName != null ||
            pageName != null ||
            openTrends ||
            trendWindow != null ||
            whyTopic != null ||
            workoutExpanded ||
            alertsExpanded ||
            showBedtimeSheet ||
            showPostWorkoutSummary ||
            workoutId != null ||
            effortWorkoutId != null ||
            conflictFailOnce
}

internal data class HealthV5LaunchBundle(
    val uiState: HealthV5UiState,
    val trendRepository: VaultHealthRepository? = null,
    val conflictInbox: VaultConflictInbox? = null,
)

/**
 * Debug-only v5 emulator launch harness and synthetic scenario provider.
 * Replaced by a strict no-op in `src/release/` so release builds never reference fixtures.
 */
internal object HealthV5DebugProvider {
    const val EXTRA_TAB = "extra_tab"
    const val EXTRA_THEME = "extra_theme"
    const val EXTRA_SEED_GYM = "extra_seed_gym"
    const val EXTRA_HEALTH_SCENARIO = "extra_health_scenario"
    const val EXTRA_HEALTH_PAGE = "extra_health_page"
    const val EXTRA_HEALTH_TRENDS = "extra_health_trends"
    const val EXTRA_HEALTH_TREND_WINDOW = "extra_health_trend_window"
    const val EXTRA_HEALTH_WHY = "extra_health_why"
    const val EXTRA_WORKOUT_EXPANDED = "extra_workout_expanded"
    const val EXTRA_ALERTS_EXPANDED = "extra_alerts_expanded"
    const val EXTRA_BEDTIME_SHEET = "extra_bedtime_sheet"
    const val EXTRA_POST_WORKOUT = "extra_post_workout"
    const val EXTRA_HEALTH_WORKOUT_ID = "extra_health_workout_id"
    const val EXTRA_HEALTH_EFFORT_WORKOUT_ID = "extra_health_effort_workout_id"
    const val EXTRA_HEALTH_CONFLICT_FAIL_ONCE = "extra_health_conflict_fail_once"

    fun parseLaunchConfig(intent: Intent?): HealthV5DebugLaunchConfig? {
        if (intent == null) return null
        val tabName = intent.getTrimmedStringExtra(EXTRA_TAB)
        val rawTheme = intent.getTrimmedStringExtra(EXTRA_THEME)?.lowercase(Locale.ROOT)
        val darkThemeOverride = when (rawTheme) {
            "dark" -> true
            "light" -> false
            else -> null
        }
        val seedGym = intent.getDebugBooleanExtra(EXTRA_SEED_GYM)
        val scenarioName = intent.getTrimmedStringExtra(EXTRA_HEALTH_SCENARIO)
        val pageName = intent.getTrimmedStringExtra(EXTRA_HEALTH_PAGE)
        val openTrends = intent.getDebugBooleanExtra(EXTRA_HEALTH_TRENDS) ||
            pageName?.equals("trends", ignoreCase = true) == true
        val trendWindow = parseTrendWindow(intent.getTrimmedStringExtra(EXTRA_HEALTH_TREND_WINDOW))
        val whyTopic = parseWhyTopic(intent.getTrimmedStringExtra(EXTRA_HEALTH_WHY))
        val workoutExpanded = intent.getDebugBooleanExtra(EXTRA_WORKOUT_EXPANDED)
        val alertsExpanded = intent.getDebugBooleanExtra(EXTRA_ALERTS_EXPANDED)
        val showBedtimeSheet = intent.getDebugBooleanExtra(EXTRA_BEDTIME_SHEET)
        val showPostWorkout = intent.getDebugBooleanExtra(EXTRA_POST_WORKOUT)
        val workoutId = intent.getTrimmedStringExtra(EXTRA_HEALTH_WORKOUT_ID)
        val effortWorkoutId = intent.getTrimmedStringExtra(EXTRA_HEALTH_EFFORT_WORKOUT_ID)
        val conflictFailOnce = intent.getDebugBooleanExtra(EXTRA_HEALTH_CONFLICT_FAIL_ONCE)

        val config = HealthV5DebugLaunchConfig(
            tabName = tabName,
            darkThemeOverride = darkThemeOverride,
            seedGym = seedGym,
            scenarioName = scenarioName,
            pageName = pageName,
            openTrends = openTrends,
            trendWindow = trendWindow,
            whyTopic = whyTopic,
            workoutExpanded = workoutExpanded,
            alertsExpanded = alertsExpanded,
            showBedtimeSheet = showBedtimeSheet,
            showPostWorkoutSummary = showPostWorkout,
            workoutId = workoutId,
            effortWorkoutId = effortWorkoutId,
            conflictFailOnce = conflictFailOnce,
        )
        val hasAnyExtra = config.tabName != null ||
            config.darkThemeOverride != null ||
            config.seedGym ||
            config.hasHealthOverrides
        return if (hasAnyExtra) config else null
    }

    suspend fun createLaunchState(config: HealthV5DebugLaunchConfig): HealthV5LaunchBundle? {
        if (!config.hasHealthOverrides) return null
        val scenario = HealthV5DebugScenario.fromWireName(config.scenarioName)
        val today = LocalDate.now()
        var uiState = HealthV5DebugFixtures.uiState(scenario = scenario, date = today)

        if (config.scenarioName in setOf("last_night", "missing_night")) {
            fun day(date: LocalDate): CanonicalSleepDayDetail {
                val end = date.atTime(7, 10).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
                val start = end - 440 * SLEEP_MINUTE
                return CanonicalSleepDayDetail(date.toString(), CanonicalSleepSessionDetail(
                    date.toString(), start, end, end - start, sources = listOf("Fitness Band"),
                    stages = listOf(CanonicalSleepStageSegment(start, end, "core")),
                ))
            }
            val days = listOfNotNull(day(today.minusDays(1)), day(today).takeIf { config.scenarioName == "last_night" })
            uiState = uiState.copy(dayPhase = DayPhase.Evening, sleepNights = sleepNights(days, today, System.currentTimeMillis(), 480,
                readiness = mapOf(today to 82)))
        }

        val trendRepository = if (scenario == HealthV5DebugScenario.Empty || scenario == HealthV5DebugScenario.FirstWeekDay1) {
            null
        } else {
            // Refreshes must agree with the initially displayed scenario, including
            // its null readings and the number of recorded baseline nights.
            val days = uiState.trendPoints.mapNotNull { point ->
                point.day?.let { point.date to it }
            }.toMap()
            VaultHealthRepository { from, through -> days.filterKeys { it in from..through } }
        }

        val conflictInbox = if (scenario == HealthV5DebugScenario.Conflict || scenario == HealthV5DebugScenario.EdgeAlerts3) {
            HealthV5DebugFixtures.interceptedConflictInbox(failResolveOnce = config.conflictFailOnce).also { inbox ->
                inbox.refresh()
                uiState = uiState.copy(vaultConflicts = inbox.conflicts.value)
            }
        } else {
            null
        }

        config.trendWindow?.let { uiState = uiState.selectTrendWindow(it) }
        if (config.openTrends) {
            uiState = uiState.openTrends()
        } else {
            parsePage(config.pageName)?.let { page ->
                uiState = uiState.copy(showTrends = false, core = uiState.core.navigate(page))
            }
        }
        if (config.workoutExpanded) uiState = uiState.setWorkoutExpanded(true)
        if (config.alertsExpanded) uiState = uiState.copy(alertsExpanded = true)
        if (config.showBedtimeSheet) uiState = uiState.openBedtimeSheet()
        if (config.showPostWorkoutSummary) uiState = uiState.openPostWorkoutSummary()

        config.workoutId?.let { id ->
            findWorkout(uiState, id)?.let { match ->
                uiState = uiState.copy(showTrends = false, core = uiState.core.open(match))
            }
        }
        config.effortWorkoutId?.let { id ->
            findWorkout(uiState, id)?.let { match ->
                uiState = uiState.openEffortReview(match)
            }
        }
        config.whyTopic?.let { uiState = uiState.openWhy(it) }

        return HealthV5LaunchBundle(
            uiState = uiState,
            trendRepository = trendRepository,
            conflictInbox = conflictInbox,
        )
    }

    fun seedDebugGymIfNeeded(context: Context, store: WorkoutStore) {
        if (store.log.gym != null) return
        val setup = TrainingSetup(
            goal = TrainingGoal.balanced,
            days = 3,
            minutes = 45,
            gym = Gym.starters.first(),
            startWithSuggestions = true,
        )
        val app = context.applicationContext as? HearthFitApplication
        val defaultUserFile = File(context.filesDir, "HearthFit/training.json")
        if (app != null && store.logFile == defaultUserFile) {
            val debugDir = File(context.cacheDir, "debug-harness").apply { mkdirs() }
            val debugLogFile = File(debugDir, "seed-${UUID.randomUUID()}.json")
            val debugStore = WorkoutStore(
                file = LocalLog(debugLogFile),
                healthClient = null,
                restActivityClient = DisabledRestActivityClient(),
                restAlertClient = null,
            )
            debugStore.finishSetup(setup)
            app.overrideForTesting(
                testStore = debugStore,
                signature = "debug-harness-seed-${debugLogFile.name}",
            )
        } else {
            store.finishSetup(setup)
        }
    }

    private fun parsePage(raw: String?): HealthPage? = when (raw?.lowercase(Locale.ROOT)) {
        "overview" -> HealthPage.Overview
        "readiness" -> HealthPage.Readiness
        "sleep" -> HealthPage.Sleep
        "strain" -> HealthPage.Strain
        "vitals" -> HealthPage.Vitals
        "inbox" -> HealthPage.Inbox
        else -> null
    }

    private fun parseTrendWindow(raw: String?): TrendWindow? = when (raw?.lowercase(Locale.ROOT)) {
        "7d" -> TrendWindow.Days7
        "30d" -> TrendWindow.Days30
        "90d" -> TrendWindow.Days90
        else -> null
    }

    private fun parseWhyTopic(raw: String?): WhyTopic? = when (raw?.lowercase(Locale.ROOT)) {
        "readiness" -> WhyTopic.Readiness
        "sleep" -> WhyTopic.Sleep
        "strain" -> WhyTopic.Strain
        "hrv" -> WhyTopic.Hrv
        "rhr" -> WhyTopic.Rhr
        else -> null
    }

    private fun findWorkout(state: HealthV5UiState, query: String): UnifiedWorkout? {
        val needle = query.trim().lowercase(Locale.ROOT)
        if (needle.isEmpty()) return null
        val workouts = state.core.route.workouts
        return workouts.firstOrNull { workout ->
            val metaId = state.workoutMetaFor(workout)?.canonicalId?.lowercase(Locale.ROOT)
            metaId == needle ||
                workout.ids.any { it.lowercase(Locale.ROOT) == needle || it.lowercase(Locale.ROOT).contains(needle) } ||
                workout.title.lowercase(Locale.ROOT) == needle
        } ?: workouts.firstOrNull { it.title.lowercase(Locale.ROOT).contains(needle) }
    }

    private fun Intent.getTrimmedStringExtra(key: String): String? =
        getStringExtra(key)?.trim()?.takeIf { it.isNotEmpty() }

    private fun Intent.getDebugBooleanExtra(key: String): Boolean =
        getBooleanExtra(key, false) ||
            getStringExtra(key)?.trim()?.equals("true", ignoreCase = true) == true
}
