package app.hearthfit.android.platform

import android.app.NotificationManager
import android.content.Context
import app.hearthfit.core.RestActivityClient
import app.hearthfit.core.RestActivityRecord
import app.hearthfit.core.RestActivitySnapshot
import java.util.UUID

sealed class RestActivityClientException(message: String) : Exception(message) {
    class NotFound : RestActivityClientException("Active rest notification not found.")
    class Disabled : RestActivityClientException("Rest timer notifications are disabled.")
}

/**
 * Android counterpart to `ActivityKitRestClient`, backed by [RestTimerService]'s
 * ongoing Lock Screen & status bar live countdown notification.
 */
class RestActivityAndroidClient(
    context: Context,
) : RestActivityClient {
    private val appContext = context.applicationContext

    override val isSupported: Boolean = true

    override val areActivitiesEnabled: Boolean
        get() {
            if (!RestTimerService.hasNotificationPermission(appContext)) return false
            val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = manager.getNotificationChannel(RestTimerService.CHANNEL_ID_LIVE)
            if (channel != null && channel.importance == NotificationManager.IMPORTANCE_NONE) {
                return false
            }
            return true
        }

    override fun existingActivities(): List<RestActivityRecord> =
        RestTimerService.currentRecord?.let(::listOf) ?: emptyList()

    override suspend fun start(snapshot: RestActivitySnapshot): String {
        if (!areActivitiesEnabled) throw RestActivityClientException.Disabled()
        val id = UUID.randomUUID().toString()
        RestTimerService.startOrUpdate(appContext, id, snapshot)
        return id
    }

    override suspend fun update(id: String, snapshot: RestActivitySnapshot) {
        if (!areActivitiesEnabled) throw RestActivityClientException.Disabled()
        val current = RestTimerService.currentRecord
        if (current == null || current.id != id) {
            throw RestActivityClientException.NotFound()
        }
        RestTimerService.startOrUpdate(appContext, id, snapshot)
    }

    override suspend fun end(id: String) {
        val current = RestTimerService.currentRecord
        if (current == null || current.id == id) {
            RestTimerService.stop(appContext)
        }
    }
}

/**
 * UI-test helper mirroring iOS `DisabledRestActivityClient`.
 */
class DisabledRestActivityClient : RestActivityClient {
    override val isSupported: Boolean = true
    override val areActivitiesEnabled: Boolean = false
    override fun existingActivities(): List<RestActivityRecord> = emptyList()
    override suspend fun start(snapshot: RestActivitySnapshot): String =
        throw RestActivityClientException.Disabled()
    override suspend fun update(id: String, snapshot: RestActivitySnapshot) =
        throw RestActivityClientException.Disabled()
    override suspend fun end(id: String) = Unit
}
