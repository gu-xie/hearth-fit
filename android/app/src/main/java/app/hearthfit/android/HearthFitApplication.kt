package app.hearthfit.android

import android.app.Application
import android.content.Intent
import app.hearthfit.android.live.LiveAccess
import app.hearthfit.android.ui.health.HealthSession
import app.hearthfit.android.platform.DisabledRestActivityClient
import app.hearthfit.android.platform.FixtureHealthClient
import app.hearthfit.android.platform.HealthConnectAdapter
import app.hearthfit.android.platform.MorningNotificationScheduler
import app.hearthfit.android.platform.RestActivityAndroidClient
import app.hearthfit.android.platform.RestAlertAndroidClient
import app.hearthfit.android.platform.RestTimerBridge
import app.hearthfit.core.LocalLog
import app.hearthfit.core.RestActivityClient
import app.hearthfit.core.RestAlertClient
import app.hearthfit.core.WorkoutHealthClient
import app.hearthfit.core.WorkoutStore
import java.io.File
import java.util.UUID

class HearthFitApplication : Application() {

    internal val healthSession by lazy {
        HealthSession(File(noBackupFilesDir, "health/decisions-v1.json"))
    }

    lateinit var healthConnectAdapter: HealthConnectAdapter
        private set

    lateinit var restActivityClient: RestActivityAndroidClient
        private set

    lateinit var restAlertClient: RestAlertAndroidClient
        private set

    @Volatile
    lateinit var liveAccess: LiveAccess
        private set

    @Volatile
    lateinit var store: WorkoutStore
        private set

    @Volatile
    private var activeLogFile: File = File("")

    @Volatile
    private var activeTestSignature: String? = null

    override fun onCreate() {
        super.onCreate()
        healthConnectAdapter = HealthConnectAdapter(this)
        restActivityClient = RestActivityAndroidClient(this)
        restAlertClient = RestAlertAndroidClient(this)
        activeLogFile = defaultLogFile()
        liveAccess = LiveAccess(this)
        store = WorkoutStore(
            file = LocalLog(activeLogFile),
            healthClient = healthConnectAdapter,
            restActivityClient = restActivityClient,
            restAlertClient = restAlertClient,
        )
        wireRestTimerBridge()
        runCatching { MorningNotificationScheduler.create(this).rescheduleIfEnabled() }
    }

    /**
     * Applies isolated UI-test launch extras in debug builds only.
     * Preserves the existing store across configuration changes when the launch signature matches.
     */
    fun configureForLaunchIntent(intent: Intent?) {
        if (!BuildConfig.DEBUG || intent == null) return

        val rawTestKey = intent.getStringExtra(EXTRA_UI_TEST_STORE)
        val validTestKey = rawTestKey?.takeIf { runCatching { UUID.fromString(it) }.isSuccess }
        val healthMode = intent.getStringExtra(EXTRA_TEST_HEALTH)
        val liveActivityMode = intent.getStringExtra(EXTRA_TEST_LIVE_ACTIVITY)
        val restAlertsMode = intent.getStringExtra(EXTRA_TEST_REST_ALERTS)

        if (validTestKey == null && liveActivityMode != "disabled") return

        val signature = listOf(
            validTestKey.orEmpty(),
            healthMode.orEmpty(),
            liveActivityMode.orEmpty(),
            restAlertsMode.orEmpty(),
        ).joinToString("|")
        if (signature == activeTestSignature) return

        val logFile = if (validTestKey != null) {
            File(filesDir, "UITests/$validTestKey.json")
        } else {
            defaultLogFile()
        }

        val resolvedLiveAccess = if (validTestKey != null) {
            LiveAccess(this, account = "uitest-$validTestKey")
        } else {
            LiveAccess(this)
        }

        val resolvedHealthClient: WorkoutHealthClient? = if (validTestKey != null) {
            when (healthMode) {
                "fixture" -> FixtureHealthClient()
                "fixture-core" -> FixtureHealthClient.coreFixture()
                "real", "emulator" -> healthConnectAdapter
                else -> null
            }
        } else {
            healthConnectAdapter
        }

        val resolvedRestActivityClient: RestActivityClient = if (liveActivityMode == "disabled") {
            DisabledRestActivityClient()
        } else {
            restActivityClient
        }

        val resolvedRestAlertClient: RestAlertClient? = if (validTestKey != null) {
            if (restAlertsMode == "enabled" || restAlertsMode == "emulator") {
                restAlertClient
            } else {
                null
            }
        } else {
            restAlertClient
        }

        activeTestSignature = signature
        activeLogFile = logFile
        liveAccess = resolvedLiveAccess
        store = WorkoutStore(
            file = LocalLog(logFile),
            healthClient = resolvedHealthClient,
            restActivityClient = resolvedRestActivityClient,
            restAlertClient = resolvedRestAlertClient,
        )
        wireRestTimerBridge()
        runCatching { MorningNotificationScheduler.create(this).rescheduleIfEnabled() }
    }

    /**
     * Allows instrumented UI tests to inject custom isolated store and live-access instances.
     */
    fun overrideForTesting(
        testStore: WorkoutStore,
        testLiveAccess: LiveAccess = liveAccess,
        signature: String = "manual-${UUID.randomUUID()}",
    ) {
        if (!BuildConfig.DEBUG) return
        activeTestSignature = signature
        activeLogFile = testStore.logFile
        liveAccess = testLiveAccess
        store = testStore
        wireRestTimerBridge()
        runCatching { MorningNotificationScheduler.create(this).rescheduleIfEnabled() }
    }

    private fun defaultLogFile(): File = File(filesDir, "HearthFit/training.json")

    private fun wireRestTimerBridge() {
        RestTimerBridge.logFileProvider = { activeLogFile }
        RestTimerBridge.activeRestProvider = {
            if (store.loadFailed) {
                null
            } else {
                store.log.active?.let { active ->
                    RestTimerBridge.ActiveRestState(
                        sessionID = active.id.toString(),
                        restUntilMillis = active.restUntil?.toEpochMilli(),
                        restAlertsEnabled = store.log.effectiveRestAlertsEnabled,
                    )
                }
            }
        }
        RestTimerBridge.adjustRest = { seconds, sessionID, restToken ->
            store.adjustRestFromIntent(by = seconds, sessionID = sessionID, restToken = restToken)
        }
        RestTimerBridge.skipRest = { sessionID, restToken ->
            store.skipRestFromIntent(sessionID = sessionID, restToken = restToken)
        }
    }

    companion object {
        const val EXTRA_UI_TEST_STORE = "HEARTH_UI_TEST_STORE"
        const val EXTRA_TEST_HEALTH = "HEARTH_TEST_HEALTH"
        const val EXTRA_TEST_LIVE_ACTIVITY = "HEARTH_TEST_LIVE_ACTIVITY"
        const val EXTRA_TEST_REST_ALERTS = "HEARTH_TEST_REST_ALERTS"
        const val EXTRA_TEST_APPEARANCE = "HEARTH_TEST_APPEARANCE"
    }
}
