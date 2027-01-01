package app.hearthfit.android

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.hearthfit.android.account.AccountDeviceView
import app.hearthfit.android.ui.settings.LinkedPhoneRow
import app.hearthfit.android.ui.theme.HearthFitTheme
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LinkedPhoneRowTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun cancelThenRevokeOnlySecondSameModelPhone() {
        val first = AccountDeviceView(deviceId = "peer-A123", displayName = "Pixel", lastSeenAt = null)
        val second = first.copy(deviceId = "peer-B456", lastSeenAt = "2026-12-29T15:45:00.000Z")
        val revoked = mutableListOf<String>()
        compose.setContent {
            HearthFitTheme {
                Column {
                    for (phone in listOf(first, second)) {
                        LinkedPhoneRow(phone, busy = false) { revoked.add(it.deviceId) }
                    }
                }
            }
        }
        compose.onNodeWithTag("account.revoke.peer-A123").performClick()
        compose.onNodeWithText("Device ID …A123").assertIsDisplayed()
        compose.onNodeWithText("Last seen unavailable").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithTag("account.revoke.peer-B456").performClick()
        compose.onNodeWithText("Revoke Pixel?").assertIsDisplayed()
        compose.onNodeWithText("Device ID …B456").assertIsDisplayed()
        val date = Instant.parse(second.lastSeenAt).atZone(ZoneId.systemDefault())
        val format = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        compose.onNodeWithText("Last seen " + date.format(format)).assertIsDisplayed()
        compose.onNodeWithTag("account.confirmRevokeDevice").performClick()
        compose.runOnIdle { assertEquals(listOf("peer-B456"), revoked) }
    }
}
