package app.hearthfit.android.ui.health

import android.content.Context
import android.content.Intent
import app.hearthfit.core.WorkoutStore

internal data class HealthV5DebugLaunchConfig(
    val tabName: String? = null,
    val darkThemeOverride: Boolean? = null,
    val seedGym: Boolean = false,
    val scenarioName: String? = null,
    val pageName: String? = null,
    val openTrends: Boolean = false,
    val trendWindow: TrendWindow? = null,
    val whyTopic: WhyTopic? = null,
    val workoutExpanded: Boolean = false,
    val alertsExpanded: Boolean = false,
    val showBedtimeSheet: Boolean = false,
    val showPostWorkoutSummary: Boolean = false,
    val workoutId: String? = null,
    val effortWorkoutId: String? = null,
    val conflictFailOnce: Boolean = false,
) {
    val hasHealthOverrides: Boolean get() = false
}

internal data class HealthV5LaunchBundle(
    val uiState: HealthV5UiState,
    val trendRepository: VaultHealthRepository? = null,
    val conflictInbox: VaultConflictInbox? = null,
)

/**
 * Release no-op implementation — zero fixture imports, zero debug launch overrides.
 */
internal object HealthV5DebugProvider {
    fun parseLaunchConfig(intent: Intent?): HealthV5DebugLaunchConfig? = null

    @Suppress("RedundantSuspendModifier")
    suspend fun createLaunchState(config: HealthV5DebugLaunchConfig): HealthV5LaunchBundle? = null

    fun seedDebugGymIfNeeded(context: Context, store: WorkoutStore) = Unit
}
