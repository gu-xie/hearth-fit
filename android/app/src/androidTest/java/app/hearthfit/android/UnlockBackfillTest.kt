package app.hearthfit.android

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Debug
import android.os.Looper
import android.os.StrictMode
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.MotionEvent
import android.view.ViewTreeObserver
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.hearthfit.android.platform.*
import app.hearthfit.android.ui.health.HistoryCache
import app.hearthfit.android.ui.health.VaultHealthUploadAck
import java.io.File
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Driven only by scripts/qa/verify-android-unlock.sh on a disposable, unpaired emulator. */
class UnlockBackfillTest {
    @Test fun unlockDuringImport(): Unit = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("unlockGate") == "yes")
        val soak = InstrumentationRegistry.getArguments().getString("soak") == "yes"
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as HearthFitApplication
        check(app.vaultCredentialsStore.loadOrNull(includePaused = true) == null)
        app.onboardingStore.chooseOffline()
        app.onboardingStore.completeOnboarding()
        val frames = Frames()
        val dir = File(app.cacheDir, "unlock-records")
        val pages = HealthRecordPages(File(dir, "test.json"))
        val cache = HistoryCache(File(app.cacheDir, "unlock-gate"))
        val count = AtomicInteger()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            instrumentation.waitForIdleSync()
            lateinit var previous: StrictMode.ThreadPolicy
            scenario.onActivity {
                previous = StrictMode.getThreadPolicy()
                app.registerActivityLifecycleCallbacks(frames)
                frames.start(it)
                StrictMode.setThreadPolicy(StrictMode.ThreadPolicy.Builder()
                    .detectDiskReads().detectDiskWrites().detectNetwork().penaltyLog().penaltyDeath().build())
            }
            try {
                withTimeout(if (soak) 1_200_000L else 300_000L) {
                    val started = SystemClock.elapsedRealtime()
                    val monitor = launch(Dispatchers.IO) {
                        val main = Looper.getMainLooper().thread
                        while (isActive) {
                            val runtime = Runtime.getRuntime()
                            val used = (runtime.totalMemory() - runtime.freeMemory()) / 1024
                            val stack = main.stackTrace.take(6).joinToString(">") { it.className + "." + it.methodName }
                            Log.i(TAG, "sample ms=${SystemClock.elapsedRealtime()-started} records=${count.get()} heapKB=$used " +
                                "gc=${Debug.getRuntimeStat("art.gc.gc-count")} gcMs=${Debug.getRuntimeStat("art.gc.gc-time")} " +
                                "blockingGc=${Debug.getRuntimeStat("art.gc.blocking-gc-count")} main=$stack")
                            delay(5000)
                        }
                    }
                    val scroll = if (soak) launch(Dispatchers.Main) {
                        var up = true
                        while (isActive) {
                            delay(5000)
                            frames.scroll(up)
                            up = !up
                        }
                    } else null
                    val import = async(Dispatchers.IO) {
                        HealthHistorySync(
                            source = SyntheticSource(),
                            awaitScreen = app.imports::awaitScreen,
                            allowed = { true },
                            persist = { cache.save("synthetic", it) },
                            upload = { batch ->
                                check(Looper.myLooper() != Looper.getMainLooper())
                                pages.transaction { pages.ingest(batch, 0L) }
                                // Pace a full million across the entire foreground measurement.
                                if (soak) {
                                    val due = started + (count.get() + batch.totalRecordCount) * 900_000L / 1_000_000
                                    delay((due - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                                } else delay(8)
                                val start = count.getAndAdd(batch.rawHrvSamples.size)
                                batch.rawHrvSamples.forEachIndexed { i, row ->
                                    check(row.originRecordId == (start + i).toString())
                                }
                                VaultHealthUploadAck(acceptedHrv = batch.rawHrvSamples.size)
                            },
                            progress = {},
                        ).run(HistoryCheckpoint(), historyTypes(
                            setOf(HealthConnectReadSet.READ_HEART_RATE_VARIABILITY),
                            HealthConnectFeatureSupport(history = true),
                        ), false, Instant.now())
                    }
                    repeat(if (soak) 0 else 10) { index ->
                        val before = count.get()
                        while (count.get() == before || frames.draws < index) delay(20)
                        check(count.get() < 1_000_000)
                        Log.i(TAG, "lock $index")
                        while (frames.pauses <= index) delay(20)
                        delay(200)
                        val stopped = count.get()
                        delay(300)
                        check(count.get() == stopped) { "Import continued while paused" }
                        Log.i(TAG, "wake $index")
                        while (frames.draws <= index) delay(20)
                    }
                    import.await()
                    scroll?.cancelAndJoin()
                    monitor.cancelAndJoin()
                    check(count.get() == 1_000_000)
                    if (soak) check(SystemClock.elapsedRealtime() - started >= 900_000)
                }
                scenario.onActivity {
                    val cycles = if (soak) 0 else 10
                    check(frames.pauses == cycles && frames.draws == cycles)
                    Log.i(TAG, "cycles=$cycles records=1000000 resumeMs=${frames.worstDraw} frameMs=${frames.worstFrame}")
                    check(frames.worstDraw <= 500 && frames.worstFrame <= 700)
                }
            } finally {
                instrumentation.runOnMainSync {
                    StrictMode.setThreadPolicy(previous)
                    app.unregisterActivityLifecycleCallbacks(frames)
                    frames.stop()
                }
                pages.close()
                dir.deleteRecursively()
                cache.clear()
            }
        }
    }

    private class SyntheticSource : HealthHistorySource {
        override suspend fun begin(type: HealthConnectReadTypeSpec, start: Instant, end: Instant) =
            HistoryCursor(start.toEpochMilli(), end.toEpochMilli(), 0, 0, "test")

        override suspend fun read(type: HealthConnectReadTypeSpec, cursor: HistoryCursor, limited: Boolean): HistoryPage {
            if (cursor.scanned || cursor.olderStartMs != null) {
                return HistoryPage(HealthConnectVaultSyncBatch(capturedAtIso = ""), cursor, false)
            }
            val start = cursor.page?.toInt() ?: 0
            val end = start + 1000
            val rows = List(1000) {
                RawHrvSampleDto(originRecordId = (start + it).toString(), deviceId = "test",
                    deviceKind = "test", originatingApp = "example.test", recordedAtIso = Instant.EPOCH.toString(), value = 50.0)
            }
            return HistoryPage(HealthConnectVaultSyncBatch(capturedAtIso = "", rawHrvSamples = rows),
                cursor.copy(page = end.toString(), scanned = end == 1_000_000), end < 1_000_000)
        }
    }

    // A continuous frame callback catches stalls even on a static screen. Exclude only paused time.
    private class Frames : Application.ActivityLifecycleCallbacks, Choreographer.FrameCallback,
        ViewTreeObserver.OnDrawListener {
        @Volatile var pauses = 0
        @Volatile var draws = 0
        var worstDraw = 0L
        var worstFrame = 0L
        private var resume = 0L
        private var last = 0L
        private lateinit var activity: Activity

        fun start(target: Activity) {
            activity = target
            target.window.decorView.viewTreeObserver.addOnDrawListener(this)
            last = SystemClock.uptimeMillis()
            Choreographer.getInstance().postFrameCallback(this)
        }
        suspend fun scroll(up: Boolean) {
            val view = activity.window.decorView
            val start = SystemClock.uptimeMillis()
            for (step in 0..12) {
                val y = view.height * (if (up) 0.7f - step * 0.03f else 0.34f + step * 0.03f)
                val action = when (step) {
                    0 -> MotionEvent.ACTION_DOWN
                    12 -> MotionEvent.ACTION_UP
                    else -> MotionEvent.ACTION_MOVE
                }
                val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, view.width / 2f, y, 0)
                view.dispatchTouchEvent(event)
                event.recycle()
                delay(16)
            }
        }

        fun stop() {
            Choreographer.getInstance().removeFrameCallback(this)
            activity.window.decorView.viewTreeObserver.removeOnDrawListener(this)
        }
        override fun doFrame(frameTimeNanos: Long) {
            val now = SystemClock.uptimeMillis()
            if (last != 0L) worstFrame = maxOf(worstFrame, now - last)
            if (now / 1000 != last / 1000) activity.window.decorView.invalidate()
            last = now
            Choreographer.getInstance().postFrameCallback(this)
        }
        override fun onActivityPreResumed(activity: Activity) {
            if (activity !== this.activity) return
            resume = SystemClock.uptimeMillis()
            last = resume
            Choreographer.getInstance().postFrameCallback(this)
            activity.window.decorView.invalidate()
        }
        override fun onDraw() {
            if (resume == 0L) return
            worstDraw = maxOf(worstDraw, SystemClock.uptimeMillis() - resume)
            resume = 0
            draws++
        }
        override fun onActivityPaused(activity: Activity) {
            if (activity !== this.activity) return
            Choreographer.getInstance().removeFrameCallback(this)
            pauses++
        }
        override fun onActivityCreated(activity: Activity, state: Bundle?) {}
        override fun onActivityResumed(activity: Activity) {}
        override fun onActivityStarted(activity: Activity) {}
        override fun onActivityStopped(activity: Activity) {}
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
        override fun onActivityDestroyed(activity: Activity) {}
    }
    private companion object { const val TAG = "UnlockGate" }
}
