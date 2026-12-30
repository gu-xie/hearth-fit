package app.pulsebridge.android.ui

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.health.connect.client.contracts.ExerciseRouteRequestContract
import app.pulsebridge.android.crypto.E2eeCrypto
import app.pulsebridge.android.crypto.X25519Keypair
import app.pulsebridge.android.sync.PendingRouteQueue
import app.pulsebridge.android.sync.PendingRouteUiModel
import app.pulsebridge.android.sync.RouteConsentState
import app.pulsebridge.android.sync.SyncCallOutcome
import app.pulsebridge.android.sync.SyncWorker
import app.pulsebridge.android.sync.VaultCredentials
import app.pulsebridge.android.sync.VaultSyncClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SyncWorker.schedule(applicationContext)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    PulseBridgeAndroidHome()
                }
            }
        }
    }
}

private fun loadStoredCredentials(context: Context): VaultCredentials? {
    val prefs = context.getSharedPreferences(SyncWorker.PREFS_NAME, Context.MODE_PRIVATE)
    val deviceId = prefs.getString("device_id", null) ?: return null
    val deviceToken = prefs.getString("device_token", null) ?: return null
    val vaultUrl = prefs.getString("vault_url", null) ?: return null
    val vaultPubHex = prefs.getString("vault_pubkey_hex", null) ?: return null
    val privHex = prefs.getString("device_privkey_hex", null) ?: return null
    return try {
        val priv = X25519PrivateKeyParameters(E2eeCrypto.hexDecode(privHex), 0)
        VaultCredentials(
            baseUrl = vaultUrl,
            deviceId = deviceId,
            deviceToken = deviceToken,
            vaultPubkeyHex = vaultPubHex,
            keypair = X25519Keypair(priv, priv.generatePublicKey()),
        )
    } catch (_: Exception) {
        null
    }
}

@Composable
fun PulseBridgeAndroidHome() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val storedCreds = remember { loadStoredCredentials(context) }

    var pendingQueue by remember { mutableStateOf(PendingRouteQueue.listAll(context)) }
    var routeModel by remember { mutableStateOf(pendingQueue.firstOrNull()) }
    var uploadStatus by remember { mutableStateOf<String?>(null) }

    // Genuine Health Connect ExerciseRouteRequestContract() extracting real GPS coordinates
    // and uploading via authenticated v2 E2EE VaultSyncClient before advancing the synchronized queue.
    val routeConsentLauncher = rememberLauncherForActivityResult(
        contract = ExerciseRouteRequestContract(),
    ) { exerciseRoute ->
        val current = routeModel ?: return@rememberLauncherForActivityResult
        if (exerciseRoute != null && exerciseRoute.route.isNotEmpty()) {
            val coords = exerciseRoute.route.map { loc ->
                Triple(loc.latitude, loc.longitude, loc.altitude?.inMeters ?: 0.0)
            }
            routeModel = current.onSystemConsentAllowed()
            val creds = storedCreds
            if (creds == null) {
                uploadStatus = "Vault credentials not paired — consented ${coords.size} pts held locally"
                return@rememberLauncherForActivityResult
            }
            scope.launch {
                val outcome = withContext(Dispatchers.IO) {
                    VaultSyncClient().attachStage2Route(creds, current.workoutId, 1, coords)
                }
                when (outcome) {
                    is SyncCallOutcome.Ok -> {
                        val (committed, remaining) = PendingRouteQueue.remove(context, current.workoutId)
                        if (committed) {
                            pendingQueue = remaining
                            routeModel = remaining.firstOrNull()
                                ?: current.onSystemConsentAllowed().onVaultRouteAttached()
                            uploadStatus = "Uploaded ${coords.size} GPS points via E2EE v2"
                        } else {
                            uploadStatus = "Uploaded ${coords.size} GPS points, but failed to persist queue update — please retry"
                        }
                    }
                    is SyncCallOutcome.DeviceRevoked -> {
                        uploadStatus = "Device revoked in Vault — re-pair required"
                    }
                    is SyncCallOutcome.VaultOffline -> {
                        uploadStatus = "Mac mini Vault offline — retry when reachable"
                    }
                    is SyncCallOutcome.Error -> {
                        uploadStatus = "Upload error (${outcome.status}): ${outcome.message}"
                    }
                }
            }
        } else {
            routeModel = current.onSystemConsentDenied()
        }
    }

    Scaffold { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "PulseBridge · Pixel + Fitbit Air",
                style = MaterialTheme.typography.headlineSmall,
            )

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = if (storedCreds != null) {
                            "Mac mini Vault · Paired (E2EE v2)"
                        } else {
                            "Mac mini Vault · Not Paired"
                        },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = when {
                            routeModel == null -> "No pending GPS route approvals · Read-only Health Connect sync"
                            routeModel!!.pendingApprovalCount > 0 ->
                                "${routeModel!!.pendingApprovalCount} GPS route needs foreground Health Connect consent"
                            else -> "Route stored in Mac mini Vault · Read-only Health Connect sync"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }

            routeModel?.let { active ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "Stage-2 GPS Route Consent · ${active.title}",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = when (active.state) {
                                RouteConsentState.PENDING_APPROVAL ->
                                    "Route coordinates remain concealed until Android Health Connect ExerciseRouteRequestContract() returns explicit user consent."
                                RouteConsentState.SYSTEM_DIALOG_OPEN ->
                                    "Waiting for Android Health Connect system confirmation…"
                                RouteConsentState.DENIED_CONCEALED ->
                                    "Route remains concealed on Pixel. Workout stays synced without GPS."
                                RouteConsentState.SENDING_E2EE ->
                                    uploadStatus ?: "Encrypting and uploading consented GPS route via E2EE v2…"
                                RouteConsentState.ATTACHED_COMPLETE ->
                                    uploadStatus ?: "GPS route confirmed stored in Mac mini Vault."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                        )

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (active.state != RouteConsentState.ATTACHED_COMPLETE) {
                                Button(onClick = {
                                    routeModel = active.openSystemConsent()
                                    routeConsentLauncher.launch(active.workoutId)
                                }) {
                                    Text("Request Health Connect Route")
                                }
                                OutlinedButton(onClick = {
                                    routeModel = active.onSystemConsentDenied()
                                }) {
                                    Text("Cancel")
                                }
                            }
                        }
                    }
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "Read-Only Health Connect Mode",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = "PulseBridge requests read-only Health Connect permissions and uploads workouts, routes, steps, distance, calories, and heart rate to your encrypted Mac mini Vault. Outbound writes and deletions to Health Connect are permanently disabled.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}
