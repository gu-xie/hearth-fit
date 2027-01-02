package app.hearthfit.android.ui.health

import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** An offline interruption keeps every committed page. A 410 explicitly invalidates
 * the cursor. A malformed chain is rejected without changing the last published data. */
internal suspend fun CanonicalReplica.pull(fetch: suspend (ReplicaPosition) -> String) {
    while (true) {
        currentCoroutineContext().ensureActive()
        val request = position()
        val body = try {
            fetch(request)
        } catch (gone: VaultHttpException) {
            if (gone.status != 410 || request.cursor == null) throw gone
            resetTransfer(request, expired = true)
            continue
        }
        currentCoroutineContext().ensureActive()
        val committed = try {
            applyPage(request, body)
        } catch (bad: IllegalArgumentException) {
            resetTransfer(request, expired = false)
            throw bad
        }
        if (committed.next == null) return
    }
}

/** One sync pass. The early read publishes recent changes while older uploads
 * are still pending. Its availability cannot decide whether a saved page can
 * be sent. Surface the original read failure after the import closes. */
internal class HistoryReplicaRefresh(private val pull: suspend () -> Unit) {
    private var needsPull = true
    private var readFailure: IOException? = null

    fun uploaded() {
        needsPull = true
    }

    suspend fun recentReady() {
        if (!needsPull || readFailure != null) return
        try {
            pull()
            needsPull = false
        } catch (error: IOException) {
            currentCoroutineContext().ensureActive()
            // Older vaults can accept uploads before supporting replica reads.
            // Revocation, routing and protocol failures must stop the pass.
            val unavailable = error is VaultOfflineException ||
                (error is VaultHttpException && (error.status == 404 || error.isTransientSyncFailure()))
            if (!unavailable) throw error
            readFailure = error
        }
    }

    suspend fun finish() {
        readFailure?.let { throw it }
        if (needsPull) pull()
    }
}
