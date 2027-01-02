package app.hearthfit.android

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.core.view.WindowCompat
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.unit.dp
import app.hearthfit.android.live.LiveAccess
import app.hearthfit.android.ui.*
import app.hearthfit.android.ui.health.*
import app.hearthfit.android.ui.onboarding.OnboardingV2HealthScreen
import app.hearthfit.android.ui.onboarding.OnboardingV2Path
import app.hearthfit.android.ui.settings.HealthSettingsSheet
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.HearthFitTheme
import app.hearthfit.android.ui.today.WorkoutView
import app.hearthfit.core.HealthConnectAvailability
import app.hearthfit.core.WorkoutStore
import java.io.File
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneOffset

/** Run with SYNC_SHOTS=/absolute/path to export the full AC-12 matrix, using only synthetic stores. */
internal fun renderSyncStates(
    rule: AndroidComposeTestRule<*, ComponentActivity>,
    store: WorkoutStore,
    actions: AppActions,
    device: String,
    width: Int,
    height: Int,
) {
    val output = System.getenv("SYNC_SHOTS")?.let { File(it, device).apply { mkdirs() } }
    val now = 1_000_000L
    val run = SyncRun(now - 60_000, 16, 25, 12_480, listOf(Acknowledgement(now - 1, 3100)), "sleep_session")
    val ready = HistoryState(paired = true, consented = true, syncedAtMs = 1L)
    val states = linkedMapOf(
        "up-to-date" to ready.copy(syncedAtMs = now),
        "preparing" to ready.copy(run = SyncRun(now - 4000)),
        "syncing" to ready.copy(run = run),
        "syncing-early" to ready.copy(run = run.copy(started = now - 3000, records = 1)),
        "finishing" to ready.copy(run = run.copy(completed = 25, activeType = null, indexingSince = now)),
        "waiting" to ready.copy(queuedTypes = setOf("sleep_session")),
        "transient" to ready.copy(syncedAtMs = now - 4000, failure = SyncFailure(now - 1000, false, 1)),
        "relay" to ready.copy(failure = SyncFailure(100, false, 17)),
        "vault" to ready.copy(failure = SyncFailure(100, true, 17)),
        "background" to ready.copy(run = run, background = true),
        "last-synced" to ready,
        "refresh-progress" to ready.copy(run = run.copy(manual = true)),
        "refresh-done" to ready.copy(result = RefreshResult(now, 248)),
        "refresh-done-empty" to ready.copy(result = RefreshResult(now, 0)),
        "refresh-failed" to ready.copy(result = RefreshResult(now, null)),
    )
    val date = LocalDate.of(2027, 1, 1)
    val clock = Clock.fixed(date.atTime(8, 0).toInstant(ZoneOffset.UTC), ZoneOffset.UTC)
    val normal = HealthV5DebugFixtures.previewUiState(HealthV5DebugScenario.Normal, date)
    val review = normal.copy(core = normal.core.navigate(HealthPage.Inbox), vaultConflicts = listOf(
        VaultConflict("one", "a", "keep_separate", "pair", "a", "b", "open", "iPhone", "Pixel"),
        VaultConflict("two", "b", "pair", "keep_separate", "a", "b", "open", "iPhone", "Pixel"),
    ))
    var dark by mutableStateOf(true)
    var screen by mutableStateOf("source")
    var state by mutableStateOf("up-to-date")
    var saved by mutableStateOf(emptySet<String>())
    var refreshes = 0
    val live = LiveAccess(rule.activity, account = "synthetic-sync")
    WindowCompat.setDecorFitsSystemWindows(rule.activity.window, false)
    rule.setContent {
        val status = syncStatus(states.getValue(state), now, savedChoices = saved)
        HearthFitTheme(dark) {
            CompositionLocalProvider(LocalWorkoutStore provides store, LocalLiveAccess provides live,
                LocalAppActions provides actions, LocalSyncStatus provides status) {
                Column(Modifier.requiredSize(width.dp, height.dp).background(Brand.canvas)) {
                    Box(Modifier.weight(1f)) {
                        when (screen) {
                            "source" -> HealthSettingsSheet(onDismiss = {}, onRefreshVault = { refreshes++ })
                            "first-run" -> OnboardingV2HealthScreen(width >= 720, OnboardingV2Path.Google,
                                "3 of 3", HealthConnectAvailability.Available, false, {}, {}, {}, {})
                            "today" -> WorkoutView(clock, checkNotNull(store.log.gym), normal)
                            else -> HealthV5Screen(when (screen) {
                                "review" -> review
                                "health-review" -> review.copy(core = normal.core)
                                else -> normal
                            }, {}, {},
                                onPermissions = { screen = "source" },
                                onResolveVaultConflict = { item, choice ->
                                    check(choice == VaultChoice.ApplyIncoming)
                                    saved = setOf(item.id)
                                })
                        }
                    }
                    if (screen != "source" && screen != "first-run") {
                        HearthBottomBar(if (screen == "today") AppTab.Today else AppTab.Health,
                            onSelectTab = {}, badgeText = if ("review" in screen) review.badgeText else null)
                    }
                }
            }
        }
    }
    val forbidden = Regex(
        """Vault sync paused|Sync paused|Offline sync conflict|Could not save conflict choice|Sync pending|Mac offline|Vault offline|HTTP|[\da-f]{8}-(?:[\da-f]{4}-){3}[\da-f]{12}|\{"|[a-z]+\.(com|app|invalid)\b""",
        RegexOption.IGNORE_CASE,
    )
    fun capture(name: String) {
        rule.waitForIdle()
        val texts = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
            .fetchSemanticsNodes().flatMap { it.config[SemanticsProperties.Text] }
        check(texts.none { forbidden.containsMatchIn(it.text) }) { "Unexpected technical copy on $name" }
        if (output == null) return
        rule.runOnIdle {
            val root = rule.activity.findViewById<View>(android.R.id.content)
            check(root.width == width && root.height == height) { "Unexpected content size ${root.width}x${root.height}" }
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bitmap))
            File(output, (if (dark) "dark-" else "light-") + name + ".png").outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
            bitmap.recycle()
        }
    }
    for (night in listOf(true, false)) {
        dark = night
        screen = "source"
        state = "up-to-date"
        saved = emptySet()
        rule.onNodeWithTag("sync.refresh").assertIsEnabled().performClick()
        rule.onNodeWithText(SyncCopy.refreshBody).assertIsDisplayed()
        capture("refresh-confirm")
        rule.onNodeWithText(SyncCopy.cancel).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("sync.refresh").performClick()
        rule.onNodeWithText(SyncCopy.refresh).performClick()
        rule.waitForIdle()
        check(refreshes == if (night) 1 else 2)
        for (key in states.keys) {
            state = key
            capture("source-$key")
        }
        state = "vault"
        rule.onNodeWithText(SyncCopy.details).performScrollTo().performClick()
        rule.onNodeWithText("Retries:", substring = true).performScrollTo()
        rule.waitForIdle()
        rule.onNodeWithText("Retries:", substring = true).performScrollTo()
        capture("details")
        screen = "first-run"
        capture(screen)
        screen = "today"
        capture("today-vault")
        state = "up-to-date"
        capture("today-up-to-date")
        rule.onNodeWithTag("today.syncChip").assertDoesNotExist()
        state = "syncing"
        capture("today-syncing")
        screen = "health"
        rule.onNodeWithText(run.line(now, false)).assertIsDisplayed()
        capture("health-syncing")
        state = "up-to-date"
        rule.onNodeWithTag("health.vaultStatusChip").assertDoesNotExist()
        capture("health-up-to-date")
        screen = "health-review"
        rule.onNodeWithTag("health.vaultStatusChip").assertTextEquals("2 to review")
            .assertHeightIsAtLeast(44.dp).assertWidthIsAtLeast(44.dp)
        capture(screen)
        screen = "health"
        state = "relay"
        capture("health-relay")
        rule.onNodeWithTag("health.vaultStatusChip").performClick()
        rule.onNodeWithTag("sync.refresh").assertIsDisplayed()
        screen = "review"
        capture("review")
        rule.onAllNodesWithText(SyncCopy.merge)[0].performClick()
        rule.onNodeWithText(SyncCopy.choiceSaved).assertIsDisplayed()
        capture("review-offline")
    }
}
