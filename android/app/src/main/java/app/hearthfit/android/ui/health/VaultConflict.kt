package app.hearthfit.android.ui.health

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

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
    val acceptedDeviceLabel: String get() = deviceLabel(acceptedName, acceptedDevice, "First device")
    val incomingDeviceLabel: String get() = deviceLabel(incomingName, incomingDevice, "Second device")
    val acceptedLabel: String get() = choiceLabel(accepted)
    val incomingLabel: String get() = choiceLabel(incoming)
}

private val readableName = Regex("[\\p{L}][\\p{L}0-9 .’'()-]{0,39}")
private val opaqueId = Regex("[a-fA-F0-9-]{16,}")

private fun deviceLabel(name: String?, id: String, fallback: String): String =
    name?.trim()?.takeIf {
        !it.equals(id, ignoreCase = true) && readableName.matches(it) && !opaqueId.matches(it)
    } ?: fallback

private fun choiceLabel(raw: String): String = when (raw.trim().lowercase()) {
    "pair", "pair workouts", "merge", "merge workouts" -> "Merge"
    "keep_separate", "keep separate", "separate" -> "Keep separate"
    "split", "split workout" -> "Split workout"
    "set primary source" -> "Set primary source"
    "undo", "undo decision" -> "Undo decision"
    else -> "Review workout"
}
