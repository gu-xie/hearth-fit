package app.hearthfit.android.ui.health

import app.hearthfit.android.platform.HistoryProgress
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.WebSocket

/** Own the progress stream only while this scan can advance. The final
 * acknowledged counts precede the close frame in OkHttp's send queue. */
internal class HistoryReporter(private val open: () -> WebSocket?) {
    private var socket: WebSocket? = null
    private var lastPercent = -1
    private var ended = false

    fun report(progress: HistoryProgress) {
        if (ended) return
        val percent = progress.completed * 100L / progress.total.coerceAtLeast(1)
        if (!progress.finished && percent <= lastPercent) return
        val stream = socket ?: open()?.also { socket = it } ?: return
        stream.send(Json.encodeToString(progress))
        lastPercent = percent.toInt()
        if (progress.finished) end()
    }

    fun end(code: Int = 1000) {
        ended = true
        socket?.close(code, null)
        socket = null
    }
}
