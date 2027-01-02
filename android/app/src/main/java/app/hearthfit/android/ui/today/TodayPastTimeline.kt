package app.hearthfit.android.ui.today

import app.hearthfit.android.ui.health.uuid
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DirectionsRun
import androidx.compose.material.icons.rounded.DirectionsWalk
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hearthfit.android.ui.health.HealthType
import app.hearthfit.android.ui.health.rememberHealthColors
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.WrapRow
import app.hearthfit.android.ui.theme.tint
import app.hearthfit.core.WeekActivity
import app.hearthfit.core.TodayMergeStatus
import app.hearthfit.core.TodayPastFeedCardModel
import app.hearthfit.core.TodayTimelinePresentation

@Composable
internal fun TodayPastTimelineSection(
    presentation: TodayTimelinePresentation,
    onSelectCard: (TodayPastFeedCardModel) -> Unit,
    onQuickMerge: (TodayPastFeedCardModel) -> Unit,
    modifier: Modifier = Modifier,
    heading: String = "EARLIER TODAY · ${presentation.dayKind.title.uppercase()}",
) {
    if (presentation.pastFeedItems.isEmpty()) return
    val navigation = app.hearthfit.android.ui.LocalCardio.current
    val replica = app.hearthfit.android.ui.health.LocalReplica.current
    val store = app.hearthfit.android.ui.LocalWorkoutStore.current

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("today.pastSection")
            .padding(vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = heading,
                color = Brand.secondary,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                letterSpacing = 0.6.sp,
            )
            Text(
                text = "STRAIN SUM ${presentation.formattedStrainSum}",
                color = Brand.secondary,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.testTag("today.past.strainSum"),
            )
        }

        for (card in presentation.pastFeedItems) {
            TodayPastFeedCardRow(
                card = card,
                onSelect = select@{
                    if (replica != null) {
                        val row = replica.workouts.find { it.id == card.workoutId || it.uuid.toString() == card.workoutId }
                        if (row != null) navigation.canonical = row else onSelectCard(card)
                        return@select
                    }
                    val workout = store.health.workouts.firstOrNull {
                        it.activity.isCardio && it.id.toString().equals(card.workoutId, ignoreCase = true)
                    }
                    val showReport = card.kind == TodayPastFeedCardModel.Kind.CardioWorkout ||
                        card.kind == TodayPastFeedCardModel.Kind.LightActivity
                    if (workout != null && showReport) {
                        navigation.open(workout, "today")
                    } else onSelectCard(card)
                },
                onQuickMerge = { onQuickMerge(card) },
            )
        }
    }
}

@Composable
private fun TodayPastFeedCardRow(
    card: TodayPastFeedCardModel,
    onSelect: () -> Unit,
    onQuickMerge: () -> Unit,
) {
    val colors = rememberHealthColors()
    val (icon, tint) = when (card.kind) {
        TodayPastFeedCardModel.Kind.Sleep -> Icons.Rounded.Bedtime to colors.sleepRem
        TodayPastFeedCardModel.Kind.CardioWorkout -> Icons.Rounded.DirectionsRun to colors.strainCardio
        TodayPastFeedCardModel.Kind.StrengthSession -> Icons.Rounded.FitnessCenter to Brand.push
        TodayPastFeedCardModel.Kind.LightActivity -> Icons.Rounded.DirectionsWalk to WeekActivity.Rest.tint
        TodayPastFeedCardModel.Kind.ActivityBlock, TodayPastFeedCardModel.Kind.Steps ->
            Icons.Rounded.DirectionsWalk to colors.strainSteps
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .padding(top = 8.dp)
                .size(28.dp)
                .clip(CircleShape)
                .background(Brand.surface)
                .border(1.5.dp, tint, CircleShape)
                .clearAndSetSemantics {},
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(14.dp),
            )
        }

        val walk = card.walk
        if (walk != null) {
            Column(
                modifier = Modifier.weight(1f)
                    .clip(RoundedCornerShape(16.dp))
                    .border(Dp.Hairline, Brand.separator, RoundedCornerShape(16.dp))
                    .testTag("today.past.card.${card.id}")
                    .clickable(role = Role.Button, onClick = onSelect)
                    .padding(horizontal = 13.dp, vertical = 11.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text("${card.timestampLabel} · ${card.sourceLabel}", color = Brand.secondary, style = HealthType.caption)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(card.displayTitle, modifier = Modifier.weight(1f), color = Brand.secondary,
                        style = HealthType.sub.copy(fontWeight = FontWeight.SemiBold))
                    if (walk.metrics.isNotEmpty()) {
                        Text(walk.metrics, modifier = Modifier.weight(1f, fill = false), color = Brand.secondary,
                            textAlign = androidx.compose.ui.text.style.TextAlign.End, style = HealthType.captionTabular)
                    }
                }
                Text("Light activity · counts toward strain", color = Brand.secondary, style = HealthType.caption)
            }
            return@Row
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(16.dp))
                .background(Brand.surface)
                .border(1.dp, Brand.separator, RoundedCornerShape(16.dp))
                .testTag("today.past.card.${card.id}")
                .clickable(role = Role.Button, onClick = onSelect)
                .padding(horizontal = 13.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${card.timestampLabel} · ${card.sourceLabel}",
                    color = Brand.secondary,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(6.dp))
                val strainChip = card.formattedStrainChip
                if (strainChip != null) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(colors.info.surface)
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = strainChip,
                            color = Brand.accent,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.testTag("today.past.strain.${card.id}"),
                        )
                    }
                } else {
                    Text(
                        text = card.metricSummary,
                        style = HealthType.captionTabular.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.secondary,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = card.displayTitle,
                    style = HealthType.sectionHeading.copy(fontSize = 15.sp, fontWeight = FontWeight.Bold),
                    color = Brand.text,
                    modifier = Modifier.weight(1f),
                )
                if (card.formattedStrainChip != null) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = card.metricSummary,
                        style = HealthType.captionTabular.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.secondary,
                        maxLines = 1,
                    )
                }
            }

            if (card.segments.isNotEmpty()) {
                TodaySegmentBar(segments = card.segments, height = 8.dp)
                WrapRow(spacing = 8.dp, lineSpacing = 4.dp) {
                    for (seg in card.segments) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(seg.tone.color(colors)),
                            )
                            Text(
                                text = seg.label,
                                style = HealthType.caption.copy(fontSize = 11.sp),
                                color = Brand.secondary,
                            )
                        }
                    }
                }
            }

            if (card.hourlyBars.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(24.dp)
                        .clearAndSetSemantics {},
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    for (frac in card.hourlyBars) {
                        val h = (22f * frac.toFloat()).coerceAtLeast(4f).dp
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(h)
                                .clip(RoundedCornerShape(2.dp))
                                .background(colors.strainSteps.copy(alpha = 0.85f)),
                        )
                    }
                }
            }

            when (val status = card.mergeStatus) {
                TodayMergeStatus.None -> Unit
                is TodayMergeStatus.Merged -> {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.info.surface)
                            .border(1.dp, colors.info.border, RoundedCornerShape(10.dp))
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = Brand.accent,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = status.summary,
                            style = HealthType.caption.copy(fontWeight = FontWeight.SemiBold),
                            color = Brand.accent,
                        )
                    }
                }
                is TodayMergeStatus.PendingDuplicate -> {
                    WrapRow(spacing = 8.dp, lineSpacing = 6.dp) {
                        Box(
                            modifier = Modifier
                                .defaultMinSize(minHeight = 32.dp)
                                .clip(CircleShape)
                                .background(Brand.caution)
                                .testTag("today.past.mergeOneTap")
                                .clickable(role = Role.Button, onClick = onQuickMerge)
                                .padding(horizontal = 11.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "Merge in 1 tap",
                                style = HealthType.caption.copy(fontWeight = FontWeight.Bold),
                                color = colors.onCaution,
                            )
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.WarningAmber,
                                contentDescription = null,
                                tint = Brand.caution,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = status.summary,
                                style = HealthType.caption.copy(fontWeight = FontWeight.SemiBold),
                                color = Brand.caution,
                            )
                        }
                    }
                }
            }

            val takeawayText = card.takeaway
            if (!takeawayText.isNullOrBlank()) {
                Text(
                    text = takeawayText,
                    style = HealthType.caption,
                    color = Brand.secondary,
                )
            }
        }
    }
}

@Composable
internal fun TodayNowAnchor(
    nowTimeText: String,
    presentation: TodayTimelinePresentation,
    showLatestPastPeek: Boolean,
    onTapNow: () -> Unit,
    onJumpToPast: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = rememberHealthColors()
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val peekTitle = presentation.latestPastPeekTitle
        if (showLatestPastPeek && !peekTitle.isNullOrBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Brand.surface)
                    .border(1.dp, Brand.separator, RoundedCornerShape(12.dp))
                    .testTag("today.pastPeek")
                    .semantics {
                        contentDescription = "Latest completed activity: $peekTitle. Double tap to view earlier today."
                        role = Role.Button
                    }
                    .clickable(role = Role.Button, onClick = onJumpToPast)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(Brand.success),
                    )
                    Text(
                        text = peekTitle,
                        style = HealthType.captionTabular.copy(fontWeight = FontWeight.Bold),
                        color = Brand.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Earlier ↑",
                    style = HealthType.caption.copy(fontWeight = FontWeight.Bold),
                    color = Brand.accent,
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("today.nowDivider"),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(1.dp)
                    .background(colors.dayRail.nowLine),
            )
            Row(
                modifier = Modifier
                    .defaultMinSize(minHeight = 32.dp)
                    .clip(CircleShape)
                    .background(Brand.surface)
                    .border(1.dp, colors.dayRail.nowLine, CircleShape)
                    .testTag("today.nowPill")
                    .semantics {
                        contentDescription = "Now, $nowTimeText. Double tap to anchor timeline at current time."
                        role = Role.Button
                    }
                    .clickable(role = Role.Button, onClick = onTapNow)
                    .padding(horizontal = 11.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(colors.dayRail.now),
                )
                Text(
                    text = "Now · $nowTimeText",
                    color = colors.dayRail.now,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                )
            }

            val jumpLabel = presentation.completedJumpPillLabel
            if (jumpLabel != null) {
                Box(
                    modifier = Modifier
                        .defaultMinSize(minHeight = 32.dp)
                        .clip(CircleShape)
                        .background(Brand.raised)
                        .border(1.dp, Brand.separator, CircleShape)
                        .testTag("today.pastJumpPill")
                        .semantics {
                            contentDescription = "${presentation.completedSessionCount} completed today. Double tap to scroll into earlier activity."
                            role = Role.Button
                        }
                        .clickable(role = Role.Button, onClick = onJumpToPast)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = jumpLabel,
                        style = HealthType.caption.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.text,
                    )
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(1.dp)
                    .background(colors.dayRail.nowLine),
            )
        }
    }
}
