package app.hearthfit.android.live

import app.hearthfit.android.BuildConfig
import app.hearthfit.core.GeminiLiveProtocol
import app.hearthfit.core.LiveError
import app.hearthfit.core.LiveException
import app.hearthfit.core.LiveSocketClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.ensureActive
import okhttp3.ConnectionSpec
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.net.URI
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

/**
 * Direct TLS WebSocket client for Gemini Live over OkHttp.
 *
 * Enforces strict host pinning to `generativelanguage.googleapis.com` over `wss://`,
 * disables HTTP and SSL redirects, disables caches and cookies, sends the API key
 * solely in the `x-goog-api-key` upgrade header, and never surfaces raw transport
 * error descriptions that could contain request details.
 */
class GeminiSocket(
    private val access: LiveAccess,
    private val endpoint: String = defaultEndpoint(),
) : LiveSocketClient {

    private val client: OkHttpClient
    private val closed = AtomicBoolean(false)
    private val openSignal = CompletableDeferred<Unit>()
    private val incoming = Channel<ByteArray>(capacity = INCOMING_CAPACITY)

    @Volatile
    private var webSocket: WebSocket? = null

    init {
        val isDebugLoopback = validateEndpoint(endpoint)
        val specs = if (isDebugLoopback) {
            listOf(ConnectionSpec.CLEARTEXT)
        } else {
            listOf(ConnectionSpec.MODERN_TLS)
        }
        client = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .cache(null)
            .cookieJar(CookieJar.NO_COOKIES)
            .connectionSpecs(specs)
            .connectTimeout(100, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .callTimeout(13, TimeUnit.MINUTES)
            .build()
    }

    override suspend fun open() {
        coroutineContext.ensureActive()
        if (closed.get()) throw LiveException(LiveError.connection)

        val apiKey = access.credential()
        val request = Request.Builder()
            .url(endpoint)
            .header(API_KEY_HEADER, apiKey)
            .build()

        val ws = client.newWebSocket(request, SocketListener())
        webSocket = ws
        if (closed.get()) {
            ws.cancel()
            throw LiveException(LiveError.connection)
        }

        try {
            openSignal.await()
            send(GeminiLiveProtocol.setup())
            val first = receive()
            if (first.setupComplete == null) {
                close()
                throw LiveException(LiveError.connection)
            }
        } catch (e: CancellationException) {
            close()
            throw e
        } catch (e: LiveException) {
            close()
            throw e
        } catch (_: Throwable) {
            close()
            throw LiveException(LiveError.connection)
        }
    }

    override suspend fun send(text: String) {
        coroutineContext.ensureActive()
        if (closed.get()) throw LiveException(LiveError.connection)
        val ws = webSocket ?: throw LiveException(LiveError.connection)
        if (ws.queueSize() > MAX_QUEUE_BYTES) {
            throw LiveException(LiveError.backlog)
        }
        val enqueued = ws.send(text)
        if (!enqueued) {
            throw LiveException(LiveError.connection)
        }
    }

    override suspend fun receive(): GeminiLiveProtocol.Event {
        coroutineContext.ensureActive()
        val payload = try {
            incoming.receive()
        } catch (e: CancellationException) {
            throw e
        } catch (e: LiveException) {
            throw e
        } catch (_: ClosedReceiveChannelException) {
            throw LiveException(LiveError.connection)
        } catch (_: Throwable) {
            throw LiveException(LiveError.connection)
        }
        coroutineContext.ensureActive()
        return try {
            GeminiLiveProtocol.decode(payload)
        } catch (e: LiveException) {
            throw e
        } catch (_: Throwable) {
            throw LiveException(LiveError.connection)
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val ws = webSocket
        webSocket = null
        openSignal.completeExceptionally(LiveException(LiveError.connection))
        incoming.close(LiveException(LiveError.connection))
        if (ws != null) {
            runCatching { ws.close(NORMAL_CLOSURE_CODE, null) }
            runCatching { ws.cancel() }
        }
        runCatching { client.dispatcher.cancelAll() }
        runCatching { client.connectionPool.evictAll() }
        runCatching { client.dispatcher.executorService.shutdown() }
    }

    private inner class SocketListener : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            openSignal.complete(Unit)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            deliverBytes(text.toByteArray(Charsets.UTF_8))
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            deliverBytes(bytes.toByteArray())
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            runCatching { webSocket.close(NORMAL_CLOSURE_CODE, null) }
            failAndClose(LiveError.connection)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            failAndClose(LiveError.connection)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            // Never propagate OkHttp throwable messages or headers.
            failAndClose(LiveError.connection)
        }

        private fun deliverBytes(bytes: ByteArray) {
            if (closed.get()) return
            if (bytes.size > MAX_MESSAGE_BYTES) {
                failAndClose(LiveError.connection)
                return
            }
            val result = incoming.trySend(bytes)
            if (!result.isSuccess) {
                failAndClose(LiveError.backlog)
            }
        }

        private fun failAndClose(error: LiveError) {
            val exception = LiveException(error)
            openSignal.completeExceptionally(exception)
            incoming.close(exception)
            if (closed.compareAndSet(false, true)) {
                val ws = webSocket
                webSocket = null
                ws?.cancel()
                runCatching { client.dispatcher.cancelAll() }
                runCatching { client.connectionPool.evictAll() }
                runCatching { client.dispatcher.executorService.shutdown() }
            }
        }
    }

    companion object {
        private const val ALLOWED_HOST = "generativelanguage.googleapis.com"
        private const val API_KEY_HEADER = "x-goog-api-key"
        private const val MAX_MESSAGE_BYTES = 1_048_576
        private const val MAX_QUEUE_BYTES = 262_144L
        private const val INCOMING_CAPACITY = 64
        private const val NORMAL_CLOSURE_CODE = 1000

        private fun defaultEndpoint(): String {
            if (BuildConfig.DEBUG && BuildConfig.DEBUG_GEMINI_LIVE_ENDPOINT.isNotBlank()) {
                return BuildConfig.DEBUG_GEMINI_LIVE_ENDPOINT
            }
            return GeminiLiveProtocol.endpoint
        }

        private fun validateEndpoint(raw: String): Boolean {
            val uri = try {
                URI(raw)
            } catch (_: Throwable) {
                throw LiveException(LiveError.connection)
            }
            if (uri.rawQuery != null || uri.rawFragment != null || uri.rawUserInfo != null) {
                throw LiveException(LiveError.connection)
            }
            if (uri.scheme == "wss" && uri.host == ALLOWED_HOST && uri.port == -1) {
                return false
            }
            if (BuildConfig.DEBUG && uri.scheme == "ws" && (uri.host == "127.0.0.1" || uri.host == "localhost")) {
                return true
            }
            throw LiveException(LiveError.connection)
        }
    }
}
