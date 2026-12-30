package app.pulsebridge.android.sync

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Thread-safe, process-synchronized pending Stage-2 GPS route queue shared by
 * `SyncWorker` (background WorkManager) and `MainActivity` (foreground Compose UI).
 */
object PendingRouteQueue {
    private val lock = ReentrantLock()

    fun listAll(context: Context): List<PendingRouteUiModel> = lock.withLock {
        val prefs = context.getSharedPreferences(SyncWorker.PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(SyncWorker.PENDING_ROUTE_QUEUE_KEY, "[]") ?: "[]"
        parse(raw)
    }

    /**
     * Atomically persists BOTH advanced Health Connect change tokens AND any newly discovered
     * pending Stage-2 GPS routes in a single locked `SharedPreferences.Editor.commit()`.
     * Returns `false` if persistence failed so the worker retries without losing pending routes.
     */
    fun commitTokensAndEnqueue(
        context: Context,
        nextTokens: Map<String, String>,
        items: List<Pair<String, String>>,
    ): Boolean = lock.withLock {
        val prefs = context.getSharedPreferences(SyncWorker.PREFS_NAME, Context.MODE_PRIVATE)
        val editor = prefs.edit()
        for ((k, v) in nextTokens) {
            editor.putString(k, v)
        }
        if (items.isNotEmpty()) {
            val existing = parse(prefs.getString(SyncWorker.PENDING_ROUTE_QUEUE_KEY, "[]") ?: "[]")
            val seen = existing.map { it.workoutId }.toMutableSet()
            val merged = existing.toMutableList()
            for ((wid, title) in items) {
                if (seen.add(wid)) {
                    merged += PendingRouteUiModel(workoutId = wid, title = title)
                }
            }
            editor.putString(SyncWorker.PENDING_ROUTE_QUEUE_KEY, serialize(merged))
        }
        editor.commit()
    }

    fun enqueueAll(context: Context, items: List<Pair<String, String>>): Boolean =
        commitTokensAndEnqueue(context, emptyMap(), items)

    fun remove(context: Context, workoutId: String): Pair<Boolean, List<PendingRouteUiModel>> = lock.withLock {
        val prefs = context.getSharedPreferences(SyncWorker.PREFS_NAME, Context.MODE_PRIVATE)
        val existing = parse(prefs.getString(SyncWorker.PENDING_ROUTE_QUEUE_KEY, "[]") ?: "[]")
        val filtered = existing.filterNot { it.workoutId == workoutId }
        val ok = prefs.edit().putString(SyncWorker.PENDING_ROUTE_QUEUE_KEY, serialize(filtered)).commit()
        if (ok) true to filtered else false to existing
    }

    private fun parse(raw: String): List<PendingRouteUiModel> = try {
        val arr = JSONArray(raw)
        (0 until arr.length()).map { i ->
            val obj = arr.getJSONObject(i)
            PendingRouteUiModel(
                workoutId = obj.getString("workout_id"),
                title = obj.optString("title", "Pending Workout"),
            )
        }
    } catch (_: Exception) {
        emptyList()
    }

    private fun serialize(items: List<PendingRouteUiModel>): String {
        val arr = JSONArray()
        for (item in items) {
            arr.put(JSONObject().put("workout_id", item.workoutId).put("title", item.title))
        }
        return arr.toString()
    }
}
