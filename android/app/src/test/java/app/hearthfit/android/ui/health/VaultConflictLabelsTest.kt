package app.hearthfit.android.ui.health

import org.junit.Assert.assertEquals
import org.junit.Test

class VaultConflictLabelsTest {
    private val wire = VaultConflict(
        id = "conflict-key",
        pair = "ios:record|android:record",
        accepted = "pair",
        incoming = "keep_separate",
        acceptedDevice = "device-a",
        incomingDevice = "device-b",
        status = "open",
    )

    @Test fun directInboxKeepsWireKeysOutOfReview() {
        assertEquals("your other device", wire.acceptedDeviceLabel)
        assertEquals("your other device", wire.incomingDeviceLabel)
        assertEquals("Merge", wire.acceptedLabel)
        assertEquals("Keep separate", wire.incomingLabel)
        val untrusted = wire.copy(
            acceptedName = "Device-A",
            incomingName = "abcdefff-0000-0000-0000-000000000000",
            accepted = """{"device":"raw-key"}""",
            incoming = "merge:private-key",
        )
        assertEquals("your other device", untrusted.acceptedDeviceLabel)
        assertEquals("your other device", untrusted.incomingDeviceLabel)
        assertEquals("Review workout", untrusted.acceptedLabel)
        assertEquals("Review workout", untrusted.incomingLabel)
    }

    @Test fun controllerProjectionUsesNamedDevicesAndDistinctRecordingActions() {
        val review = wire.copy(
            acceptedName = "iPhone Duo",
            incomingName = "Pixel",
            accepted = "Merge workouts",
            incoming = "Split workout",
        )
        assertEquals("iPhone Duo", review.acceptedDeviceLabel)
        assertEquals("Pixel", review.incomingDeviceLabel)
        assertEquals("Merge", review.acceptedLabel)
        assertEquals("Split workout", review.incomingLabel)
    }
}
