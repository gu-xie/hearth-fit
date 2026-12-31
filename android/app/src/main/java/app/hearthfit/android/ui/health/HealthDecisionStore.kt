package app.hearthfit.android.ui.health

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** One writer per log. Commit before publishing the new state to observers. */
internal class HealthDecisionStore(
    private val file: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    @Serializable
    private data class Snapshot(
        val goalMinutes: Int,
        val route: WorkoutRoute,
        val previous: WorkoutRoute?,
    )

    private val lock = Mutex()
    private val json = Json { allowStructuredMapKeys = true }

    suspend fun load(): HealthViewState = withContext(ioDispatcher) {
        lock.withLock {
            if (!file.exists()) return@withLock HealthViewState()
            val snapshot = json.decodeFromString<Snapshot>(file.readText())
            HealthViewState(goalMinutes = snapshot.goalMinutes, route = snapshot.route, previous = snapshot.previous)
        }
    }

    suspend fun save(state: HealthViewState) = withContext(ioDispatcher) {
        lock.withLock {
            val snapshot = Snapshot(state.goalMinutes, state.route, state.previous)
            val bytes = json.encodeToString(snapshot).toByteArray()
            val directory = checkNotNull(file.parentFile)
            Files.createDirectories(directory.toPath())
            val temp = File.createTempFile("decisions", ".tmp", directory)
            try {
                temp.outputStream().use {
                    it.write(bytes)
                    it.fd.sync()
                }
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } finally {
                temp.delete()
            }
            Unit
        }
    }
}

/** The feed and UI submit state transitions here instead of saving stale copies. */
internal class HealthSession(
    file: File,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val store = HealthDecisionStore(file, ioDispatcher)
    private val updates = Mutex()
    private var current: HealthViewState? = null

    @Volatile
    private var lastKnownGoalMinutes: Int = DEFAULT_SLEEP_GOAL

    val currentGoalMinutes: Int
        get() = lastKnownGoalMinutes

    suspend fun state(): HealthViewState = updates.withLock {
        (current ?: store.load().also { current = it }).also { loaded ->
            lastKnownGoalMinutes = loaded.goalMinutes
        }
    }

    /**
     * Reloads persisted decisions (`goalMinutes`, `route`, `previous`) from disk and clears any
     * stale transient day observations cached in memory (e.g. across a midnight rollover).
     */
    suspend fun reload(): HealthViewState = updates.withLock {
        store.load().also { loaded ->
            current = loaded
            lastKnownGoalMinutes = loaded.goalMinutes
        }
    }

    suspend fun update(change: (HealthViewState) -> HealthViewState): HealthViewState =
        updates.withLock {
            val before = current ?: store.load()
            val next = change(before)
            if (before.goalMinutes != next.goalMinutes || before.route != next.route || before.previous != next.previous) {
                store.save(next)
            }
            current = next
            lastKnownGoalMinutes = next.goalMinutes
            next
        }
}
