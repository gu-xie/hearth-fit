package app.hearthfit.android.live

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.hearthfit.android.ui.LocalLiveAccess
import app.hearthfit.android.ui.LocalWorkoutStore
import app.hearthfit.android.ui.rememberStoreRevision
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.IndexLabel
import app.hearthfit.android.ui.theme.MainActionButton
import app.hearthfit.android.ui.theme.Panel
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.core.StationNote
import app.hearthfit.core.StrengthProfile
import app.hearthfit.core.deleteStation
import kotlinx.coroutines.launch

private const val URL_AI_STUDIO_KEYS = "https://aistudio.google.com/api-keys"
private const val URL_GEMINI_TERMS = "https://ai.google.dev/gemini-api/terms"
private const val URL_AI_STUDIO_USAGE = "https://aistudio.google.com/usage"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveSettingsSheet(
    onDismiss: () -> Unit,
) {
    val store = LocalWorkoutStore.current
    val liveAccess = LocalLiveAccess.current
    rememberStoreRevision(store)

    val metadata by liveAccess.metadataFlow.collectAsState()
    val isCacheExpired by liveAccess.isCacheExpiredFlow.collectAsState()
    val isPaired by liveAccess.isPairedFlow.collectAsState()
    val linkNotice by liveAccess.linkNoticeFlow.collectAsState()

    val lifecycleOwner = LocalLifecycleOwner.current
    val uriHandler = LocalUriHandler.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()

    var key by remember { mutableStateOf("") }
    var agreed by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    val isUnder18 = store.log.strengthProfile?.age == StrengthProfile.AgeBand.under18

    LaunchedEffect(liveAccess) {
        liveAccess.refresh()
        liveAccess.syncWithVault()
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                key = ""
                agreed = false
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            key = ""
            agreed = false
        }
    }

    fun openExternalUrl(url: String) {
        runCatching { uriHandler.openUri(url) }
    }

    fun saveKey() {
        focusManager.clearFocus()
        val submitted = key
        key = ""
        agreed = false
        busy = true
        scope.launch {
            val ok = liveAccess.saveKey(submitted)
            busy = false
            message = if (ok) {
                if (liveAccess.isPaired) {
                    "Key saved to your Mac vault. Tap the waveform in Today, then Start Live to connect."
                } else {
                    "Key saved. Tap the waveform in Today, then Start Live to connect."
                }
            } else {
                liveAccess.lastError ?: "Couldn’t store this key. Check the value and unlock your device."
            }
        }
    }

    fun gymName(note: StationNote): String =
        store.log.gyms.firstOrNull { it.id == note.gymID }?.name ?: "Gym"

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = Brand.canvas,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Live Coach",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.text,
                    )
                },
                actions = {
                    TextButton(
                        onClick = {
                            key = ""
                            agreed = false
                            onDismiss()
                        },
                        modifier = Modifier.testTag("closeLiveSettings"),
                    ) {
                        Text("Done", color = Brand.accent, fontWeight = FontWeight.SemiBold)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Brand.canvas,
                    titleContentColor = Brand.text,
                ),
            )
        },
    ) { innerPadding ->
        val scrollState = rememberScrollState()
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .navigationBarsPadding()
                .verticalScroll(scrollState)
                .padding(horizontal = 18.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 640.dp)
                    .fillMaxWidth()
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                // Optional voice controls
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    IndexLabel("Optional voice controls")
                    Panel(padding = 14.dp) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.GraphicEq,
                                    contentDescription = null,
                                    tint = Brand.accent,
                                    modifier = Modifier.size(20.dp),
                                )
                                Text(
                                    text = "Gemini Live 1",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = Brand.accent,
                                )
                            }
                            Text(
                                text = "Talk through a set or change today’s workout. Hearth Fit checks requests on this device. You review changes before saving.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Brand.text,
                            )
                            if (isUnder18) {
                                Text(
                                    text = "Live Coach is available to adults only.",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                    color = Brand.caution,
                                )
                            } else {
                                ExternalLinkRow(
                                    label = "Create a key in Google AI Studio",
                                    onClick = { openExternalUrl(URL_AI_STUDIO_KEYS) },
                                )
                                Text(
                                    text = "Use your own paid project with Gemini API access. Set a spending cap in AI Studio. Never share your key.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Brand.secondary,
                                )
                            }
                        }
                    }
                }

                // One-line vault-wins notice (Rule 2b)
                linkNotice?.let { noticeText ->
                    Panel(padding = 14.dp) {
                        Text(
                            text = noticeText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Brand.text,
                            modifier = Modifier.testTag("liveVaultWinsNotice"),
                        )
                    }
                }

                // Expired cache notice (Rule 3)
                if (isCacheExpired) {
                    Panel(padding = 14.dp) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.Top,
                            modifier = Modifier.testTag("liveSettingsExpiredBanner"),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = Brand.caution,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = VAULT_CACHE_EXPIRED_MESSAGE,
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                color = Brand.caution,
                            )
                        }
                    }
                }

                // AI Provider Key metadata display (Rule 7: provider, set/not set, last 4, updated)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    IndexLabel("AI provider key")
                    Panel(padding = 14.dp) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            MetadataRow(label = "Provider", value = metadata.displayName)
                            Rule()
                            MetadataRow(
                                label = "Status",
                                value = when {
                                    isCacheExpired -> "Expired"
                                    metadata.configured -> "Set"
                                    else -> "Not set"
                                },
                            )
                            if (metadata.configured && !metadata.last4.isNullOrEmpty()) {
                                Rule()
                                MetadataRow(label = "Key ending", value = "••••${metadata.last4}")
                            }
                            metadata.updatedAtIso?.takeIf { it.isNotBlank() }?.let { updated ->
                                Rule()
                                MetadataRow(label = "Updated", value = updated)
                            }
                        }
                    }
                    Text(
                        text = if (isPaired) {
                            "Your Mac vault is the source of truth. This device keeps a Keystore-encrypted cache refreshed on each sync and valid for 7 days offline."
                        } else {
                            "Offline mode keeps the key locally in Android Keystore. Linking to your Mac vault later syncs it over end-to-end encryption."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.secondary,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }

                // Personal / Vault key entry
                if (!isUnder18) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        IndexLabel(if (isPaired) "Vault key" else "Personal key")
                        Panel(padding = 14.dp) {
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                OutlinedTextField(
                                    value = key,
                                    onValueChange = { key = it },
                                    label = { Text("Gemini API key") },
                                    singleLine = true,
                                    visualTransformation = PasswordVisualTransformation(),
                                    keyboardOptions = KeyboardOptions(
                                        capitalization = KeyboardCapitalization.None,
                                        autoCorrectEnabled = false,
                                        keyboardType = KeyboardType.Password,
                                        imeAction = ImeAction.Done,
                                    ),
                                    keyboardActions = KeyboardActions(
                                        onDone = {
                                            focusManager.clearFocus()
                                            if (!busy && agreed && key.trim().isNotEmpty()) saveKey()
                                        },
                                    ),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = Brand.accent,
                                        unfocusedBorderColor = Brand.separator,
                                        focusedLabelColor = Brand.accent,
                                        unfocusedLabelColor = Brand.secondary,
                                        focusedTextColor = Brand.text,
                                        unfocusedTextColor = Brand.text,
                                        cursorColor = Brand.accent,
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("liveAPIKey"),
                                )

                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("liveConsent")
                                        .toggleable(
                                            value = agreed,
                                            role = Role.Checkbox,
                                            onValueChange = { agreed = it },
                                        )
                                        .padding(vertical = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.Top,
                                ) {
                                    Checkbox(
                                        checked = agreed,
                                        onCheckedChange = null,
                                        colors = CheckboxDefaults.colors(
                                            checkedColor = Brand.accent,
                                            uncheckedColor = Brand.control,
                                            checkmarkColor = Brand.onAccent,
                                        ),
                                    )
                                    Text(
                                        text = "I’m 18 or older, use my own paid project and agree to send audio to Google when I start Live.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Brand.text,
                                        modifier = Modifier.weight(1f),
                                    )
                                }

                                MainActionButton(
                                    text = when {
                                        metadata.configured -> "Replace key"
                                        isPaired -> "Save key to Mac vault"
                                        else -> "Save key on this device"
                                    },
                                    enabled = !busy && agreed && key.trim().isNotEmpty(),
                                    onClick = ::saveKey,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("saveLiveKey"),
                                )
                            }
                        }
                        Text(
                            text = if (isPaired) {
                                "Encrypted end-to-end to your Mac vault and cached in Android Keystore on this device when unlocked. Excluded from backup and log exports. Saving never opens the mic or contacts Google."
                            } else {
                                "Stored in Android Keystore on this device and accessible only when unlocked. Excluded from backup and log exports. Saving never opens the mic or contacts Google."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.secondary,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                    }
                }

                // Configured status & Forget key
                if (metadata.configured) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Panel(padding = 14.dp) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Lock,
                                        contentDescription = null,
                                        tint = Brand.success,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Text(
                                        text = if (isPaired) {
                                            "Cached from your Mac vault"
                                        } else {
                                            "Key saved on this device"
                                        },
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                        color = Brand.text,
                                    )
                                }
                                Rule()
                                TextButton(
                                    onClick = { removing = true },
                                    enabled = !busy,
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 44.dp)
                                        .testTag("forgetLiveKey"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.DeleteOutline,
                                        contentDescription = null,
                                        tint = Brand.danger,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.size(6.dp))
                                    Text("Forget key", color = Brand.danger, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                        Text(
                            text = if (isPaired) {
                                "Removing deletes the key from your Mac vault and clears every paired phone’s cache on its next sync. Revoke a lost key in AI Studio."
                            } else {
                                "Forget removes the local copy. Revoke a lost key in AI Studio."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.secondary,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                    }
                }

                // Status message
                message?.let { statusText ->
                    Panel(padding = 14.dp) {
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Brand.text,
                        )
                    }
                }

                // Privacy and billing
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    IndexLabel("Privacy and billing")
                    Panel(padding = 14.dp) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                text = "Google receives live mic audio, including nearby voices, and brief tool acknowledgments. Google can retain data for abuse monitoring. Your project pays for API use. Speak in private and leave out sensitive details.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Brand.text,
                            )
                            Text(
                                text = "Hearth Fit clears speech and transcripts when you stop. It never sends your workout log, Health data or rack photos. Saved setup notes and priorities are included in your local JSON log.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Brand.secondary,
                            )
                            Rule()
                            ExternalLinkRow(
                                label = "Google Gemini API terms",
                                onClick = { openExternalUrl(URL_GEMINI_TERMS) },
                            )
                            ExternalLinkRow(
                                label = "Check usage and billing",
                                onClick = { openExternalUrl(URL_AI_STUDIO_USAGE) },
                            )
                        }
                    }
                }

                // Next workout priority
                store.log.coachPriority?.let { priority ->
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        IndexLabel("Next workout")
                        Panel(padding = 14.dp) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = "${priority.split.shortTitle} · ${priority.exercise.title}",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                    color = Brand.text,
                                )
                                TextButton(
                                    onClick = { store.savePriority(null) },
                                    modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                                ) {
                                    Text("Clear priority", color = Brand.danger, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }

                // Saved machine station notes
                val notes = store.log.stationNotes
                if (!notes.isNullOrEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        IndexLabel("Saved machines")
                        Panel(padding = 14.dp) {
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                notes.forEachIndexed { index, note ->
                                    if (index > 0) Rule()
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(
                                            text = note.exercise.title,
                                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                            color = Brand.text,
                                        )
                                        Text(
                                            text = "${gymName(note)} · ${note.station}",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = Brand.text,
                                        )
                                        Text(
                                            text = "Seat ${note.seat} · ${note.grip.rawValue} grip",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Brand.secondary,
                                        )
                                        TextButton(
                                            onClick = { store.save { it.deleteStation(note.id) } },
                                            modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                                        ) {
                                            Text("Remove setup", color = Brand.danger, fontWeight = FontWeight.SemiBold)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (removing) {
        AlertDialog(
            onDismissRequest = { removing = false },
            title = {
                Text(
                    if (isPaired) "Remove your key from your Mac vault?" else "Remove your key on this device?",
                    color = Brand.text,
                )
            },
            text = {
                Text(
                    if (isPaired) {
                        "Removing deletes the key from your Mac vault and clears every paired phone’s cache on its next sync."
                    } else {
                        "Forget removes the local copy stored in Android Keystore. You can add a key again later."
                    },
                    color = Brand.secondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        removing = false
                        key = ""
                        agreed = false
                        busy = true
                        scope.launch {
                            val ok = liveAccess.forgetKey()
                            busy = false
                            message = if (ok) {
                                "Key removed. Live Coach is off."
                            } else {
                                liveAccess.lastError ?: "Couldn’t remove the key. Unlock this device and retry."
                            }
                        }
                    },
                ) {
                    Text(
                        if (isPaired) "Remove from Mac vault" else "Forget on this device",
                        color = Brand.danger,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { removing = false }) {
                    Text("Cancel", color = Brand.secondary)
                }
            },
            containerColor = Brand.surface,
        )
    }
}

@Composable
private fun MetadataRow(
    label: String,
    value: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = Brand.secondary,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
            color = Brand.text,
        )
    }
}

@Composable
private fun ExternalLinkRow(
    label: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 44.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
            color = Brand.accent,
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
            contentDescription = null,
            tint = Brand.accent,
            modifier = Modifier.size(16.dp),
        )
    }
}
