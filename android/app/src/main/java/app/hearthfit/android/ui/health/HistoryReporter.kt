package app.hearthfit.android.ui.health

import app.hearthfit.android.platform.HistoryProgress
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.WebSocket

// The Worker accepts only these application close codes. Never send an
// exception message, provider detail or identifier in the close frame.
internal object HistoryEnd {
    const val CANCELLED = 4001
    const val SUPERSEDED = 4002
    const val INCOMPLETE = 4100
    const val REPORT_FAILED = 4110

    fun description(code: Int) = when (code) {
        1000 -> SyncCopy.lastImportFinished
        CANCELLED -> SyncCopy.lastImportCancelled
        SUPERSEDED -> SyncCopy.lastImportReplaced
        else -> SyncCopy.lastImportError(code.toString())
    }

    fun failure(error: Throwable): Int = when (error) {
        is CancellationException -> CANCELLED
        is VaultSyncRevokedException -> 4102
        is VaultOfflineException -> 4103
        is SecurityException -> 4104
        is VaultHttpException -> http(error.status)
        is VaultSyncRoutingException -> http(error.statusCode)
        is VaultProtocolException -> 4108
        is IOException -> 4101
        is IllegalArgumentException -> 4106
        else -> 4109
    }

    private fun http(status: Int) = if (status in 400..599) 4000 + status else 4105
}

/** Own the progress stream only while this scan can advance. The final
 * acknowledged counts precede the close frame in OkHttp's send queue. */
internal class HistoryReporter(private val open: () -> WebSocket?) {
    private var socket: WebSocket? = null
    private var lastPercent = -1
    var outcome: Int? = null
        private set

    fun report(progress: HistoryProgress) {
        if (outcome != null) return
        val percent = progress.completed * 100L / progress.total.coerceAtLeast(1)
        if (!progress.finished && percent <= lastPercent) return
        val stream = socket ?: open()?.also { socket = it } ?: return
        if (!stream.send(Json.encodeToString(progress))) return end(HistoryEnd.REPORT_FAILED)
        lastPercent = percent.toInt()
        if (progress.finished) end(1000)
    }

    fun end(code: Int) {
        if (outcome != null) return
        outcome = code
        socket?.close(code, null)
        socket = null
    }
}
