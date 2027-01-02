package app.hearthfit.android.ui.health

import java.io.File
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Retry decisions survive process death but can only be replayed for the same pairing. */
internal class ReviewChoiceStore(
    private val file: File,
    identity: String,
    private val backend: KeystoreAeadBackend = AndroidKeystoreAesGcmBackend("hearthfit.review.v1"),
) {
    private val aad = "review-v1/$identity".encodeToByteArray()

    @Synchronized
    fun read(): Map<String, UnifiedConflictChoice> = runCatching {
        Json.decodeFromString<Map<String, UnifiedConflictChoice>>(
            backend.decrypt(file.readBytes(), aad).decodeToString(),
        )
    }.getOrDefault(emptyMap())

    @Synchronized
    fun write(choices: Map<String, UnifiedConflictChoice>) {
        // If storage is unavailable, keep the in-memory queue. Never fall back to plaintext.
        runCatching {
            if (choices.isEmpty()) file.delete()
            else writeAtomicOwnerOnly(file, backend.encrypt(Json.encodeToString(choices).encodeToByteArray(), aad))
        }
    }
}
