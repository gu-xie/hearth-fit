package app.hearthfit.android.ui.journal

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.IndexLabel
import app.hearthfit.android.ui.theme.PlateShape
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.tabular
import app.hearthfit.core.Exercise
import app.hearthfit.core.ExportedSet
import app.hearthfit.core.Gym
import app.hearthfit.core.SavedRoutine
import app.hearthfit.core.TrainingSession
import app.hearthfit.core.WorkoutExportDocument
import app.hearthfit.core.WorkoutExportEntry
import app.hearthfit.core.WorkoutExportFormatter
import app.hearthfit.core.WorkoutExportOptions
import app.hearthfit.core.WorkoutPlan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.ceil

sealed class WorkoutExportSource {
    data class Session(val session: TrainingSession) : WorkoutExportSource()
    data class Routine(val routine: SavedRoutine, val gym: Gym? = null) : WorkoutExportSource()
    data class Plan(
        val plan: WorkoutPlan,
        val title: String? = null,
        val unresolved: Set<Exercise> = emptySet(),
    ) : WorkoutExportSource()

    fun document(options: WorkoutExportOptions = WorkoutExportOptions()): WorkoutExportDocument = when (this) {
        is Session -> WorkoutExportFormatter.format(session = session, options = options)
        is Routine -> WorkoutExportFormatter.format(routine = routine, gym = gym, options = options)
        is Plan -> WorkoutExportFormatter.format(
            plan = plan,
            title = title,
            unresolved = unresolved,
            options = options,
        )
    }

    val hasRIRData: Boolean
        get() = when (this) {
            is Session -> session.completed.any { set ->
                val rir = set.repsInReserve ?: return@any false
                rir in 0..4
            }
            is Routine, is Plan -> false
        }

    val hasWarmups: Boolean
        get() = when (this) {
            is Session -> session.completed.any { it.actual.isWarmup }
            is Routine -> routine.lifts.any { lift -> lift.sets.any { it.isWarmup } }
            is Plan -> plan.lifts.any { lift -> lift.sets.any { it.isWarmup } }
        }
}

@Composable
fun WorkoutExportActions(
    session: TrainingSession,
    modifier: Modifier = Modifier,
) {
    WorkoutExportActions(source = WorkoutExportSource.Session(session), modifier = modifier)
}

@Composable
fun WorkoutExportActions(
    routine: SavedRoutine,
    gym: Gym? = null,
    modifier: Modifier = Modifier,
) {
    WorkoutExportActions(source = WorkoutExportSource.Routine(routine, gym), modifier = modifier)
}

@Composable
fun WorkoutExportActions(
    plan: WorkoutPlan,
    title: String? = null,
    unresolved: Set<Exercise> = emptySet(),
    modifier: Modifier = Modifier,
) {
    WorkoutExportActions(source = WorkoutExportSource.Plan(plan, title, unresolved), modifier = modifier)
}

@Composable
fun WorkoutExportActions(
    source: WorkoutExportSource,
    modifier: Modifier = Modifier,
) {
    val clipboard = LocalClipboardManager.current
    val haptics = LocalHapticFeedback.current
    val largeType = LocalDensity.current.fontScale > 1.3f
    val scope = rememberCoroutineScope()

    var showSheet by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    var resetJob by remember { mutableStateOf<Job?>(null) }

    val shape = remember { PlateShape(cut = 7.dp) }

    val copyButton: @Composable (Modifier) -> Unit = { btnMod ->
        Row(
            modifier = btnMod
                .defaultMinSize(minHeight = 44.dp)
                .testTag("copyForBevel")
                .clip(shape)
                .background(if (copied) Brand.success else Brand.accent, shape)
                .clickable(role = Role.Button) {
                    val doc = source.document()
                    clipboard.setText(AnnotatedString(doc.plainText))
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    copied = true
                    resetJob?.cancel()
                    resetJob = scope.launch {
                        delay(2_000L)
                        copied = false
                    }
                }
                .padding(horizontal = 10.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (copied) Icons.Rounded.Check else Icons.Outlined.ContentCopy,
                contentDescription = null,
                tint = Brand.onAccent,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = if (copied) "Copied" else "Copy for Bevel",
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                color = Brand.onAccent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    val exportButton: @Composable (Modifier) -> Unit = { btnMod ->
        Row(
            modifier = btnMod
                .defaultMinSize(minHeight = 44.dp)
                .testTag("openBevelExport")
                .clip(shape)
                .background(Brand.raised, shape)
                .border(0.8.dp, Brand.separator, shape)
                .clickable(role = Role.Button) { showSheet = true }
                .padding(horizontal = 10.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Share,
                contentDescription = null,
                tint = Brand.text,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "Export / Image",
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                color = Brand.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    if (largeType) {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            copyButton(Modifier.fillMaxWidth())
            exportButton(Modifier.fillMaxWidth())
        }
    } else {
        Row(
            modifier = modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            copyButton(Modifier.weight(1f))
            exportButton(Modifier.weight(1f))
        }
    }

    if (showSheet) {
        WorkoutExportSheet(
            source = source,
            onDismiss = { showSheet = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkoutExportSheet(
    source: WorkoutExportSource,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    var includeWarmups by remember { mutableStateOf(true) }
    var includeRPE by remember { mutableStateOf(true) }
    var copied by remember { mutableStateOf(false) }
    var resetJob by remember { mutableStateOf<Job?>(null) }
    var cardFile by remember { mutableStateOf<File?>(null) }

    val options = remember(includeWarmups, includeRPE) {
        WorkoutExportOptions(includeWarmups = includeWarmups, includeRPE = includeRPE)
    }
    val document = remember(source, options) { source.document(options) }
    val shareFilename = remember(document.title) {
        val cleaned = document.title
            .lowercase()
            .replace("— hearth fit", "")
            .trim()
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
        if (cleaned.isEmpty()) "hearth-fit-workout.png" else "$cleaned-hearth-fit.png"
    }

    LaunchedEffect(document, shareFilename) {
        cardFile = withContext(Dispatchers.Default) {
            renderWorkoutLogCardPng(context, document, shareFilename)
        }
    }

    val panelShape = remember { PlateShape(cut = 8.dp) }
    val buttonShape = remember { PlateShape(cut = 9.dp) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .background(Brand.canvas)
                .systemBarsPadding(),
            containerColor = Brand.canvas,
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            text = "Export for Bevel",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        )
                    },
                    actions = {
                        TextButton(
                            onClick = onDismiss,
                            modifier = Modifier.testTag("closeBevelExport"),
                        ) {
                            Text("Done", fontWeight = FontWeight.SemiBold, color = Brand.accent)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Brand.canvas,
                        titleContentColor = Brand.text,
                        actionIconContentColor = Brand.accent,
                    ),
                )
            },
        ) { padding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState()),
                contentAlignment = Alignment.TopCenter,
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(max = 640.dp)
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Text(
                        text = "Paste into Bevel Intelligence / Describe a Routine, or share the log card image into Bevel’s Log Workout → Import a Photo.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.secondary,
                    )

                    if (source.hasWarmups || source.hasRIRData) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(panelShape)
                                .background(Brand.surface, panelShape)
                                .border(0.7.dp, Brand.separator, panelShape)
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                        ) {
                            if (source.hasWarmups) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "Include warm-up sets",
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                        color = Brand.text,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Switch(
                                        checked = includeWarmups,
                                        onCheckedChange = { includeWarmups = it },
                                        colors = SwitchDefaults.colors(
                                            checkedThumbColor = Brand.onAccent,
                                            checkedTrackColor = Brand.accent,
                                        ),
                                        modifier = Modifier.testTag("exportIncludeWarmups"),
                                    )
                                }
                            }
                            if (source.hasWarmups && source.hasRIRData) {
                                Rule()
                            }
                            if (source.hasRIRData) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "Include RPE (from RIR)",
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                        color = Brand.text,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Switch(
                                        checked = includeRPE,
                                        onCheckedChange = { includeRPE = it },
                                        colors = SwitchDefaults.colors(
                                            checkedThumbColor = Brand.onAccent,
                                            checkedTrackColor = Brand.accent,
                                        ),
                                        modifier = Modifier.testTag("exportIncludeRPE"),
                                    )
                                }
                            }
                        }
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(panelShape)
                            .background(Brand.surface, panelShape)
                            .border(0.9.dp, Brand.accent.copy(alpha = 0.45f), panelShape)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IndexLabel("Bevel Export Preview")
                            Spacer(modifier = Modifier.weight(1f))
                            document.totalVolumeDisplay?.let { volume ->
                                IndexLabel(volume, tint = Brand.accent)
                            }
                        }
                        SelectionContainer {
                            Text(
                                text = document.plainText,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.sp,
                                ),
                                color = Brand.text,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 46.dp)
                                .testTag("exportCopyText")
                                .clip(buttonShape)
                                .background(if (copied) Brand.success else Brand.accent, buttonShape)
                                .clickable(role = Role.Button) {
                                    clipboard.setText(AnnotatedString(document.plainText))
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    copied = true
                                    resetJob?.cancel()
                                    resetJob = scope.launch {
                                        delay(2_000L)
                                        copied = false
                                    }
                                }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = if (copied) Icons.Rounded.CheckCircle else Icons.Outlined.ContentCopy,
                                contentDescription = null,
                                tint = Brand.onAccent,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = if (copied) "Copied to clipboard" else "Copy workout text",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = Brand.onAccent,
                            )
                        }

                        val readyFile = cardFile
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 46.dp)
                                .testTag("exportShareImage")
                                .clip(buttonShape)
                                .background(Brand.raised, buttonShape)
                                .border(0.9.dp, Brand.separator, buttonShape)
                                .clickable(enabled = readyFile != null, role = Role.Button) {
                                    if (readyFile != null) {
                                        sharePngFile(context, readyFile, document.title)
                                    }
                                }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Image,
                                contentDescription = null,
                                tint = if (readyFile != null) Brand.text else Brand.secondary,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = if (readyFile != null) "Share log card image" else "Preparing log card image…",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = if (readyFile != null) Brand.text else Brand.secondary,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * High-contrast light-paper print card sized for crisp OCR in Bevel's Import a Photo.
 */
@Composable
fun WorkoutLogCardView(
    document: WorkoutExportDocument,
    modifier: Modifier = Modifier,
) {
    val ink = Color(0xFF101925)
    val mutedInk = Color(0xFF475569)
    val steel = Color(0xFF0964BB)
    val hairline = Color(0xFFCBD5E1)
    val panelTint = Color(0xFFF1F5F9)
    val blockShape = remember { PlateShape(5.dp) }
    val badgeShape = remember { PlateShape(3.dp) }
    val footerShape = remember { PlateShape(4.dp) }

    Column(
        modifier = modifier
            .widthIn(max = 420.dp)
            .fillMaxWidth()
            .background(Color.White)
            .padding(22.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "HEARTH FIT · WORKOUT LOG",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.1.sp,
                    fontSize = 10.sp,
                ),
                color = steel,
            )
            Text(
                text = document.title.replace(" — Hearth Fit", ""),
                style = MaterialTheme.typography.titleLarge.copy(
                    fontWeight = FontWeight.Bold,
                    fontSize = 22.sp,
                ),
                color = ink,
            )
            Text(
                text = document.subtitle,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontWeight = FontWeight.Medium,
                    fontSize = 13.sp,
                ),
                color = mutedInk,
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(2.dp)
                .background(steel),
        )

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            document.entries.forEach { entry ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(blockShape)
                        .background(panelTint, blockShape)
                        .border(0.9.dp, hairline, blockShape)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = entry.label,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp,
                            ),
                            color = Color.White,
                            modifier = Modifier
                                .background(steel, badgeShape)
                                .padding(horizontal = 7.dp, vertical = 3.dp),
                        )
                        Text(
                            text = entry.canonicalName,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.5.sp,
                            ),
                            color = ink,
                            modifier = Modifier.weight(1f),
                        )
                        if (entry.isCore) {
                            Text(
                                text = "CORE",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 9.5.sp,
                                ),
                                color = steel,
                                modifier = Modifier
                                    .border(0.8.dp, steel.copy(alpha = 0.6f), RoundedCornerShape(3.dp))
                                    .padding(horizontal = 5.dp, vertical = 2.dp),
                            )
                        }
                    }

                    entry.supersetPartnerLabel?.let { partner ->
                        Text(
                            text = partner,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 11.sp,
                            ),
                            color = steel,
                        )
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        entry.sets.forEach { set ->
                            LogCardSetRow(set = set, ink = ink, mutedInk = mutedInk, steel = steel)
                        }
                    }
                }
            }
        }

        val setsLabel = if (document.workingSetCount == 1) "1 working set" else "${document.workingSetCount} working sets"
        val exLabel = if (document.exerciseCount == 1) "1 exercise" else "${document.exerciseCount} exercises"
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(footerShape)
                .background(panelTint, footerShape)
                .border(0.9.dp, hairline, footerShape)
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "$setsLabel · $exLabel",
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 12.sp,
                ).tabular,
                color = ink,
                modifier = Modifier.weight(1f),
            )
            document.totalVolumeDisplay?.let { volume ->
                Text(
                    text = "$volume volume",
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                    ).tabular,
                    color = steel,
                )
            }
        }
    }
}

@Composable
private fun LogCardSetRow(
    set: ExportedSet,
    ink: Color,
    mutedInk: Color,
    steel: Color,
) {
    val repsText = if (set.loadDisplay == "Bodyweight" || set.loadDisplay == "Resistance band") {
        "${set.reps} ${if (set.reps == 1) "rep" else "reps"}"
    } else {
        "× ${set.reps}"
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = if (set.isWarmup) "Warm-up ${set.index}" else "Set ${set.index}",
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = FontFamily.Monospace,
                fontWeight = if (set.isWarmup) FontWeight.Medium else FontWeight.SemiBold,
                fontSize = 12.sp,
            ),
            color = if (set.isWarmup) mutedInk else ink,
            modifier = Modifier.width(78.dp),
        )
        Text(
            text = set.loadDisplay,
            style = MaterialTheme.typography.bodySmall.copy(
                fontWeight = if (set.isWarmup) FontWeight.Normal else FontWeight.SemiBold,
                fontSize = 12.5.sp,
            ).tabular,
            color = if (set.isWarmup) mutedInk else ink,
        )
        Text(
            text = repsText,
            style = MaterialTheme.typography.bodySmall.copy(
                fontWeight = if (set.isWarmup) FontWeight.Normal else FontWeight.SemiBold,
                fontSize = 12.5.sp,
            ).tabular,
            color = if (set.isWarmup) mutedInk else ink,
            modifier = Modifier.weight(1f),
        )
        set.rpe?.let { rpe ->
            Text(
                text = "RPE $rpe",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 10.5.sp,
                ),
                color = steel,
                modifier = Modifier
                    .background(Color.White, RoundedCornerShape(3.dp))
                    .border(0.7.dp, steel.copy(alpha = 0.45f), RoundedCornerShape(3.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
    }
}

private fun sharePngFile(context: Context, file: File, title: String) {
    runCatching {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, title).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }
}

/**
 * Renders a crisp 840px-wide (2× of 420dp) light-paper PNG log card into `cache/exports/`
 * for OCR import into Bevel or sharing anywhere on Android.
 */
private fun renderWorkoutLogCardPng(
    context: Context,
    document: WorkoutExportDocument,
    filename: String,
): File? = runCatching {
    val scale = 2f
    val widthPx = (420f * scale).toInt()
    val pad = 22f * scale
    val contentWidth = widthPx - pad * 2f

    val inkColor = 0xFF101925.toInt()
    val mutedColor = 0xFF475569.toInt()
    val steelColor = 0xFF0964BB.toInt()
    val hairlineColor = 0xFFCBD5E1.toInt()
    val panelColor = 0xFFF1F5F9.toInt()

    val eyebrowPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = steelColor
        textSize = 10f * scale
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        letterSpacing = 0.08f
    }
    val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = inkColor
        textSize = 22f * scale
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    val subtitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = mutedColor
        textSize = 13f * scale
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
    }
    val badgePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        textSize = 12f * scale
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    val exTitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = inkColor
        textSize = 14.5f * scale
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    val partnerPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = steelColor
        textSize = 11f * scale
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    val setMonoBold = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = inkColor
        textSize = 12f * scale
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    val setMonoMuted = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = mutedColor
        textSize = 12f * scale
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
    }
    val setTextBold = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = inkColor
        textSize = 12.5f * scale
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    val setTextMuted = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = mutedColor
        textSize = 12.5f * scale
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
    }
    val rpePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = steelColor
        textSize = 10.5f * scale
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    val footerPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = inkColor
        textSize = 12f * scale
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    val footerSteelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = steelColor
        textSize = 12f * scale
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    fun makeLayout(text: String, paint: TextPaint, maxW: Int): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, maxW.coerceAtLeast(1))
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(false)
            .build()

    fun plateRectPath(left: Float, top: Float, width: Float, height: Float, cut: Float): Path {
        val d = minOf(cut, width / 3f, height / 3f)
        val r = left + width
        val b = top + height
        return Path().apply {
            moveTo(left + d, top)
            lineTo(r, top)
            lineTo(r, b - d)
            lineTo(r - d, b)
            lineTo(left, b)
            lineTo(left, top + d)
            close()
        }
    }

    val cleanTitle = document.title.replace(" — Hearth Fit", "")
    val titleLayout = makeLayout(cleanTitle, titlePaint, contentWidth.toInt())
    val subtitleLayout = makeLayout(document.subtitle, subtitlePaint, contentWidth.toInt())

    data class MeasuredEntry(
        val entry: WorkoutExportEntry,
        val nameLayout: StaticLayout,
        val badgeW: Float,
        val height: Float,
    )

    val entryPadH = 12f * scale
    val entryPadV = 10f * scale
    val setRowHeight = 20f * scale
    val measuredEntries = document.entries.map { entry ->
        val badgeW = badgePaint.measureText(entry.label) + 14f * scale
        val coreReserve = if (entry.isCore) 48f * scale else 0f
        val nameMaxW = (contentWidth - entryPadH * 2f - badgeW - 12f * scale - coreReserve).toInt()
        val nameLayout = makeLayout(entry.canonicalName, exTitlePaint, nameMaxW)
        val headerH = maxOf(22f * scale, nameLayout.height.toFloat())
        val partnerH = if (entry.supersetPartnerLabel != null) 18f * scale else 0f
        val setsH = entry.sets.size * setRowHeight
        val h = entryPadV * 2f + headerH + partnerH + 6f * scale + setsH
        MeasuredEntry(entry, nameLayout, badgeW, h)
    }

    val footerH = 38f * scale
    val totalHeight = pad +
        14f * scale + 4f * scale + titleLayout.height + 4f * scale + subtitleLayout.height +
        14f * scale + 2f * scale + 14f * scale +
        measuredEntries.sumOf { (it.height + 10f * scale).toDouble() }.toFloat() +
        4f * scale + footerH + pad

    val bitmap = Bitmap.createBitmap(widthPx, ceil(totalHeight).toInt().coerceAtLeast(100), Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(0xFFFFFFFF.toInt())

    val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.9f * scale
    }

    var y = pad
    canvas.drawText("HEARTH FIT · WORKOUT LOG", pad, y + 10f * scale, eyebrowPaint)
    y += 16f * scale

    canvas.save()
    canvas.translate(pad, y)
    titleLayout.draw(canvas)
    canvas.restore()
    y += titleLayout.height + 4f * scale

    canvas.save()
    canvas.translate(pad, y)
    subtitleLayout.draw(canvas)
    canvas.restore()
    y += subtitleLayout.height + 14f * scale

    fillPaint.color = steelColor
    canvas.drawRect(pad, y, pad + contentWidth, y + 2f * scale, fillPaint)
    y += 2f * scale + 14f * scale

    for (item in measuredEntries) {
        val blockPath = plateRectPath(pad, y, contentWidth, item.height, 5f * scale)
        fillPaint.color = panelColor
        canvas.drawPath(blockPath, fillPaint)
        strokePaint.color = hairlineColor
        canvas.drawPath(blockPath, strokePaint)

        var innerY = y + entryPadV
        val leftX = pad + entryPadH
        val badgeH = 20f * scale
        val badgePath = plateRectPath(leftX, innerY, item.badgeW, badgeH, 3f * scale)
        fillPaint.color = steelColor
        canvas.drawPath(badgePath, fillPaint)
        canvas.drawText(
            item.entry.label,
            leftX + 7f * scale,
            innerY + 14.5f * scale,
            badgePaint,
        )

        val nameX = leftX + item.badgeW + 8f * scale
        canvas.save()
        canvas.translate(nameX, innerY + 1f * scale)
        item.nameLayout.draw(canvas)
        canvas.restore()

        if (item.entry.isCore) {
            val coreW = rpePaint.measureText("CORE") + 10f * scale
            val coreX = pad + contentWidth - entryPadH - coreW
            val coreRect = RectF(coreX, innerY + 2f * scale, coreX + coreW, innerY + 18f * scale)
            strokePaint.color = steelColor
            canvas.drawRoundRect(coreRect, 3f * scale, 3f * scale, strokePaint)
            canvas.drawText("CORE", coreX + 5f * scale, innerY + 14f * scale, rpePaint)
        }

        innerY += maxOf(22f * scale, item.nameLayout.height.toFloat()) + 4f * scale

        item.entry.supersetPartnerLabel?.let { partner ->
            canvas.drawText(partner, leftX + 2f * scale, innerY + 11f * scale, partnerPaint)
            innerY += 18f * scale
        }

        innerY += 2f * scale
        for (set in item.entry.sets) {
            val labelText = if (set.isWarmup) "Warm-up ${set.index}" else "Set ${set.index}"
            val repsText = if (set.loadDisplay == "Bodyweight" || set.loadDisplay == "Resistance band") {
                "${set.reps} ${if (set.reps == 1) "rep" else "reps"}"
            } else {
                "× ${set.reps}"
            }
            val monoP = if (set.isWarmup) setMonoMuted else setMonoBold
            val txtP = if (set.isWarmup) setTextMuted else setTextBold
            val baseline = innerY + 14f * scale
            canvas.drawText(labelText, leftX, baseline, monoP)
            canvas.drawText("${set.loadDisplay}  $repsText", leftX + 86f * scale, baseline, txtP)

            set.rpe?.let { rpe ->
                val rpeText = "RPE $rpe"
                val pillW = rpePaint.measureText(rpeText) + 12f * scale
                val pillX = pad + contentWidth - entryPadH - pillW
                val pillRect = RectF(pillX, innerY + 2f * scale, pillX + pillW, innerY + 18f * scale)
                fillPaint.color = 0xFFFFFFFF.toInt()
                canvas.drawRoundRect(pillRect, 3f * scale, 3f * scale, fillPaint)
                strokePaint.color = steelColor
                canvas.drawRoundRect(pillRect, 3f * scale, 3f * scale, strokePaint)
                canvas.drawText(rpeText, pillX + 6f * scale, innerY + 14f * scale, rpePaint)
            }
            innerY += setRowHeight
        }

        y += item.height + 10f * scale
    }

    y += 4f * scale
    val footerPath = plateRectPath(pad, y, contentWidth, footerH, 4f * scale)
    fillPaint.color = panelColor
    canvas.drawPath(footerPath, fillPaint)
    strokePaint.color = hairlineColor
    canvas.drawPath(footerPath, strokePaint)

    val setsLabel = if (document.workingSetCount == 1) "1 working set" else "${document.workingSetCount} working sets"
    val exLabel = if (document.exerciseCount == 1) "1 exercise" else "${document.exerciseCount} exercises"
    val footerBaseline = y + 23f * scale
    canvas.drawText("$setsLabel · $exLabel", pad + 12f * scale, footerBaseline, footerPaint)
    document.totalVolumeDisplay?.let { volume ->
        val volText = "$volume volume"
        val volW = footerSteelPaint.measureText(volText)
        canvas.drawText(volText, pad + contentWidth - 12f * scale - volW, footerBaseline, footerSteelPaint)
    }

    val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
    val outFile = File(exportDir, filename)
    FileOutputStream(outFile).use { stream ->
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
        stream.flush()
    }
    bitmap.recycle()
    outFile
}.getOrNull()
