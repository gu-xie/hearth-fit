package app.hearthfit.android.ui.health

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

@Serializable
internal data class VaultConflict(
    @SerialName("conflict_id") val id: String,
    @SerialName("entity_id") val pair: String,
    @SerialName("accepted_value") val accepted: String,
    @SerialName("incoming_value") val incoming: String,
    @SerialName("accepted_by_device_id") val acceptedDevice: String,
    @SerialName("incoming_by_device_id") val incomingDevice: String,
    val status: String,
    @SerialName("accepted_device_name") val acceptedName: String? = null,
    @SerialName("incoming_device_name") val incomingName: String? = null,
) {
    // Both the direct inbox and the sync controller feed the same review UI.
    // Keep wire identifiers for resolution only.
    val acceptedDeviceLabel: String get() = deviceLabel(acceptedName, acceptedDevice)
    val incomingDeviceLabel: String get() = deviceLabel(incomingName, incomingDevice)
    val acceptedLabel: String get() = choiceLabel(accepted)
    val mergeChoice: VaultChoice? get() = when {
        acceptedLabel == "Merge" && incomingLabel in separateLabels -> VaultChoice.KeepAccepted
        incomingLabel == "Merge" && acceptedLabel in separateLabels -> VaultChoice.ApplyIncoming
        else -> null
    }
    val incomingLabel: String get() = choiceLabel(incoming)
}

private val separateLabels = setOf("Keep separate", "Split workout")
private val readableName = Regex("[\\p{L}][\\p{L}0-9 .’'()-]{0,39}")
private val opaqueId = Regex("[a-fA-F0-9-]{16,}")

internal fun deviceLabel(name: String?, id: String = ""): String =
    name?.trim()?.takeIf {
        !it.equals(id, ignoreCase = true) && readableName.matches(it) &&
            !opaqueId.containsMatchIn(it) && !it.contains('.') && !it.startsWith("http", true)
    } ?: SyncCopy.otherDevice

private fun choiceLabel(raw: String): String {
    val action = if (raw.trimStart().startsWith("{")) runCatching {
        Json.parseToJsonElement(raw).jsonObject["action"]?.jsonPrimitive?.content
    }.getOrNull() else raw.trim()
    return when (action?.lowercase()) {
        "pair", "pair workouts", "merge", "merge workouts" -> "Merge"
        "keep_separate", "keep separate", "separate" -> "Keep separate"
        "split", "split workout" -> "Split workout"
        "set primary source" -> "Set primary source"
        "undo", "undo decision" -> "Undo decision"
        else -> "Review workout"
    }
}
