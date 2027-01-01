package app.hearthfit.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * A single local snapshot for on-device storage. Failed reads do not create a
 * replacement log. Failed writes never advance the visible set.
 */
data class LocalLog(val file: File) {
    constructor(path: Path) : this(path.toFile())

    companion object {
        private val MANDATORY_V1_KEYS: Set<String> = setOf(
            "version",
            "gyms",
            "defaultSplit",
            "minutes",
            "preferences",
            "weeklyGoal",
            "history"
        )

        fun decode(data: ByteArray): TrainingLog {
            val text = String(data, StandardCharsets.UTF_8)
            val element = try {
                HearthJson.parseToJsonElement(text)
            } catch (_: Throwable) {
                throw TrainingException(TrainingError.incompatibleFile)
            }
            val obj = element as? JsonObject
                ?: throw TrainingException(TrainingError.incompatibleFile)
            if (!obj.keys.containsAll(MANDATORY_V1_KEYS)) {
                throw TrainingException(TrainingError.incompatibleFile)
            }
            val log = try {
                HearthJson.decodeFromJsonElement(TrainingLog.serializer(), obj)
            } catch (_: Throwable) {
                throw TrainingException(TrainingError.incompatibleFile)
            }
            if (!log.isValid) throw TrainingException(TrainingError.incompatibleFile)
            return log
        }

        fun encode(log: TrainingLog): ByteArray {
            if (!log.isValid) throw TrainingException(TrainingError.incompatibleFile)
            val raw = HearthJson.encodeToJsonElement(TrainingLog.serializer(), log)
            val sorted = sortKeys(raw)
            val text = HearthJson.encodeToString(JsonElement.serializer(), sorted)
            return text.toByteArray(StandardCharsets.UTF_8)
        }

        private fun sortKeys(element: JsonElement): JsonElement = when (element) {
            is JsonObject -> JsonObject(
                element.entries
                    .sortedBy { it.key }
                    .associate { (k, v) -> k to sortKeys(v) }
            )
            is JsonArray -> JsonArray(element.map { sortKeys(it) })
            else -> element
        }

        internal fun replaceFile(
            source: Path,
            target: Path,
            moveAtomically: (Path, Path) -> Unit = { from, to ->
                Files.move(
                    from,
                    to,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
            },
            moveNonAtomically: (Path, Path) -> Unit = { from, to ->
                Files.move(from, to, StandardCopyOption.REPLACE_EXISTING)
            }
        ) {
            try {
                moveAtomically(source, target)
            } catch (_: AtomicMoveNotSupportedException) {
                val backup = target.resolveSibling("${target.fileName}.bak")
                val hadExisting = Files.exists(target)
                if (hadExisting) {
                    try {
                        FileOutputStream(backup.toFile()).use { out ->
                            Files.copy(target, out)
                            out.flush()
                            out.fd.sync()
                        }
                    } catch (copyError: Throwable) {
                        runCatching { Files.deleteIfExists(backup) }
                        throw copyError
                    }
                }
                try {
                    moveNonAtomically(source, target)
                } catch (moveError: Throwable) {
                    if (hadExisting && Files.exists(backup)) {
                        try {
                            Files.move(backup, target, StandardCopyOption.REPLACE_EXISTING)
                        } catch (restoreError: Throwable) {
                            moveError.addSuppressed(restoreError)
                        }
                    }
                    throw moveError
                }
                if (hadExisting) {
                    runCatching { Files.deleteIfExists(backup) }
                }
            }
        }
    }

    fun load(): TrainingLog {
        if (!file.exists()) return TrainingLog()
        return decode(file.readBytes())
    }

    fun save(log: TrainingLog) = stage(log) { install -> install() }

    /** Prepare and fsync outside the store lock. Only the final rename needs serialization. */
    internal fun stage(log: TrainingLog, publish: (() -> Unit) -> Unit) {
        val bytes = encode(log)
        val parent = file.absoluteFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tmpFile = File.createTempFile(".training-", ".tmp", parent)
        try {
            FileOutputStream(tmpFile).use { stream ->
                stream.write(bytes)
                stream.flush()
                stream.fd.sync()
            }
            publish { replaceFile(tmpFile.toPath(), file.toPath()) }
        } catch (t: Throwable) {
            tmpFile.delete()
            throw t
        }
    }

    fun commit(current: TrainingLog, update: (TrainingLog) -> TrainingLog): TrainingLog {
        val next = update(current)
        save(next)
        return next
    }
}
