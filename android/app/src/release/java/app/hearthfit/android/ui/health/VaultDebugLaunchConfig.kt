package app.hearthfit.android.ui.health

import android.content.Intent
import java.io.File

/**
 * Release no-op implementation — zero debug Vault hooks, zero cleartext overrides, strictly fail-closed HTTPS+E2EE.
 */
internal object VaultDebugLaunchConfig {
    fun hasVaultExtras(intent: Intent?): Boolean = false

    fun signatureFragment(intent: Intent?): String = ""

    fun resolveAndPersist(intent: Intent?, logFile: File): VaultSyncCredentials? = null
}
