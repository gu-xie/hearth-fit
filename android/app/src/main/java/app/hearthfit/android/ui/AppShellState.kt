package app.hearthfit.android.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import app.hearthfit.android.live.LiveAccess
import app.hearthfit.android.ui.onboarding.OnboardingV2Store
import app.hearthfit.core.Exercise
import app.hearthfit.core.MovementGuide
import app.hearthfit.core.MovementPlaybackState
import app.hearthfit.core.MovementRoutine
import app.hearthfit.core.SetPosition
import app.hearthfit.core.SetTarget
import app.hearthfit.core.Split
import app.hearthfit.core.WorkoutStore

enum class AppTab(val label: String) {
    Today("Today"),
    Week("Week"),
    Muscles("Muscles"),
    Journal("Journal"),
    Health("Health"),
}

data class GuideRequest(
    val routine: MovementRoutine,
    val initialPlayback: MovementPlaybackState? = null,
    val onPlaybackChange: ((MovementPlaybackState) -> Unit)? = null,
    val onStartWorkout: (() -> Unit)? = null,
)

data class LiveCoachRequest(
    val recapSplit: Split? = null,
    val editedTarget: Pair<SetPosition, SetTarget>? = null,
    val onOpenGuideClip: ((app.hearthfit.core.GuideClip) -> Unit)? = null,
)

interface AppActions {
    val guideVisible: Boolean
    fun selectTab(tab: AppTab)
    fun openGuide(request: GuideRequest)
    fun openExerciseGuide(exercise: Exercise) {
        openGuide(GuideRequest(routine = MovementRoutine(exercise)))
    }
    fun openLiveCoach(request: LiveCoachRequest = LiveCoachRequest())
    fun openSettings()
    fun openHealthSettings()
    fun openLiveSettings()
    fun openVaultAccount() {}
    fun openCustomizeTraining() {}
    fun startGoogleSignIn() {}
    fun requestHealthPermissions(includeMetrics: Boolean, onResult: (Boolean) -> Unit)
    fun requestNotificationPermission(onResult: (Boolean) -> Unit)
    fun exportJsonBackup()
    fun exportCsvSets()
    fun pickImportJson(onBytes: (ByteArray) -> Unit)
    fun shareText(title: String, text: String)
    fun guideFor(exercise: Exercise): MovementGuide?
}

val LocalWorkoutStore = staticCompositionLocalOf<WorkoutStore> {
    error("LocalWorkoutStore not provided")
}

val LocalLiveAccess = staticCompositionLocalOf<LiveAccess> {
    error("LocalLiveAccess not provided")
}

val LocalAppActions = staticCompositionLocalOf<AppActions> {
    error("LocalAppActions not provided")
}

val LocalOnboardingV2Store = staticCompositionLocalOf<OnboardingV2Store?> { null }

@Composable
fun rememberStoreRevision(store: WorkoutStore = LocalWorkoutStore.current): Long {
    val rev by store.revision.collectAsState()
    return rev
}
