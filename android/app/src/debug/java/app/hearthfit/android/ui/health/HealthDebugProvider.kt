package app.hearthfit.android.ui.health

import android.content.Context
import android.content.Intent
import app.hearthfit.android.HearthFitApplication
import app.hearthfit.android.platform.DisabledRestActivityClient
import app.hearthfit.android.ui.AppTab
import app.hearthfit.core.Gym
import app.hearthfit.core.LocalLog
import app.hearthfit.core.TrainingGoal
import app.hearthfit.core.TrainingSetup
import app.hearthfit.core.WorkoutStore
import java.io.File
import java.time.LocalDate
import java.util.Locale
import java.util.UUID

internal data class DebugLaunchConfig(
    val tab: AppTab?,
    val darkThemeOverride: Boolean?,
    val seedGym: Boolean,
    val scenarioName: String?,
    val pageName: String?,
    val openTrends: Boolean,
    val trendWindow: TrendWindow?,
    val whyTopic: WhyTopic?,
    val morningBrief: Boolean,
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
            morningBrief ||
            workoutId != null ||
            effortWorkoutId != null ||
            conflictFailOnce
}

internal data class HealthV2LaunchBundle(
    val uiState: HealthV2UiState,
    val canonicalFeedSource: CanonicalFeedSource? = null,
    val trendRepository: VaultHealthRepository? = null,
    val conflictInbox: VaultConflictInbox? = null,
    val unifiedConflictInbox: UnifiedConflictInbox? = null,
)

/**
 * Debug-only emulator launch harness and synthetic scenario provider.
 * Replaced by a strict no-op in `src/release/` so release builds never reference fixtures.
 */
internal object HealthDebugProvider {
    const val EXTRA_TAB = "extra_tab"
    const val EXTRA_THEME = "extra_theme"
    const val EXTRA_SEED_GYM = "extra_seed_gym"
    const val EXTRA_HEALTH_SCENARIO = "extra_health_scenario"
    const val EXTRA_HEALTH_PAGE = "extra_health_page"
    const val EXTRA_HEALTH_TRENDS = "extra_health_trends"
    const val EXTRA_HEALTH_TREND_WINDOW = "extra_health_trend_window"
    const val EXTRA_HEALTH_WHY = "extra_health_why"
    const val EXTRA_HEALTH_MORNING_BRIEF = "extra_health_morning_brief"
    const val EXTRA_HEALTH_WORKOUT_ID = "extra_health_workout_id"
    const val EXTRA_HEALTH_EFFORT_WORKOUT_ID = "extra_health_effort_workout_id"
    const val EXTRA_HEALTH_CONFLICT_FAIL_ONCE = "extra_health_conflict_fail_once"

    fun parseLaunchConfig(intent: Intent?): DebugLaunchConfig? {
        if (intent == null) return null

        val tab = parseTab(intent.getStringExtra(EXTRA_TAB))
        val rawTheme = intent.getStringExtra(EXTRA_THEME)
        val darkThemeOverride = when (rawTheme?.trim()?.lowercase(Locale.ROOT)) {
            "dark" -> true
            "light" -> false
            else -> null
        }
        val seedGym = intent.getDebugBooleanExtra(EXTRA_SEED_GYM)
        val scenarioName = intent.getTrimmedStringExtra(EXTRA_HEALTH_SCENARIO)
        val pageName = intent.getTrimmedStringExtra(EXTRA_HEALTH_PAGE)
        val openTrends = intent.getDebugBooleanExtra(EXTRA_HEALTH_TRENDS) ||
            pageName?.equals("trends", ignoreCase = true) == true
        val trendWindow = parseTrendWindow(intent.getStringExtra(EXTRA_HEALTH_TREND_WINDOW))
        val whyTopic = parseWhyTopic(intent.getStringExtra(EXTRA_HEALTH_WHY))
        val morningBrief = intent.getDebugBooleanExtra(EXTRA_HEALTH_MORNING_BRIEF)
        val workoutId = intent.getTrimmedStringExtra(EXTRA_HEALTH_WORKOUT_ID)
        val effortWorkoutId = intent.getTrimmedStringExtra(EXTRA_HEALTH_EFFORT_WORKOUT_ID)
        val conflictFailOnce = intent.getDebugBooleanExtra(EXTRA_HEALTH_CONFLICT_FAIL_ONCE)

        val config = DebugLaunchConfig(
            tab = tab,
            darkThemeOverride = darkThemeOverride,
            seedGym = seedGym,
            scenarioName = scenarioName,
            pageName = pageName,
            openTrends = openTrends,
            trendWindow = trendWindow,
            whyTopic = whyTopic,
            morningBrief = morningBrief,
            workoutId = workoutId,
            effortWorkoutId = effortWorkoutId,
            conflictFailOnce = conflictFailOnce,
        )

        val hasAnyExtra = config.tab != null ||
            config.darkThemeOverride != null ||
            config.seedGym ||
            config.hasHealthOverrides

        return if (hasAnyExtra) config else null
    }

    suspend fun createLaunchState(config: DebugLaunchConfig): HealthV2LaunchBundle? {
        if (!config.hasHealthOverrides) return null

        val scenario = parseScenario(config.scenarioName)
        val today = LocalDate.now()
        var uiState = HealthDebugFixtures.uiState(scenario = scenario, date = today)

        val canonicalFeedSource = if (scenario == HealthDebugScenario.Empty) {
            null
        } else {
            HealthDebugFixtures.feedSource(scenario)
        }

        val trendRepository = if (scenario == HealthDebugScenario.Empty) {
            null
        } else {
            HealthDebugFixtures.canonicalTrendRepository(date = today)
        }

        if (scenario != HealthDebugScenario.Empty && scenario != HealthDebugScenario.Building && trendRepository != null) {
            uiState = uiState.copy(trendPoints = trendRepository.trends90(today))
        }

        val conflictInbox = if (scenario == HealthDebugScenario.Conflict) {
            HealthDebugFixtures.interceptedConflictInbox(failResolveOnce = config.conflictFailOnce).also { inbox ->
                inbox.refresh()
                uiState = uiState.copy(vaultConflicts = inbox.conflicts.value)
            }
        } else {
            null
        }

        val unifiedConflictInbox = if (scenario == HealthDebugScenario.Conflict) {
            HealthDebugFixtures.interceptedUnifiedConflictInbox(failResolveOnce = config.conflictFailOnce).also { inbox ->
                inbox.refresh()
                uiState = uiState.copy(unifiedConflicts = inbox.conflicts.value)
            }
        } else {
            null
        }

        config.trendWindow?.let { window ->
            uiState = uiState.selectTrendWindow(window)
        }

        if (config.openTrends) {
            uiState = uiState.openTrends()
        } else {
            parsePage(config.pageName)?.let { page ->
                uiState = uiState.copy(
                    showTrends = false,
                    core = uiState.core.navigate(page),
                )
            }
        }

        config.workoutId?.let { id ->
            findWorkout(uiState, id)?.let { match ->
                uiState = uiState.copy(
                    showTrends = false,
                    core = uiState.core.open(match),
                )
            }
        }

        config.effortWorkoutId?.let { id ->
            findWorkout(uiState, id)?.let { match ->
                uiState = uiState.openEffortReview(match)
            }
        }

        config.whyTopic?.let { topic ->
            uiState = uiState.openWhy(topic)
        }

        if (config.morningBrief) {
            uiState = uiState.copy(
                showMorningBrief = true,
                morningBriefDismissed = false,
            )
        }

        return HealthV2LaunchBundle(
            uiState = uiState,
            canonicalFeedSource = canonicalFeedSource,
            trendRepository = trendRepository,
            conflictInbox = conflictInbox,
            unifiedConflictInbox = unifiedConflictInbox,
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

    private fun parseTab(raw: String?): AppTab? =
        when (raw?.trim()?.lowercase(Locale.ROOT)) {
            "today" -> AppTab.Today
            "week" -> AppTab.Week
            "muscles" -> AppTab.Muscles
            "journal" -> AppTab.Journal
            "health" -> AppTab.Health
            else -> null
        }

    private fun parseScenario(raw: String?): HealthDebugScenario =
        when (raw?.trim()?.lowercase(Locale.ROOT)) {
            "normal" -> HealthDebugScenario.Normal
            "low", "low_readiness", "lowreadiness" -> HealthDebugScenario.Low
            "triage" -> HealthDebugScenario.Triage
            "building", "building_baseline" -> HealthDebugScenario.Building
            "permission", "missing_permission" -> HealthDebugScenario.Permission
            "offline" -> HealthDebugScenario.Offline
            "empty" -> HealthDebugScenario.Empty
            "conflict" -> HealthDebugScenario.Conflict
            else -> HealthDebugScenario.Normal
        }

    private fun parsePage(raw: String?): HealthPage? =
        when (raw?.trim()?.lowercase(Locale.ROOT)) {
            "overview" -> HealthPage.Overview
            "readiness" -> HealthPage.Readiness
            "sleep" -> HealthPage.Sleep
            "strain" -> HealthPage.Strain
            "vitals" -> HealthPage.Vitals
            "inbox" -> HealthPage.Inbox
            else -> null
        }

    private fun parseTrendWindow(raw: String?): TrendWindow? =
        when (raw?.trim()?.lowercase(Locale.ROOT)) {
            "7d" -> TrendWindow.Days7
            "30d" -> TrendWindow.Days30
            "90d" -> TrendWindow.Days90
            else -> null
        }

    private fun parseWhyTopic(raw: String?): WhyTopic? =
        when (raw?.trim()?.lowercase(Locale.ROOT)) {
            "readiness" -> WhyTopic.Readiness
            "sleep" -> WhyTopic.Sleep
            "strain" -> WhyTopic.Strain
            "hrv" -> WhyTopic.Hrv
            "rhr" -> WhyTopic.Rhr
            else -> null
        }

    private fun findWorkout(state: HealthV2UiState, query: String): UnifiedWorkout? {
        val needle = query.trim().lowercase(Locale.ROOT)
        if (needle.isEmpty()) return null
        val workouts = state.core.route.workouts
        return workouts.firstOrNull { workout ->
            val metaId = state.workoutMetaFor(workout)?.canonicalId?.lowercase(Locale.ROOT)
            metaId == needle ||
                workout.ids.any { it.lowercase(Locale.ROOT) == needle || it.lowercase(Locale.ROOT).contains(needle) } ||
                workout.title.lowercase(Locale.ROOT) == needle ||
                (needle == "workout-push" && workout.title.equals("Push A", ignoreCase = true)) ||
                (needle == "workout-hiit" && workout.title.contains("HIIT", ignoreCase = true))
        } ?: workouts.firstOrNull { it.title.lowercase(Locale.ROOT).contains(needle) }
    }

    private fun Intent.getTrimmedStringExtra(key: String): String? =
        getStringExtra(key)?.trim()?.takeIf { it.isNotEmpty() }

    private fun Intent.getDebugBooleanExtra(key: String): Boolean =
        getBooleanExtra(key, false) ||
            getStringExtra(key)?.trim()?.equals("true", ignoreCase = true) == true
}
