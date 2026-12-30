package app.hearthfit.android.live

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import androidx.core.content.ContextCompat
import app.hearthfit.core.LiveAudioClient
import app.hearthfit.core.LiveError
import app.hearthfit.core.LiveException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Full-duplex Android voice audio device for Gemini Live:
 * - Captures 16 kHz mono PCM16 via [AudioRecord] with hardware echo cancellation.
 * - Plays 24 kHz mono PCM16 via [AudioTrack] with immediate pause/flush/stop on server interruption.
 * - Requests transient exclusive voice audio focus and halts cleanly on focus loss or noisy route change.
 */
class CoachAudio(
    context: Context,
    private val onInterrupted: (() -> Unit)? = null,
) : LiveAudioClient {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val stateLock = Any()
    private val trackLock = Any()
    private val running = AtomicBoolean(false)
    private val generation = AtomicInteger(0)
    private val pendingBytes = AtomicInteger(0)

    private var audioRecord: AudioRecord? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var audioTrack: AudioTrack? = null
    private var captureChannel: Channel<ByteArray>? = null
    private var captureThread: Thread? = null
    private var playbackThread: Thread? = null
    private val playbackQueue = LinkedBlockingQueue<PlaybackChunk>()

    private var focusRequest: AudioFocusRequest? = null
    private var ownsFocus = false
    private var previousAudioMode: Int? = null
    private var noisyReceiverRegistered = false

    private data class PlaybackChunk(
        val token: Int,
        val pcm: ByteArray,
    )

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> handleInterruption()
        }
    }

    private val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                handleInterruption()
            }
        }
    }

    @SuppressLint("MissingPermission")
    override fun start(): Flow<ByteArray> {
        synchronized(stateLock) {
            if (running.get()) {
                throw LiveException(LiveError.audio)
            }
            if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED
            ) {
                throw LiveException(LiveError.permission)
            }

            try {
                requestVoiceAudioFocus()
                registerNoisyReceiver()

                val minCaptureBuf = AudioRecord.getMinBufferSize(
                    CAPTURE_SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                )
                if (minCaptureBuf <= 0) throw LiveException(LiveError.audio)
                val captureBufSize = maxOf(minCaptureBuf * 2, CAPTURE_FRAME_BYTES * 4)

                val record = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    CAPTURE_SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    captureBufSize,
                )
                if (record.state != AudioRecord.STATE_INITIALIZED) {
                    record.release()
                    throw LiveException(LiveError.audio)
                }
                audioRecord = record

                if (AcousticEchoCanceler.isAvailable()) {
                    echoCanceler = runCatching {
                        AcousticEchoCanceler.create(record.audioSessionId)?.apply { enabled = true }
                    }.getOrNull()
                }
                if (NoiseSuppressor.isAvailable()) {
                    noiseSuppressor = runCatching {
                        NoiseSuppressor.create(record.audioSessionId)?.apply { enabled = true }
                    }.getOrNull()
                }

                val minPlayBuf = AudioTrack.getMinBufferSize(
                    PLAYBACK_SAMPLE_RATE,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                )
                if (minPlayBuf <= 0) throw LiveException(LiveError.audio)
                val playBufSize = maxOf(minPlayBuf * 2, PLAYBACK_WRITE_SLICE_BYTES * 4)

                val track = AudioTrack.Builder()
                    .setAudioAttributes(voiceAudioAttributes())
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(PLAYBACK_SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(playBufSize)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                    .build()
                if (track.state != AudioTrack.STATE_INITIALIZED) {
                    track.release()
                    throw LiveException(LiveError.audio)
                }
                synchronized(trackLock) {
                    audioTrack = track
                }

                val channel = Channel<ByteArray>(capacity = CAPTURE_BUFFER_FRAMES)
                captureChannel = channel
                playbackQueue.clear()
                pendingBytes.set(0)
                generation.incrementAndGet()
                running.set(true)

                record.startRecording()
                if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    throw LiveException(LiveError.audio)
                }

                val capThread = Thread({ runCaptureLoop(record, channel) }, "HearthCoachCapture").apply {
                    isDaemon = true
                    start()
                }
                captureThread = capThread

                val playThread = Thread({ runPlaybackLoop() }, "HearthCoachPlayback").apply {
                    isDaemon = true
                    start()
                }
                playbackThread = playThread

                return channel.receiveAsFlow()
            } catch (e: LiveException) {
                stop()
                throw e
            } catch (_: Throwable) {
                stop()
                throw LiveException(LiveError.audio)
            }
        }
    }

    override fun play(data: ByteArray) {
        if (!running.get()) throw LiveException(LiveError.audio)
        if (data.isEmpty() || data.size % 2 != 0 || data.size > MAX_SINGLE_CHUNK_BYTES) {
            throw LiveException(LiveError.audio)
        }
        val queued = pendingBytes.addAndGet(data.size)
        if (queued > MAX_PENDING_PLAYBACK_BYTES) {
            pendingBytes.addAndGet(-data.size)
            throw LiveException(LiveError.audio)
        }
        val chunk = PlaybackChunk(token = generation.get(), pcm = data.copyOf())
        if (!playbackQueue.offer(chunk)) {
            pendingBytes.addAndGet(-data.size)
            throw LiveException(LiveError.audio)
        }
    }

    override fun interruptPlayback() {
        generation.incrementAndGet()
        playbackQueue.clear()
        pendingBytes.set(0)
        synchronized(trackLock) {
            val track = audioTrack ?: return
            runCatching {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause()
                }
                track.flush()
                track.stop()
            }
        }
    }

    override fun stop() {
        val wasRunning = running.getAndSet(false)
        interruptPlayback()

        val capThread: Thread?
        val playThread: Thread?
        val channel: Channel<ByteArray>?
        val record: AudioRecord?
        val aec: AcousticEchoCanceler?
        val ns: NoiseSuppressor?

        synchronized(stateLock) {
            capThread = captureThread
            playThread = playbackThread
            channel = captureChannel
            record = audioRecord
            aec = echoCanceler
            ns = noiseSuppressor

            captureThread = null
            playbackThread = null
            captureChannel = null
            audioRecord = null
            echoCanceler = null
            noiseSuppressor = null
        }

        channel?.close()
        runCatching { record?.stop() }
        capThread?.interrupt()
        playThread?.interrupt()
        if (wasRunning) {
            runCatching { capThread?.join(250L) }
            runCatching { playThread?.join(250L) }
        }

        runCatching { aec?.release() }
        runCatching { ns?.release() }
        runCatching { record?.release() }

        synchronized(trackLock) {
            val track = audioTrack
            audioTrack = null
            runCatching {
                track?.pause()
                track?.flush()
                track?.stop()
                track?.release()
            }
        }

        synchronized(stateLock) {
            unregisterNoisyReceiver()
            abandonVoiceAudioFocus()
        }
    }

    private fun runCaptureLoop(record: AudioRecord, channel: Channel<ByteArray>) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val scratch = ByteArray(CAPTURE_FRAME_BYTES)
        while (running.get() && !Thread.currentThread().isInterrupted) {
            val read = try {
                record.read(scratch, 0, scratch.size)
            } catch (_: Throwable) {
                AudioRecord.ERROR_INVALID_OPERATION
            }
            if (!running.get()) break
            if (read < 0) {
                channel.close(LiveException(LiveError.interrupted))
                break
            }
            if (read == 0) continue

            // Ensure complete 16-bit PCM frames only; copy out so downstream never sees a borrowed buffer.
            val alignedBytes = read and 1.inv()
            if (alignedBytes <= 0) continue
            val frame = scratch.copyOf(alignedBytes)
            val sent = channel.trySend(frame)
            if (!sent.isSuccess) {
                if (running.get()) {
                    channel.close(LiveException(LiveError.backlog))
                }
                break
            }
        }
    }

    private fun runPlaybackLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        while (running.get() && !Thread.currentThread().isInterrupted) {
            val chunk = try {
                playbackQueue.take()
            } catch (_: InterruptedException) {
                break
            }
            pendingBytes.addAndGet(-chunk.pcm.size).let { remaining ->
                if (remaining < 0) pendingBytes.set(0)
            }
            if (!running.get() || chunk.token != generation.get()) continue

            var offset = 0
            while (offset < chunk.pcm.size && running.get() && chunk.token == generation.get()) {
                val slice = minOf(PLAYBACK_WRITE_SLICE_BYTES, chunk.pcm.size - offset)
                val written = synchronized(trackLock) {
                    val track = audioTrack
                    if (track == null || !running.get() || chunk.token != generation.get()) {
                        -1
                    } else {
                        try {
                            if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                                track.play()
                            }
                            track.write(chunk.pcm, offset, slice, AudioTrack.WRITE_BLOCKING)
                        } catch (_: Throwable) {
                            -1
                        }
                    }
                }
                if (written <= 0) break
                offset += written
            }
        }
    }

    private fun handleInterruption() {
        if (!running.get()) return
        interruptPlayback()
        synchronized(stateLock) {
            captureChannel?.close(LiveException(LiveError.interrupted))
        }
        onInterrupted?.invoke()
    }

    private fun voiceAudioAttributes(): AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private fun requestVoiceAudioFocus() {
        previousAudioMode = audioManager.mode
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(voiceAudioAttributes())
            .setAcceptsDelayedFocusGain(false)
            .setOnAudioFocusChangeListener(focusChangeListener)
            .build()
        val granted = audioManager.requestAudioFocus(request)
        if (granted != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            previousAudioMode = null
            throw LiveException(LiveError.audio)
        }
        focusRequest = request
        ownsFocus = true
        runCatching { audioManager.mode = AudioManager.MODE_IN_COMMUNICATION }
    }

    private fun abandonVoiceAudioFocus() {
        if (ownsFocus) {
            focusRequest?.let { runCatching { audioManager.abandonAudioFocusRequest(it) } }
            focusRequest = null
            ownsFocus = false
        }
        previousAudioMode?.let { priorMode ->
            runCatching { audioManager.mode = priorMode }
            previousAudioMode = null
        }
    }

    private fun registerNoisyReceiver() {
        if (noisyReceiverRegistered) return
        ContextCompat.registerReceiver(
            appContext,
            becomingNoisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        noisyReceiverRegistered = true
    }

    private fun unregisterNoisyReceiver() {
        if (!noisyReceiverRegistered) return
        runCatching { appContext.unregisterReceiver(becomingNoisyReceiver) }
        noisyReceiverRegistered = false
    }

    companion object {
        const val CAPTURE_SAMPLE_RATE = 16_000
        const val PLAYBACK_SAMPLE_RATE = 24_000

        // 1,024 samples at 16 kHz mono PCM16 (2 bytes/sample) = 2,048 bytes (~64 ms), matching iOS.
        private const val CAPTURE_FRAME_BYTES = 2_048
        private const val CAPTURE_BUFFER_FRAMES = 8

        // 50 ms write slices at 24 kHz mono PCM16 keep interruption latency minimal.
        private const val PLAYBACK_WRITE_SLICE_BYTES = 2_400
        private const val MAX_SINGLE_CHUNK_BYTES = PLAYBACK_SAMPLE_RATE * 12 * 2
        private const val MAX_PENDING_PLAYBACK_BYTES = PLAYBACK_SAMPLE_RATE * 20 * 2
    }
}
