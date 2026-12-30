package app.hearthfit.android.ui.health

import android.content.Context
import android.content.Intent
import app.hearthfit.android.ui.AppTab
import app.hearthfit.core.WorkoutStore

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
    val hasHealthOverrides: Boolean get() = false
}

internal data class HealthV2LaunchBundle(
    val uiState: HealthV2UiState,
    val canonicalFeedSource: CanonicalFeedSource? = null,
    val trendRepository: VaultHealthRepository? = null,
    val conflictInbox: VaultConflictInbox? = null,
    val unifiedConflictInbox: UnifiedConflictInbox? = null,
)

/**
 * Release no-op implementation: release builds never read debug launch extras,
 * never load fixture trends, and never seed synthetic gyms.
 */
internal object HealthDebugProvider {
    fun parseLaunchConfig(intent: Intent?): DebugLaunchConfig? = null

    suspend fun createLaunchState(config: DebugLaunchConfig): HealthV2LaunchBundle? = null

    fun seedDebugGymIfNeeded(context: Context, store: WorkoutStore) {
        // Intentional no-op in release builds.
    }
}
