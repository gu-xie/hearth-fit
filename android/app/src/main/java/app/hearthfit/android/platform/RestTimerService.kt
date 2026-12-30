package app.hearthfit.android.platform

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.hearthfit.android.R
import app.hearthfit.core.LocalLog
import app.hearthfit.core.RestActivityCoordinator
import app.hearthfit.core.RestActivityRecord
import app.hearthfit.core.RestActivitySnapshot
import app.hearthfit.core.RestAlertCoordinator
import app.hearthfit.core.TrainingGroup
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Connects Lock Screen / status bar notification action buttons to the live
 * in-memory WorkoutStore while the app is running, mirroring iOS RestTimerIntentBridge.
 */
object RestTimerBridge {
    data class ActiveRestState(
        val sessionID: String,
        val restUntilMillis: Long?,
        val restAlertsEnabled: Boolean,
    )

    @Volatile
    var adjustRest: (suspend (seconds: Int, sessionID: String, restToken: String) -> Unit)? = null

    @Volatile
    var skipRest: (suspend (sessionID: String, restToken: String) -> Unit)? = null

    /**
     * Provides the local training log file for cold-process fallback execution if a
     * notification button is tapped before the store binds live handlers.
     */
    @Volatile
    var logFileProvider: ((Context) -> File)? = null

    /**
     * Reads the live in-memory active session's rest deadline so delayed alarms
     * can be validated without touching disk while the store is active.
     */
    @Volatile
    var activeRestProvider: (() -> ActiveRestState?)? = null

    /**
     * True while the app UI is actively visible in the foreground, suppressing
     * duplicate rest-complete heads-up banners over the active resting card.
     */
    @Volatile
    var isAppForeground: Boolean = false
}

/**
 * Foreground Service displaying Hearth Fit's ongoing Lock Screen and status bar
 * rest countdown notification with Push/Pull/Legs accent color, next lift/set/superset
 * labels, workout set progress bar, and `-15s`, `+15s`, and `Skip` action buttons.
 */
class RestTimerService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var expiryJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopForegroundCountdown()
                return START_NOT_STICKY
            }

            ACTION_START_OR_UPDATE, null -> {
                val record = currentRecord
                val snapshot = record?.snapshot
                if (snapshot == null) {
                    stopForegroundCountdown()
                    return START_NOT_STICKY
                }
                ensureLiveChannel(this)
                val now = Instant.now()
                val notification = buildLiveNotification(this, snapshot, isStale = !snapshot.restEndsAt.isAfter(now))
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        ServiceCompat.startForeground(
                            this,
                            NOTIFICATION_ID_LIVE,
                            notification,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                        )
                    } else {
                        startForeground(NOTIFICATION_ID_LIVE, notification)
                    }
                } catch (_: Throwable) {
                    postDirectNotificationIfPermitted(this, notification)
                    stopSelf()
                    return START_NOT_STICKY
                }
                isServiceRunning = true
                scheduleAutoStop(snapshot)
            }
        }
        return START_NOT_STICKY
    }

    private fun scheduleAutoStop(snapshot: RestActivitySnapshot) {
        expiryJob?.cancel()
        val remainingMillis = Duration.between(Instant.now(), snapshot.restEndsAt).toMillis()
        if (remainingMillis <= 0L) {
            stopForegroundCountdown()
            return
        }
        expiryJob = serviceScope.launch {
            delay(remainingMillis)
            val latest = currentRecord?.snapshot
            if (latest == null || !latest.restEndsAt.isAfter(Instant.now())) {
                stopForegroundCountdown()
            } else {
                scheduleAutoStop(latest)
            }
        }
    }

    private fun stopForegroundCountdown() {
        expiryJob?.cancel()
        expiryJob = null
        isServiceRunning = false
        currentRecord = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        NotificationManagerCompat.from(this).cancel(NOTIFICATION_ID_LIVE)
        stopSelf()
    }

    override fun onDestroy() {
        expiryJob?.cancel()
        isServiceRunning = false
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID_LIVE = "hearthfit_rest_live"
        const val CHANNEL_ID_ALERT = "hearthfit_rest_complete"
        const val NOTIFICATION_ID_LIVE = 4101
        const val NOTIFICATION_ID_ALERT = 4102

        const val ACTION_START_OR_UPDATE = "app.hearthfit.android.action.REST_START_OR_UPDATE"
        const val ACTION_STOP = "app.hearthfit.android.action.REST_STOP"
        const val ACTION_ADJUST_REST = "app.hearthfit.android.action.REST_ADJUST"
        const val ACTION_SKIP_REST = "app.hearthfit.android.action.REST_SKIP"
        const val ACTION_REST_ALERT_FIRED = "app.hearthfit.android.action.REST_ALERT_FIRED"

        const val EXTRA_SECONDS = "extra_seconds"
        const val EXTRA_SESSION_ID = "extra_session_id"
        const val EXTRA_REST_TOKEN = "extra_rest_token"
        const val EXTRA_ALERT_TITLE = "extra_alert_title"
        const val EXTRA_ALERT_BODY = "extra_alert_body"
        const val EXTRA_FIRE_AT_MILLIS = "extra_fire_at_millis"

        private const val DEEP_LINK_ACTIVE_WORKOUT = "hearthfit://active-workout"
        private const val REQ_CONTENT = 4200

        @Volatile
        internal var currentRecord: RestActivityRecord? = null

        @Volatile
        internal var isServiceRunning: Boolean = false

        fun accentColorFor(group: TrainingGroup, isStale: Boolean): Int {
            if (isStale) return 0xFF0A7156.toInt()
            return when (group) {
                TrainingGroup.push -> 0xFF0964BB.toInt()
                TrainingGroup.pull -> 0xFF6851B7.toInt()
                TrainingGroup.legs -> 0xFF9E511C.toInt()
                TrainingGroup.core -> 0xFF0A7156.toInt()
            }
        }

        fun ensureLiveChannel(context: Context) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val existing = manager.getNotificationChannel(CHANNEL_ID_LIVE)
            if (existing != null) return
            val channel = NotificationChannel(
                CHANNEL_ID_LIVE,
                "Active rest timer",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Ongoing Lock Screen and status bar countdown between workout sets."
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            manager.createNotificationChannel(channel)
        }

        fun ensureAlertChannel(context: Context) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val existing = manager.getNotificationChannel(CHANNEL_ID_ALERT)
            if (existing != null) return
            val channel = NotificationChannel(
                CHANNEL_ID_ALERT,
                "Rest complete alerts",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = "Notifies when your rest countdown finishes while the app is in the background."
                setShowBadge(false)
                enableVibration(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            manager.createNotificationChannel(channel)
        }

        fun activeWorkoutPendingIntent(context: Context, requestCode: Int = REQ_CONTENT): PendingIntent {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(DEEP_LINK_ACTIVE_WORKOUT)).apply {
                setPackage(context.packageName)
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return PendingIntent.getActivity(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        fun buildLiveNotification(
            context: Context,
            snapshot: RestActivitySnapshot,
            isStale: Boolean,
        ): Notification {
            val accentColor = accentColorFor(snapshot.group, isStale)
            val title = if (isStale) {
                "Rest complete · ${snapshot.nextExerciseTitle}"
            } else {
                "Rest · ${snapshot.nextExerciseTitle}"
            }
            val progressText = "${snapshot.completedSets}/${snapshot.totalSets} sets"
            val detailParts = buildList {
                add(snapshot.nextSetLabel)
                snapshot.supersetRoundLabel?.takeIf { it.isNotBlank() }?.let(::add)
            }
            val contentText = detailParts.joinToString(" · ")
            val totalSets = snapshot.totalSets.coerceAtLeast(1)
            val completedSets = snapshot.completedSets.coerceIn(0, totalSets)

            val builder = NotificationCompat.Builder(context, CHANNEL_ID_LIVE)
                .setSmallIcon(R.drawable.ic_hearth_mark)
                .setColor(accentColor)
                .setContentTitle(title)
                .setContentText(contentText)
                .setSubText(progressText)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setProgress(totalSets, completedSets, false)
                .setContentIntent(activeWorkoutPendingIntent(context))
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

            if (isStale) {
                builder.setUsesChronometer(false)
                builder.setShowWhen(false)
            } else {
                builder.setShowWhen(true)
                builder.setWhen(snapshot.restEndsAt.toEpochMilli())
                builder.setUsesChronometer(true)
                builder.setChronometerCountDown(true)

                val sessionIdStr = snapshot.sessionID.toString()
                builder.addAction(
                    0,
                    "-15s",
                    actionPendingIntent(
                        context = context,
                        action = ACTION_ADJUST_REST,
                        sessionID = sessionIdStr,
                        restToken = snapshot.restToken,
                        seconds = -15,
                    ),
                )
                builder.addAction(
                    0,
                    "+15s",
                    actionPendingIntent(
                        context = context,
                        action = ACTION_ADJUST_REST,
                        sessionID = sessionIdStr,
                        restToken = snapshot.restToken,
                        seconds = 15,
                    ),
                )
                builder.addAction(
                    0,
                    "Skip",
                    actionPendingIntent(
                        context = context,
                        action = ACTION_SKIP_REST,
                        sessionID = sessionIdStr,
                        restToken = snapshot.restToken,
                        seconds = 0,
                    ),
                )
            }

            return builder.build()
        }

        private fun actionPendingIntent(
            context: Context,
            action: String,
            sessionID: String,
            restToken: String,
            seconds: Int,
        ): PendingIntent {
            val encodedSession = Uri.encode(sessionID)
            val encodedToken = Uri.encode(restToken)
            val suffix = if (action == ACTION_ADJUST_REST) "/$seconds" else ""
            val uniqueUri = Uri.parse("hearthfit://rest-action/$action/$encodedSession/$encodedToken$suffix")
            val requestCode = if (action == ACTION_ADJUST_REST) {
                "$action:$sessionID:$restToken:$seconds".hashCode()
            } else {
                "$action:$sessionID:$restToken".hashCode()
            }
            val intent = Intent(context, RestTimerActionReceiver::class.java).apply {
                this.action = action
                data = uniqueUri
                putExtra(EXTRA_SESSION_ID, sessionID)
                putExtra(EXTRA_REST_TOKEN, restToken)
                if (action == ACTION_ADJUST_REST) {
                    putExtra(EXTRA_SECONDS, seconds)
                }
            }
            return PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_IMMUTABLE,
            )
        }

        internal fun hasNotificationPermission(context: Context): Boolean {
            if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED
                ) {
                    return false
                }
            }
            return true
        }

        internal fun postDirectNotificationIfPermitted(context: Context, notification: Notification) {
            if (!hasNotificationPermission(context)) return
            runCatching {
                NotificationManagerCompat.from(context).notify(NOTIFICATION_ID_LIVE, notification)
            }
        }

        internal fun startOrUpdate(context: Context, recordId: String, snapshot: RestActivitySnapshot) {
            val appContext = context.applicationContext
            ensureLiveChannel(appContext)
            currentRecord = RestActivityRecord(
                id = recordId,
                sessionID = snapshot.sessionID,
                snapshot = snapshot,
            )
            val isStale = !snapshot.restEndsAt.isAfter(Instant.now())
            val notification = buildLiveNotification(appContext, snapshot, isStale = isStale)
            val intent = Intent(appContext, RestTimerService::class.java).apply {
                action = ACTION_START_OR_UPDATE
            }
            try {
                if (isServiceRunning) {
                    appContext.startService(intent)
                } else {
                    ContextCompat.startForegroundService(appContext, intent)
                }
            } catch (_: Throwable) {
                // Background FGS start restriction on Android 12+: update via NotificationManager if permitted.
                postDirectNotificationIfPermitted(appContext, notification)
            }
        }

        internal fun stop(context: Context) {
            val appContext = context.applicationContext
            currentRecord = null
            NotificationManagerCompat.from(appContext).cancel(NOTIFICATION_ID_LIVE)
            if (isServiceRunning) {
                val intent = Intent(appContext, RestTimerService::class.java).apply {
                    action = ACTION_STOP
                }
                runCatching { appContext.startService(intent) }
            }
        }
    }
}

/**
 * Handles `-15s`, `+15s`, and `Skip` actions from the Lock Screen / status bar rest
 * countdown notification (with `sessionID` + `restToken` staleness checks) as well as
 * scheduled rest-complete alerts delivered by `AlarmManager`.
 */
class RestTimerActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val appContext = context.applicationContext

        when (action) {
            RestTimerService.ACTION_ADJUST_REST -> {
                val seconds = intent.getIntExtra(RestTimerService.EXTRA_SECONDS, 0)
                val sessionID = intent.getStringExtra(RestTimerService.EXTRA_SESSION_ID).orEmpty()
                val restToken = intent.getStringExtra(RestTimerService.EXTRA_REST_TOKEN).orEmpty()
                if (seconds !in ALLOWED_ADJUSTMENT_SECONDS || sessionID.isBlank() || restToken.isBlank()) return
                if (isStaleAgainstActiveRecord(sessionID, restToken)) return

                val pendingResult = goAsync()
                receiverScope.launch {
                    try {
                        val liveHandler = RestTimerBridge.adjustRest
                        if (liveHandler != null) {
                            liveHandler(seconds, sessionID, restToken)
                        } else {
                            performColdFallback(
                                context = appContext,
                                sessionID = sessionID,
                                restToken = restToken,
                                seconds = seconds,
                                skip = false,
                            )
                        }
                    } finally {
                        pendingResult.finish()
                    }
                }
            }

            RestTimerService.ACTION_SKIP_REST -> {
                val sessionID = intent.getStringExtra(RestTimerService.EXTRA_SESSION_ID).orEmpty()
                val restToken = intent.getStringExtra(RestTimerService.EXTRA_REST_TOKEN).orEmpty()
                if (sessionID.isBlank() || restToken.isBlank()) return
                if (isStaleAgainstActiveRecord(sessionID, restToken)) return

                val pendingResult = goAsync()
                receiverScope.launch {
                    try {
                        val liveHandler = RestTimerBridge.skipRest
                        if (liveHandler != null) {
                            liveHandler(sessionID, restToken)
                        } else {
                            performColdFallback(
                                context = appContext,
                                sessionID = sessionID,
                                restToken = restToken,
                                seconds = 0,
                                skip = true,
                            )
                        }
                    } finally {
                        pendingResult.finish()
                    }
                }
            }

            RestTimerService.ACTION_REST_ALERT_FIRED -> {
                handleRestComplete(appContext, intent)
            }
        }
    }

    private fun isStaleAgainstActiveRecord(sessionID: String, restToken: String): Boolean {
        val activeSnapshot = RestTimerService.currentRecord?.snapshot ?: return false
        return !activeSnapshot.sessionID.toString().equals(sessionID, ignoreCase = true) ||
            activeSnapshot.restToken != restToken
    }

    private suspend fun performColdFallback(
        context: Context,
        sessionID: String,
        restToken: String,
        seconds: Int,
        skip: Boolean,
    ) {
        val now = Instant.now()
        val file = RestTimerBridge.logFileProvider?.invoke(context)
            ?: File(context.filesDir, "HearthFit/training.json")
        val localLog = LocalLog(file)
        val current = runCatching { localLog.load() }.getOrNull() ?: return
        val active = current.active ?: return
        if (!active.id.toString().equals(sessionID, ignoreCase = true) || active.currentRestToken != restToken) return

        val updated = runCatching {
            localLog.commit(current) { log ->
                if (skip) log.skippingRest() else log.adjustingRest(seconds, now)
            }
        }.getOrNull() ?: return

        val activityCoordinator = RestActivityCoordinator(client = RestActivityAndroidClient(context))
        val alertCoordinator = RestAlertCoordinator(client = RestAlertAndroidClient(context))
        activityCoordinator.reconcile(updated.active, now)
        alertCoordinator.reconcile(
            session = updated.active,
            enabled = updated.effectiveRestAlertsEnabled,
            at = now,
            requestPermissionIfNeeded = false,
        )
        activityCoordinator.flush()
        alertCoordinator.flush()
    }

    private fun handleRestComplete(context: Context, intent: Intent) {
        val sessionID = intent.getStringExtra(RestTimerService.EXTRA_SESSION_ID).orEmpty()
        val fireAtMillis = intent.getLongExtra(RestTimerService.EXTRA_FIRE_AT_MILLIS, Long.MIN_VALUE)
        if (sessionID.isBlank() || fireAtMillis == Long.MIN_VALUE) return

        // 1) Verify persisted alarm record still matches (ignore alarms cleared by
        //    Skip/Undo/Finish or replaced by a newer rest/extension).
        if (!RestAlertAndroidClient.matchesScheduledAlarm(context, sessionID, fireAtMillis)) {
            return
        }

        // Suppress duplicate foreground banners over the active resting card.
        if (RestTimerBridge.isAppForeground) {
            RestAlertAndroidClient.consumeScheduledAlarmIfMatches(context, sessionID, fireAtMillis)
            return
        }
        if (!RestTimerService.hasNotificationPermission(context)) return

        // 2) Verify against live WorkoutStore or persisted LocalLog that the session still
        //    has an active rest matching this exact alarm's deadline (within 5 seconds).
        val liveProvider = RestTimerBridge.activeRestProvider
        if (liveProvider != null) {
            val state = liveProvider()
            if (!isLiveRestStillEligible(state, sessionID, fireAtMillis)) {
                if (state == null || !state.restAlertsEnabled || state.restUntilMillis == null) {
                    RestAlertAndroidClient.consumeScheduledAlarmIfMatches(context, sessionID, fireAtMillis)
                }
                return
            }
            postRestCompleteNotification(context, intent, sessionID, fireAtMillis)
            return
        }

        val pendingResult = goAsync()
        receiverScope.launch(Dispatchers.IO) {
            try {
                if (!RestAlertAndroidClient.matchesScheduledAlarm(context, sessionID, fireAtMillis)) {
                    return@launch
                }
                val file = RestTimerBridge.logFileProvider?.invoke(context)
                    ?: File(context.filesDir, "HearthFit/training.json")
                val loaded = runCatching { LocalLog(file).load() }.getOrNull() ?: return@launch
                val state = loaded.active?.let { active ->
                    RestTimerBridge.ActiveRestState(
                        sessionID = active.id.toString(),
                        restUntilMillis = active.restUntil?.toEpochMilli(),
                        restAlertsEnabled = loaded.effectiveRestAlertsEnabled,
                    )
                }
                if (!isLiveRestStillEligible(state, sessionID, fireAtMillis)) {
                    if (state == null || !state.restAlertsEnabled || state.restUntilMillis == null) {
                        RestAlertAndroidClient.consumeScheduledAlarmIfMatches(context, sessionID, fireAtMillis)
                    }
                    return@launch
                }
                postRestCompleteNotification(context, intent, sessionID, fireAtMillis)
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun isLiveRestStillEligible(
        state: RestTimerBridge.ActiveRestState?,
        expectedSessionID: String,
        expectedFireAtMillis: Long,
        nowMillis: Long = System.currentTimeMillis(),
    ): Boolean {
        if (state == null) return false
        if (!state.restAlertsEnabled) return false
        if (!state.sessionID.equals(expectedSessionID, ignoreCase = true)) return false
        val restUntilMillis = state.restUntilMillis ?: return false
        if (kotlin.math.abs(restUntilMillis - expectedFireAtMillis) > 5_000L) return false
        if (restUntilMillis > nowMillis + 5_000L) return false
        return true
    }

    private fun postRestCompleteNotification(
        context: Context,
        intent: Intent,
        sessionID: String,
        fireAtMillis: Long,
    ) {
        // 3) Atomically clear the persisted alarm record once posted (idempotent delivery).
        if (!RestAlertAndroidClient.consumeScheduledAlarmIfMatches(context, sessionID, fireAtMillis)) {
            return
        }

        val title = intent.getStringExtra(RestTimerService.EXTRA_ALERT_TITLE)?.takeIf { it.isNotBlank() }
            ?: "Rest complete"
        val body = intent.getStringExtra(RestTimerService.EXTRA_ALERT_BODY).orEmpty()

        RestTimerService.ensureAlertChannel(context)
        val notification = NotificationCompat.Builder(context, RestTimerService.CHANNEL_ID_ALERT)
            .setSmallIcon(R.drawable.ic_hearth_mark)
            .setColor(0xFF0A7156.toInt())
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setContentIntent(RestTimerService.activeWorkoutPendingIntent(context, requestCode = REQ_ALERT_OPEN))
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(RestTimerService.NOTIFICATION_ID_ALERT, notification)
        }
    }

    companion object {
        private val ALLOWED_ADJUSTMENT_SECONDS = setOf(-15, 15)
        private const val REQ_ALERT_OPEN = 4210
        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    }
}
