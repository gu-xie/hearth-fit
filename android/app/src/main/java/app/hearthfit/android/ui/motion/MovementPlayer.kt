package app.hearthfit.android.ui.motion

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import app.hearthfit.core.MovementGuide
import kotlin.math.abs

/**
 * One silent Media3 [ExoPlayer] controller per open preview or inline stage.
 * A new movie or drag supersedes outstanding seeks; stale completions never restart playback.
 */
@Stable
@OptIn(UnstableApi::class)
class MovementPlayer(context: Context) {
    private val appContext = context.applicationContext

    val exoPlayer: ExoPlayer = ExoPlayer.Builder(appContext).build().apply {
        volume = 0f
        repeatMode = Player.REPEAT_MODE_OFF
        playWhenReady = false
        setSeekParameters(SeekParameters.EXACT)
    }

    @set:JvmName("setPlayingInternal")
    var playing by mutableStateOf(false)
        private set

    @set:JvmName("setHalfSpeedInternal")
    var halfSpeed by mutableStateOf(false)
        private set

    var ready by mutableStateOf(false)
        private set

    var failed by mutableStateOf(false)
        private set

    var dragging by mutableStateOf(false)
        private set

    var currentSeconds by mutableDoubleStateOf(0.0)
        private set

    /**
     * Invoked on the main thread when the current clip plays cleanly to its end.
     */
    var onClipEnded: (() -> Unit)? = null

    private var active: Boolean = true
    private var position: Double = 0.0
    private var clock: MovementGuide.Timing = MovementGuide.Timing.symmetric
    private var seeking: Boolean = false
    private var hasMedia: Boolean = false
    private var firstFrameRendered: Boolean = false
    private var released: Boolean = false
    private var requestToken: Int = 0
    private var endedDispatchedForToken: Int = -1

    /**
     * An end callback can arrive just after the screen pauses. Prepare the next
     * rep in that case, but wait for active resume before playing.
     */
    val acceptsCompletion: Boolean
        get() = playing && !dragging && !seeking && ready && !failed && !released

    val advancing: Boolean
        get() = active && acceptsCompletion

    val seconds: Double
        get() {
            if (seeking || !ready || released) return position
            val ms = exoPlayer.currentPosition
            if (ms < 0L) return position
            return (ms.toDouble() / 1000.0).coerceIn(0.0, clock.duration)
        }

    private val listener = object : Player.Listener {
        override fun onRenderedFirstFrame() {
            if (!hasMedia || failed || released) return
            firstFrameRendered = true
            if (exoPlayer.playbackState == Player.STATE_READY) {
                seeking = false
                ready = true
                updateRate()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (!hasMedia || failed || released) return
            when (playbackState) {
                Player.STATE_READY -> {
                    seeking = false
                    if (firstFrameRendered) {
                        ready = true
                        updateRate()
                    }
                }

                Player.STATE_ENDED -> {
                    seeking = false
                    position = clock.duration
                    currentSeconds = clock.duration
                    exoPlayer.playWhenReady = false
                    if (acceptsCompletion && endedDispatchedForToken != requestToken) {
                        endedDispatchedForToken = requestToken
                        onClipEnded?.invoke()
                    }
                }

                else -> Unit
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (!released) {
                fail()
            }
        }
    }

    init {
        exoPlayer.addListener(listener)
    }

    fun load(guide: MovementGuide?, angle: Int, atSeconds: Double = 0.0) {
        clear()
        if (released || guide == null) {
            fail()
            return
        }
        val safeAngle = if (angle in guide.angles.indices) angle else 0
        val assetPath = guide.movieAssetPath(safeAngle)
        val assetExists = runCatching {
            appContext.assets.open(assetPath).close()
            true
        }.getOrDefault(false)
        if (!assetExists) {
            fail()
            return
        }

        clock = guide.clock
        val destSec = quantizedSeconds(atSeconds)
        val destMs = (destSec * 1000.0).toLong()
        position = destSec
        currentSeconds = destSec
        hasMedia = true
        firstFrameRendered = false
        ready = false
        failed = false
        seeking = true
        requestToken += 1
        endedDispatchedForToken = -1

        val uri = Uri.parse("asset:///$assetPath")
        exoPlayer.setMediaItem(MediaItem.fromUri(uri), destMs)
        exoPlayer.setPlaybackSpeed(if (halfSpeed) 0.5f else 1.0f)
        exoPlayer.playWhenReady = false
        exoPlayer.prepare()
    }

    fun setActive(value: Boolean) {
        active = value
        if (!active) dragging = false
        updateRate()
    }

    fun setPlaying(value: Boolean) {
        playing = value
        if (value && (seconds >= clock.duration - 0.001 || (!released && exoPlayer.playbackState == Player.STATE_ENDED))) {
            seek(0.0)
        } else {
            updateRate()
        }
    }

    fun changeSpeed() {
        setHalfSpeed(!halfSpeed)
    }

    fun setHalfSpeed(value: Boolean) {
        if (halfSpeed == value) return
        halfSpeed = value
        updateRate()
    }

    fun scrub(toSeconds: Double, finished: Boolean) {
        dragging = !finished
        if (!released) {
            exoPlayer.playWhenReady = false
        }
        seek(toSeconds)
    }

    fun seek(seconds: Double) {
        if (released || !hasMedia || failed || seconds.isNaN() || seconds.isInfinite()) return
        val destSec = quantizedSeconds(seconds)
        val destMs = (destSec * 1000.0).toLong()
        position = destSec
        currentSeconds = destSec
        requestToken += 1
        endedDispatchedForToken = -1

        val previousState = exoPlayer.playbackState
        seeking = true
        exoPlayer.seekTo(destMs)
        if (previousState == Player.STATE_READY && exoPlayer.playbackState == Player.STATE_READY) {
            seeking = false
            if (firstFrameRendered) {
                ready = true
                updateRate()
            }
        }
    }

    /**
     * Pulls the current playback timestamp from [ExoPlayer] and updates [currentSeconds]
     * when it moves, keeping overlays frame-locked to the video.
     */
    fun pollPosition(): Double {
        val next = seconds
        if (abs(next - currentSeconds) > 1e-4) {
            currentSeconds = next
        }
        return next
    }

    fun fail() {
        clear()
        failed = true
        playing = false
    }

    fun clear() {
        requestToken += 1
        endedDispatchedForToken = -1
        hasMedia = false
        firstFrameRendered = false
        position = 0.0
        currentSeconds = 0.0
        ready = false
        failed = false
        dragging = false
        seeking = false
        if (!released) {
            exoPlayer.playWhenReady = false
            exoPlayer.stop()
            exoPlayer.clearMediaItems()
        }
    }

    fun release() {
        if (released) return
        clear()
        released = true
        onClipEnded = null
        exoPlayer.removeListener(listener)
        exoPlayer.release()
    }

    private fun updateRate() {
        if (released) return
        if (advancing) {
            exoPlayer.setPlaybackSpeed(if (halfSpeed) 0.5f else 1.0f)
            exoPlayer.playWhenReady = true
        } else {
            exoPlayer.playWhenReady = false
        }
    }

    private fun quantizedSeconds(raw: Double): Double {
        val safe = if (raw.isNaN() || raw.isInfinite()) 0.0 else raw.coerceIn(0.0, clock.duration)
        val timescale = 600
        val tick = clock.tick(at = safe, timescale = timescale)
        return tick.toDouble() / timescale.toDouble()
    }
}
