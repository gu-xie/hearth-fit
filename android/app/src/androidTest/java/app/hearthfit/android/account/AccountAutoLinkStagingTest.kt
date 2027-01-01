package app.hearthfit.android.account

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.hearthfit.android.BuildConfig
import app.hearthfit.android.HearthFitApplication
import app.hearthfit.android.MainActivity
import app.hearthfit.android.ui.health.TrainingSyncTrigger
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Opt-in, clean emulator only. Intercept only the external browser launch.
 * The local fixture supplies a synthetic single-use callback bound to the real
 * challenge. Exchange, encryption, enrollment, persistence and sync are real.
 */
@RunWith(AndroidJUnit4::class)
class AccountAutoLinkStagingTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val fixture = UUID.fromString("00000000-0000-4000-8000-000000000025")
    private val http = OkHttpClient.Builder()
        .followRedirects(false)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private fun helper(path: String, body: String): String {
        val request = Request.Builder()
            .url("http://127.0.0.1:8766/$path")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        return http.newCall(request).execute().use {
            check(it.isSuccessful) { "Staging fixture $path failed (${it.code})" }
            it.body?.string().orEmpty()
        }
    }

    private fun tap(tag: String) {
        compose.waitUntil(15_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
        val node = compose.onNodeWithTag(tag)
        if (tag.startsWith("settings.") || tag.startsWith("account.")) node.performScrollTo()
        node.performClick()
    }

    @Test
    fun googleToFirstSyncedWorkoutWithoutTyping() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("hearthStaging") == "true")
        val order = args.getString("hearthCase", "A")
        check(order in listOf("A", "B", "C", "E"))
        check(BuildConfig.APPLICATION_ID == "app.hearthfit.android.staginggate")
        check(BuildConfig.DEBUG && BuildConfig.ACCOUNT_CONTROL_PLANE_URL.trimEnd('/') == STAGING)
        val app = ApplicationProvider.getApplicationContext<HearthFitApplication>()
        check(app.accountControlPlaneClient.base.toString() == "$STAGING/")
        check(app.accountSessionStore.loadSessionOrNull() == null && app.vaultCredentialsStore.loadOrNull() == null)
        check(app.store.log.history.isEmpty() && app.onboardingStore.current.shouldPresentOnboarding)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        var localWorkout: UUID? = null
        if (order != "A") {
            instrumentation.runOnMainSync {
                if (order != "E") {
                    app.onboardingStore.chooseOffline()
                    app.onboardingStore.completeOnboarding()
                }
                check(app.store.applyFreshInstallDefaults())
                check(app.store.quickLogSet(reps = 7))
                app.store.end()
                localWorkout = app.store.log.history.single().id
            }
        }

        val starts = LinkedBlockingQueue<Uri>()
        val browser = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_VIEW || intent.data?.scheme != "https") return null
                starts.offer(requireNotNull(intent.data))
                return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
        instrumentation.addMonitor(browser)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                if (order != "A") {
                    tap("today.settings")
                    tap("settings.vaultAccount")
                }
                compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)
                val started = SystemClock.elapsedRealtime()
                tap(if (order == "A") "onboarding.choice.google" else "account.signInGoogle")
                val start = checkNotNull(starts.poll(10, TimeUnit.SECONDS))
                check(start.toString().startsWith("$STAGING/api/v1/auth/mobile/start?"))
                check(start.getQueryParameter("code_challenge_method") == "S256")
                val result = helper("callback", JSONObject().put("start_url", start.toString()).toString())
                val callback = Uri.parse(JSONObject(result).getString("callback_url"))
                check(AccountConnectionManager.isAuthCallbackUri(callback))
                scenario.onActivity { activity ->
                    activity.startActivity(Intent(Intent.ACTION_VIEW, callback, activity, MainActivity::class.java))
                }
                val manager = app.accountConnectionManager
                val linkStart = if (order == "B") {
                    compose.waitUntil(30_000) {
                        manager.state.value.phase is AccountPairingPhase.NoVaultLinked
                    }
                    compose.onNodeWithTag("account.noVaultLinked").assertExists()
                    check(app.store.log.history.any { it.id == localWorkout })
                    helper("register-vault", "")
                    SystemClock.elapsedRealtime()
                } else started
                compose.waitUntil(60_000) {
                    manager.state.value.isPaired && app.trainingSyncController.lastSyncedAt.value != null
                }
                check(SystemClock.elapsedRealtime() - linkStart <= 60_000)
                compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)
                val linked = checkNotNull(app.vaultCredentialsStore.loadOrNull())
                assertEquals("$STAGING/phone", linked.baseUrl)
                check(!app.vaultCredentialsStore.file.readText().contains("://"))
                fun checkHistory() {
                    val sessions = app.store.log.history
                    val remote = checkNotNull(sessions.singleOrNull { it.id == fixture }) {
                        "Expected the staging vault workout exactly once after encrypted sync"
                    }
                    val set = remote.completed.single()
                    check(set.actual.load == 185.0 && set.actual.reps == 8 && remote.plan.gym.name == "Staging Rack")
                    localWorkout?.let { id ->
                        check(sessions.singleOrNull { it.id == id }?.completed?.singleOrNull()?.actual?.reps == 7) {
                            "Expected the local workout exactly once after encrypted sync"
                        }
                    }
                }
                checkHistory()
                // Exercise the previous install's exact persisted data shape, then
                // reload it and prove a second sync works with unchanged credentials.
                val disk = app.vaultCredentialsStore.file
                val previous = JSONObject(disk.readText()).apply {
                    remove("account_vault_id")
                    put("base_url", "https://obsolete.invalid")
                }
                disk.writeText(previous.toString())
                val upgraded = checkNotNull(app.vaultCredentialsStore.loadOrNull())
                check(upgraded.deviceId == linked.deviceId && upgraded.deviceToken == linked.deviceToken)
                check(upgraded.vaultPublicKeyHex == linked.vaultPublicKeyHex)
                check(!disk.readText().contains("://"))
                scenario.onActivity { app.configureVaultCredentials(upgraded) }
                scenario.recreate()
                val sync = app.trainingSyncController
                runBlocking { sync.syncNow(TrainingSyncTrigger.ForegroundResume).getOrThrow() }
                assertTrue(sync.lastSyncedRevision.value > 0)
                checkHistory()
                check(starts.isEmpty())
            }
        } finally {
            instrumentation.removeMonitor(browser)
        }
    }

    private companion object {
        const val STAGING = "https://staging-app.hearthfit.app"
    }
}
