package app.hearthfit.android.ui.health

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
