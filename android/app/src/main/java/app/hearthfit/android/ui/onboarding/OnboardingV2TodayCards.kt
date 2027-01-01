package app.hearthfit.android.ui.onboarding

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.MainActionButton
import app.hearthfit.android.ui.theme.PlateShape
import app.hearthfit.android.ui.theme.tabular
import app.hearthfit.core.WorkoutStore

/**
 * Reusable Onboarding v2 cards ready to mount inside the #91 Today timeline without
 * modifying `TodayDayRail.kt` ahead of #91 merging.
 */
@Composable
internal fun OnboardingV2BodyweightQuickLogCard(
    candidate: WorkoutStore.QuickLogSetCandidate,
    onSaveSet: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember(candidate.exercise) { mutableStateOf(false) }
    var reps by remember(candidate.exercise) { mutableStateOf(candidate.reps) }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = Brand.surface,
        border = BorderStroke(1.dp, Brand.separator),
        modifier = modifier
            .fillMaxWidth()
            .testTag("today.quickLog.card"),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = "${candidate.exercise.title} · Quick start",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.text,
                )
                Text(
                    text = "Bodyweight first set — Hearth Fit never invents starter weights.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.secondary,
                )
            }

            if (expanded) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(PlateShape(6.dp))
                        .background(Brand.canvas)
                        .border(1.dp, Brand.separator, PlateShape(6.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "${candidate.exercise.title} · Bodyweight",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Brand.text,
                        modifier = Modifier.weight(1f),
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(
                            onClick = { reps = (reps - 1).coerceAtLeast(1) },
                            modifier = Modifier.testTag("today.quickLog.minus"),
                        ) {
                            Text("−", color = Brand.text, fontWeight = FontWeight.Bold)
                        }
                        Text(
                            text = "× $reps",
                            style = MaterialTheme.typography.titleSmall.tabular,
                            color = Brand.text,
                        )
                        TextButton(
                            onClick = { reps = (reps + 1).coerceAtMost(100) },
                            modifier = Modifier.testTag("today.quickLog.plus"),
                        ) {
                            Text("+", color = Brand.text, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                MainActionButton(
                    onClick = {
                        val chosen = reps
                        expanded = false
                        onSaveSet(chosen)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("today.quickLog.saveSet"),
                ) {
                    Text("Save set")
                }
            } else {
                MainActionButton(
                    onClick = {
                        reps = candidate.reps
                        expanded = true
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("today.quickLog.open"),
                ) {
                    Text("+ Log a set")
                }
            }
        }
    }
}

@Composable
internal fun OnboardingV2PendingApprovalCard(
    vaultName: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = Brand.surface,
        border = BorderStroke(1.dp, Brand.caution.copy(alpha = 0.45f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("today.stop.pendingApproval"),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Connecting to $vaultName",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.text,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("today.pendingApproval.dismiss"),
                ) {
                    Text("Hide", color = Brand.secondary)
                }
            }

            Text(
                text = "Sync starts automatically when your Mac is online. You can keep logging workouts on this phone.",
                style = MaterialTheme.typography.bodySmall,
                color = Brand.secondary,
            )
        }
    }
}

@Composable
internal fun OnboardingV2UpgradeLinkGoogleCard(
    onLinkGoogle: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = Brand.surface,
        border = BorderStroke(1.dp, Brand.separator),
        modifier = modifier
            .fillMaxWidth()
            .testTag("today.stop.upgradeLinkGoogle"),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Link Google to find your vault from other devices.",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.text,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("today.upgradeLinkGoogle.dismiss"),
                ) {
                    Text("Dismiss", color = Brand.secondary)
                }
            }

            Text(
                text = "Your current connection keeps working. Link Google anytime to discover your Mac vault across devices.",
                style = MaterialTheme.typography.bodySmall,
                color = Brand.secondary,
            )

            OutlinedButton(
                onClick = onLinkGoogle,
                shape = PlateShape(6.dp),
                border = BorderStroke(1.dp, Brand.separator),
                modifier = Modifier
                    .defaultMinSize(minHeight = 40.dp)
                    .testTag("today.upgradeLinkGoogle.action"),
            ) {
                Text("Link Google", color = Brand.text, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
