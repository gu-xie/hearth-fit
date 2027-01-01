package app.hearthfit.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID

enum class LiveError(val errorDescription: String) {
    locked("Unlock this device and check the key in Live Coach settings."),
    vaultCacheExpired("Reconnect to your Mac vault to use Live Coach."),
    permission("Allow microphone access for Hearth Fit in Settings to talk."),
    audio("Audio is unavailable. Check the microphone and headphones, then try again."),
    connection("Couldn’t reach Gemini Live. Check your connection, API key, project billing and quota."),
    timeout("Gemini didn’t finish connecting. Your microphone is off."),
    idle("Live ended after 90 seconds without speech."),
    expired("Live reached its time limit. Start a new conversation to continue."),
    interrupted("Live stopped when the audio route changed or another app needed the microphone."),
    backlog("The connection fell behind. Check the numbers and try again."),
}

class LiveException(val error: LiveError) : Exception(error.errorDescription)

/**
 * Platform-agnostic WebSocket boundary for Gemini Live.
 * Android implements this with OkHttp WebSocket; JVM tests can mock it directly.
 */
interface LiveSocketClient {
    suspend fun open()
    suspend fun send(text: String)
    suspend fun receive(): GeminiLiveProtocol.Event
    fun close()
}

/**
 * Platform-agnostic full-duplex audio boundary (16 kHz PCM16 mic capture, 24 kHz PCM16 playback).
 * Android implements this with AudioRecord + AudioTrack; JVM tests can mock it with synthetic PCM.
 */
interface LiveAudioClient {
    fun start(): Flow<ByteArray>
    fun play(data: ByteArray)
    fun interruptPlayback()
    fun stop()
}

typealias CoachSocket = LiveSocketClient
typealias CoachAudioDevice = LiveAudioClient

/**
 * Platform boundaries for testing permission, connect and stop races with
 * synthetic audio. Only the Android app layer has access to the personal key.
 */
data class CoachServices(
    val available: () -> Boolean,
    val permission: suspend () -> Boolean,
    val connect: () -> LiveSocketClient,
    val microphone: () -> LiveAudioClient,
)

class LiveConversation(
    val review: CoachReview,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val monotonicMillis: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    enum class State { off, permission, connecting, listening }

    data class Snapshot(
        val state: State = State.off,
        val heard: String = "",
        val reply: String = "",
        val failure: LiveError? = null,
    ) {
        val running: Boolean get() = state != State.off
    }

    private val lock = Any()
    private val _snapshot = MutableStateFlow(Snapshot())
    val snapshot: StateFlow<Snapshot> = _snapshot.asStateFlow()

    val state: State get() = _snapshot.value.state
    val heard: String get() = _snapshot.value.heard
    val reply: String get() = _snapshot.value.reply
    val failure: LiveError? get() = _snapshot.value.failure
    val running: Boolean get() = state != State.off

    private var generation: UUID = UUID.randomUUID()
    private var connectionJob: Job? = null
    private var sendingJob: Job? = null
    private var deadlineJob: Job? = null
    private var socket: LiveSocketClient? = null
    private var audio: LiveAudioClient? = null
    private var calls = GeminiLiveProtocol.CallGate()
    private var lastSpeechMs: Long = monotonicMillis()
    private var nextTurn: Boolean = false

    fun start(services: CoachServices) {
        val token: UUID
        synchronized(lock) {
            if (running ||
                !services.available() ||
                review.store.log.strengthProfile?.age == StrengthProfile.AgeBand.under18
            ) {
                return
            }
            calls = GeminiLiveProtocol.CallGate()
            nextTurn = false
            _snapshot.value = Snapshot(state = State.permission, heard = "", reply = "", failure = null)
            token = generation
        }

        val job = scope.launch {
            if (!isCurrent(token) || !isActive) return@launch
            val allowed = try {
                services.permission()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                false
            }
            if (!isCurrent(token)) return@launch
            if (!allowed) {
                stop(LiveError.permission)
                return@launch
            }
            // The system permission alert may briefly leave the app inactive.
            for (attempt in 0 until 15) {
                if (services.available()) break
                delay(100L)
                if (!isCurrent(token)) return@launch
            }
            if (!services.available()) {
                stop()
                return@launch
            }

            synchronized(lock) {
                if (generation != token) return@launch
                _snapshot.value = _snapshot.value.copy(state = State.connecting)
            }

            val connectDeadline = scope.launch {
                delay(CONNECT_TIMEOUT_MS)
                val timedOut = synchronized(lock) {
                    generation == token && _snapshot.value.state == State.connecting
                }
                if (timedOut) {
                    stop(LiveError.timeout)
                }
            }
            synchronized(lock) {
                if (generation != token) {
                    connectDeadline.cancel()
                    return@launch
                }
                deadlineJob?.cancel()
                deadlineJob = connectDeadline
            }

            try {
                val client = services.connect()
                val attachedSocket = synchronized(lock) {
                    if (generation != token) {
                        false
                    } else {
                        socket = client
                        true
                    }
                }
                if (!attachedSocket) {
                    client.close()
                    return@launch
                }

                client.open()
                if (!isCurrent(token) || !isActive) return@launch
                if (!services.available() ||
                    review.store.log.strengthProfile?.age == StrengthProfile.AgeBand.under18
                ) {
                    stop()
                    return@launch
                }

                val device = services.microphone()
                val attachedAudio = synchronized(lock) {
                    if (generation != token) {
                        false
                    } else {
                        audio = device
                        true
                    }
                }
                if (!attachedAudio) {
                    device.stop()
                    return@launch
                }

                val frames = device.start()
                synchronized(lock) {
                    if (generation != token) return@launch
                    _snapshot.value = _snapshot.value.copy(state = State.listening)
                }
                limitDuration(token)

                val sendTask = scope.launch {
                    try {
                        frames.collect { frame ->
                            if (!isCurrent(token) || !isActive) return@collect
                            if (!services.available()) {
                                stop()
                                return@collect
                            }
                            client.send(GeminiLiveProtocol.audio(frame))
                        }
                        if (isCurrent(token)) {
                            stop(LiveError.audio)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        if (isCurrent(token)) {
                            stop((e as? LiveException)?.error ?: LiveError.connection)
                        }
                    }
                }
                synchronized(lock) {
                    if (generation != token) {
                        sendTask.cancel()
                        return@launch
                    }
                    sendingJob = sendTask
                }

                while (isActive) {
                    val event = client.receive()
                    if (!isCurrent(token) || !isActive) return@launch
                    val response = handle(event, token)
                    if (response != null) {
                        if (!isCurrent(token) || !isActive) return@launch
                        client.send(response)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (isCurrent(token)) {
                    // A provider or networking error may include request details.
                    // Never surface or log its underlying description.
                    stop((e as? LiveException)?.error ?: LiveError.connection)
                }
            }
        }

        synchronized(lock) {
            if (generation != token) {
                job.cancel()
            } else {
                connectionJob = job
            }
        }
    }

    private fun isCurrent(token: UUID): Boolean = synchronized(lock) { generation == token }

    private fun limitDuration(token: UUID) {
        val startMs = monotonicMillis()
        synchronized(lock) {
            deadlineJob?.cancel()
            lastSpeechMs = startMs
        }
        val task = scope.launch {
            while (isActive) {
                delay(1_000L)
                val action: LiveError? = synchronized(lock) {
                    if (generation != token) return@launch
                    val nowMs = monotonicMillis()
                    when {
                        nowMs - startMs >= MAX_SESSION_MS -> LiveError.expired
                        nowMs - lastSpeechMs >= MAX_IDLE_MS -> LiveError.idle
                        else -> null
                    }
                }
                if (action != null) {
                    stop(action)
                    return@launch
                }
            }
        }
        synchronized(lock) {
            if (generation != token) {
                task.cancel()
            } else {
                deadlineJob = task
            }
        }
    }

    private fun handle(event: GeminiLiveProtocol.Event, token: UUID): String? {
        event.toolCallCancellation?.ids?.let { ids ->
            synchronized(lock) {
                if (generation != token) return null
                calls.cancel(ids)
            }
            review.cancel(ids)
        }

        event.serverContent?.let { content ->
            var shouldInterrupt = false
            val audioChunks = mutableListOf<ByteArray>()
            synchronized(lock) {
                if (generation != token) return null
                var currentHeard = _snapshot.value.heard
                var currentReply = _snapshot.value.reply

                if (content.interrupted == true) {
                    shouldInterrupt = true
                    currentReply = ""
                    nextTurn = true
                }
                val inputText = content.inputTranscription?.text
                if (!inputText.isNullOrEmpty()) {
                    if (nextTurn) {
                        currentHeard = ""
                        currentReply = ""
                        nextTurn = false
                    }
                    currentHeard = (currentHeard + inputText).takeLast(TRANSCRIPT_LIMIT)
                    lastSpeechMs = monotonicMillis()
                }
                if (content.interrupted != true) {
                    content.outputTranscription?.text?.let { text ->
                        currentReply = (currentReply + text).takeLast(TRANSCRIPT_LIMIT)
                    }
                    for (part in content.modelTurn?.parts ?: emptyList()) {
                        val blob = part.inlineData ?: continue
                        val mime = blob.mimeType.lowercase(Locale.ROOT).replace(" ", "")
                        if (mime == "audio/pcm;rate=24000" || mime == "audio/pcm") {
                            audioChunks.add(blob.data)
                        }
                    }
                }
                if (content.turnComplete == true) {
                    nextTurn = true
                }
                _snapshot.value = _snapshot.value.copy(heard = currentHeard, reply = currentReply)
            }
            val currentAudio = synchronized(lock) { if (generation == token) audio else null }
            if (shouldInterrupt) {
                currentAudio?.interruptPlayback()
            }
            for (chunk in audioChunks) {
                currentAudio?.play(chunk)
            }
        }

        val requests = event.toolCall?.functionCalls
        if (requests.isNullOrEmpty()) return null

        val results = mutableListOf<Pair<GeminiLiveProtocol.Call, GeminiLiveProtocol.Result>>()
        for (call in requests) {
            val accepted = synchronized(lock) {
                if (generation != token) return null
                calls.accept(call)
            }
            val result = if (!accepted) {
                GeminiLiveProtocol.Result.duplicate
            } else if (requests.size == 1 && call.command != null) {
                synchronized(lock) { lastSpeechMs = monotonicMillis() }
                review.propose(call.command, callID = call.id)
            } else {
                review.discard()
                review.notice = "Try one request at a time and say the numbers again."
                GeminiLiveProtocol.Result.unavailable
            }
            results.add(call to result)
        }
        return GeminiLiveProtocol.response(results)
    }

    fun stop(reason: LiveError? = null) {
        val prevDeadline: Job?
        val prevSending: Job?
        val prevConnection: Job?
        val prevAudio: LiveAudioClient?
        val prevSocket: LiveSocketClient?
        synchronized(lock) {
            generation = UUID.randomUUID()
            prevDeadline = deadlineJob
            prevSending = sendingJob
            prevConnection = connectionJob
            prevAudio = audio
            prevSocket = socket
            deadlineJob = null
            sendingJob = null
            connectionJob = null
            audio = null
            socket = null
            nextTurn = false
            _snapshot.value = Snapshot(
                state = State.off,
                heard = "",
                reply = "",
                failure = reason,
            )
        }
        prevDeadline?.cancel()
        prevSending?.cancel()
        prevConnection?.cancel()
        prevAudio?.stop()
        prevSocket?.close()
    }

    companion object {
        const val CONNECT_TIMEOUT_MS: Long = 15_000L
        const val MAX_IDLE_MS: Long = 90_000L
        const val MAX_SESSION_MS: Long = 720_000L
        const val TRANSCRIPT_LIMIT: Int = 340
    }
}
