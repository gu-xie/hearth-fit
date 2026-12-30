package app.hearthfit.android.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ThumbDown
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.ThumbDown
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.PlateShape
import app.hearthfit.android.ui.theme.isReduceMotionEnabled
import app.hearthfit.core.Exercise
import app.hearthfit.core.Preference

val Preference.displayLabel: String
    get() = when (this) {
        Preference.preferred -> "More often"
        Preference.less -> "Less often"
        Preference.excluded -> "Exclude"
        Preference.neutral -> "Neutral"
    }

private fun Preference.iconVector(active: Boolean): ImageVector = when (this) {
    Preference.preferred -> if (active) Icons.Filled.ThumbUp else Icons.Outlined.ThumbUp
    Preference.less -> if (active) Icons.Filled.ThumbDown else Icons.Outlined.ThumbDown
    Preference.excluded -> Icons.Outlined.Block
    Preference.neutral -> Icons.Outlined.Remove
}

/**
 * Tapping the selected reaction again clears it. A dislike is a ranking signal.
 * Excluding a movement is a distinct, labeled action.
 */
@Composable
fun RatingControls(
    exercise: Exercise,
    current: Preference,
    modifier: Modifier = Modifier,
    labeled: Boolean = false,
    onChange: (Preference) -> Unit,
) {
    val largeType = LocalDensity.current.fontScale > 1.3f
    val reduceMotion = isReduceMotionEnabled()
    val haptics = LocalHapticFeedback.current
    val options = remember(labeled) {
        if (labeled) {
            listOf(Preference.preferred, Preference.less, Preference.excluded)
        } else {
            listOf(Preference.preferred, Preference.less)
        }
    }

    if (labeled && largeType) {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            options.forEach { preference ->
                ReactionButton(
                    exercise = exercise,
                    preference = preference,
                    active = preference == current,
                    labeled = true,
                    largeType = true,
                    reduceMotion = reduceMotion,
                    modifier = Modifier.fillMaxWidth(),
                    onTap = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onChange(if (preference == current) Preference.neutral else preference)
                    },
                )
            }
        }
    } else {
        Row(
            modifier = modifier,
            horizontalArrangement = Arrangement.spacedBy(if (labeled) 7.dp else 0.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            options.forEach { preference ->
                ReactionButton(
                    exercise = exercise,
                    preference = preference,
                    active = preference == current,
                    labeled = labeled,
                    largeType = largeType,
                    reduceMotion = reduceMotion,
                    modifier = if (labeled) Modifier.weight(1f) else Modifier,
                    onTap = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onChange(if (preference == current) Preference.neutral else preference)
                    },
                )
            }
        }
    }
}

@Composable
private fun ReactionButton(
    exercise: Exercise,
    preference: Preference,
    active: Boolean,
    labeled: Boolean,
    largeType: Boolean,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
    onTap: () -> Unit,
) {
    val ink = when (preference) {
        Preference.excluded -> Brand.danger
        Preference.less -> Brand.caution
        else -> Brand.accent
    }
    val contentColor = if (active || (labeled && preference == Preference.excluded)) {
        ink
    } else {
        Brand.secondary
    }
    val plateShape = remember { PlateShape(cut = 7.dp) }
    val scale = remember { Animatable(1f) }

    LaunchedEffect(active, reduceMotion) {
        if (active && !reduceMotion) {
            scale.animateTo(
                targetValue = 1.24f,
                animationSpec = spring(dampingRatio = 0.5f, stiffness = Spring.StiffnessHigh),
            )
            scale.animateTo(
                targetValue = 1f,
                animationSpec = spring(dampingRatio = 0.65f, stiffness = Spring.StiffnessMedium),
            )
        } else {
            scale.snapTo(1f)
        }
    }

    val tag = if (labeled) {
        "preference.${preference.rawValue}"
    } else {
        "rate.${exercise.rawValue}.${preference.rawValue}"
    }

    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
            .testTag(tag)
            .semantics(mergeDescendants = true) {
                contentDescription = "${exercise.title}, ${preference.displayLabel.lowercase()}"
                stateDescription = if (active) "Selected" else ""
                selected = active
                role = Role.Button
                onClick(label = if (active) "Tap again to clear" else "Set exercise preference") {
                    onTap()
                    true
                }
            }
            .clickable(role = Role.Button, onClick = onTap),
        contentAlignment = Alignment.Center,
    ) {
        val bgModifier = if (labeled || active) {
            Modifier
                .then(if (labeled) Modifier.fillMaxWidth() else Modifier.padding(3.dp))
                .clip(plateShape)
                .background(if (active) ink.copy(alpha = 0.15f) else Brand.raised, plateShape)
        } else {
            Modifier
        }

        Box(
            modifier = bgModifier
                .defaultMinSize(
                    minWidth = if (labeled) 44.dp else 38.dp,
                    minHeight = if (labeled) 44.dp else 38.dp,
                )
                .padding(vertical = if (labeled) 9.dp else 0.dp, horizontal = if (labeled) 8.dp else 0.dp),
            contentAlignment = Alignment.Center,
        ) {
            val iconModifier = Modifier
                .size(20.dp)
                .graphicsLayer(scaleX = scale.value, scaleY = scale.value)

            if (largeType) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = preference.iconVector(active),
                        contentDescription = null,
                        tint = contentColor,
                        modifier = iconModifier,
                    )
                    if (labeled) {
                        Text(
                            text = preference.displayLabel,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = contentColor,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = preference.iconVector(active),
                        contentDescription = null,
                        tint = contentColor,
                        modifier = iconModifier,
                    )
                    if (labeled) {
                        Text(
                            text = preference.displayLabel,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = contentColor,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}
