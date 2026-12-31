package app.hearthfit.android.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hearthfit.android.ui.theme.AppAppearance
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.IndexLabel
import app.hearthfit.android.ui.theme.LocalAppAppearanceStore
import app.hearthfit.android.ui.theme.Panel

@Composable
internal fun AppearanceSettingsSection() {
    val appearanceStore = LocalAppAppearanceStore.current ?: return
    val selected by appearanceStore.appearance.collectAsState()

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        IndexLabel("Appearance")
        Panel(padding = 0.dp) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Theme",
                    style = MaterialTheme.typography.bodyLarge,
                    color = Brand.text,
                )
                SingleChoiceSegmentedButtonRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("appearancePicker"),
                ) {
                    AppAppearance.entries.forEachIndexed { idx, option ->
                        SegmentedButton(
                            selected = selected == option,
                            onClick = { appearanceStore.setAppearance(option) },
                            modifier = Modifier.testTag("appearance.${option.storageValue}"),
                            shape = SegmentedButtonDefaults.itemShape(
                                index = idx,
                                count = AppAppearance.entries.size,
                            ),
                            colors = SegmentedButtonDefaults.colors(
                                activeContainerColor = Brand.accent,
                                activeContentColor = Brand.onAccent,
                                inactiveContainerColor = Brand.raised,
                                inactiveContentColor = Brand.text,
                                activeBorderColor = Brand.accent,
                                inactiveBorderColor = Brand.separator,
                            ),
                        ) {
                            Text(option.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        Text(
            text = "System follows your device appearance automatically. Light and Dark apply right away without restarting.",
            style = MaterialTheme.typography.bodySmall,
            color = Brand.secondary,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}
