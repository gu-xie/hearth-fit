package app.hearthfit.android.platform

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

/** Suspend between provider pages and upload parts. An in-flight acknowledgment can still
 * commit its checkpoint. Never cancel a token read halfway through local ingestion. */
internal class ImportGate(initiallyOpen: Boolean = true) {
    private val open = MutableStateFlow(initiallyOpen)
    val incremental = Mutex()

    suspend fun awaitScreen() {
        open.first { it }
    }

    fun setInteractive(interactive: Boolean) {
        open.value = interactive
    }

    fun launchIncremental(scope: CoroutineScope, work: suspend () -> Unit) {
        scope.launch(Dispatchers.IO) {
            if (!incremental.tryLock()) return@launch
            try {
                awaitScreen()
                work()
            } finally {
                incremental.unlock()
            }
        }
    }

    fun update(context: Context) {
        val power = context.getSystemService(PowerManager::class.java)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        setInteractive(power.isInteractive && !keyguard.isKeyguardLocked)
    }

    fun observe(context: Context) {
        context.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_SCREEN_OFF) setInteractive(false) else update(context)
            }
        }, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        })
        update(context)
    }
}
