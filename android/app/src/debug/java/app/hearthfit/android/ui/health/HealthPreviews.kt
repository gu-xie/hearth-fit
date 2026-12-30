package app.hearthfit.android.ui.health

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import app.hearthfit.android.ui.AppTab
import app.hearthfit.android.ui.HearthBottomBar
import app.hearthfit.android.ui.theme.HearthFitTheme

@Composable
private fun PreviewHealthScreen(
    initial: HealthV2UiState,
    darkTheme: Boolean = true,
) {
    var uiState by remember { mutableStateOf(initial) }
    HearthFitTheme(darkTheme = darkTheme) {
        Scaffold(bottomBar = {
            HearthBottomBar(
                selectedTab = AppTab.Health,
                unresolved = uiState.core.unresolved,
                onSelectTab = {},
                hasUnresolvedConflict = uiState.hasAnyConflict,
                badgeText = uiState.badgeText,
            )
        }) { padding ->
            Box(Modifier.padding(padding)) {
                HealthScreen(
                    state = uiState,
                    onUiChange = { uiState = it },
                    onCoreChange = { transform -> uiState = uiState.copy(core = transform(uiState.core)) },
                    onPermissions = {},
                )
            }
        }
    }
}

@Preview(name = "1. Normal (Dark)")
@Composable
private fun NormalHealthDarkPreview() =
    PreviewHealthScreen(HealthDebugFixtures.previewUiState(HealthDebugScenario.Normal), darkTheme = true)

@Preview(name = "1b. Normal (Light)")
@Composable
private fun NormalHealthLightPreview() =
    PreviewHealthScreen(HealthDebugFixtures.previewUiState(HealthDebugScenario.Normal), darkTheme = false)

@Preview(name = "2. Low Readiness (41)")
@Composable
private fun LowReadinessHealthPreview() =
    PreviewHealthScreen(HealthDebugFixtures.previewUiState(HealthDebugScenario.Low))

@Preview(name = "3. Triage Active")
@Composable
private fun TriageActiveHealthPreview() =
    PreviewHealthScreen(HealthDebugFixtures.previewUiState(HealthDebugScenario.Triage))

@Preview(name = "4. Building Baseline (<7d)")
@Composable
private fun BuildingBaselineHealthPreview() =
    PreviewHealthScreen(HealthDebugFixtures.previewUiState(HealthDebugScenario.Building))

@Preview(name = "5. Missing Permission")
@Composable
private fun MissingPermissionHealthPreview() =
    PreviewHealthScreen(HealthDebugFixtures.previewUiState(HealthDebugScenario.Permission))

@Preview(name = "6. Offline / Stale")
@Composable
private fun OfflineHealthPreview() =
    PreviewHealthScreen(HealthDebugFixtures.previewUiState(HealthDebugScenario.Offline))

@Preview(name = "7. Empty (First run)")
@Composable
private fun EmptyHealthPreview() =
    PreviewHealthScreen(HealthDebugFixtures.previewUiState(HealthDebugScenario.Empty))

@Preview(name = "8. Conflict Inbox")
@Composable
private fun ConflictInboxHealthPreview() = PreviewHealthScreen(
    HealthDebugFixtures.previewUiState(HealthDebugScenario.Conflict).let {
        it.copy(core = it.core.navigate(HealthPage.Inbox))
    },
)
