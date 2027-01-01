package app.hearthfit.android.ui.health

import android.content.Intent
import java.io.File

/**
 * Debug-only Vault launch configuration hook for live two-simulator E2EE testing against a local
 * Rust Vault server (`127.0.0.1` via `adb reverse`). Replaced by a strict no-op in `src/release/`.
 */
internal object VaultDebugLaunchConfig {
    const val EXTRA_VAULT_URL = "HEARTH_VAULT_URL"
    const val EXTRA_VAULT_DEVICE_ID = "HEARTH_VAULT_DEVICE_ID"
    const val EXTRA_VAULT_TOKEN = "HEARTH_VAULT_TOKEN"
    const val EXTRA_VAULT_PUBKEY = "HEARTH_VAULT_PUBKEY"
    const val EXTRA_VAULT_PRIVKEY_HEX = "HEARTH_VAULT_PRIVKEY_HEX"
    const val EXTRA_VAULT_CLEAR_DEBUG = "HEARTH_VAULT_CLEAR_DEBUG"

    fun hasVaultExtras(intent: Intent?): Boolean {
        if (intent == null) return false
        return intent.hasExtra(EXTRA_VAULT_URL) ||
            intent.hasExtra(EXTRA_VAULT_DEVICE_ID) ||
            intent.hasExtra(EXTRA_VAULT_TOKEN) ||
            intent.hasExtra(EXTRA_VAULT_PUBKEY) ||
            intent.getBooleanExtra(EXTRA_VAULT_CLEAR_DEBUG, false) ||
            intent.getStringExtra(EXTRA_VAULT_CLEAR_DEBUG)?.equals("true", ignoreCase = true) == true
    }

    fun signatureFragment(intent: Intent?): String {
        if (intent == null) return ""
        return listOf(
            intent.getStringExtra(EXTRA_VAULT_URL).orEmpty(),
            intent.getStringExtra(EXTRA_VAULT_DEVICE_ID).orEmpty(),
            intent.getStringExtra(EXTRA_VAULT_PUBKEY).orEmpty(),
            intent.getStringExtra(EXTRA_VAULT_TOKEN)?.hashCode()?.toString().orEmpty(),
            intent.getStringExtra(EXTRA_VAULT_PRIVKEY_HEX)?.hashCode()?.toString().orEmpty(),
            intent.getStringExtra(EXTRA_VAULT_CLEAR_DEBUG).orEmpty(),
        ).joinToString(":")
    }

    fun debugCredentialsFile(logFile: File): File =
        File("${logFile.path}.debug-vault.json")

    /**
     * Resolves debug Vault credentials from launch intent extras (persisting them alongside [logFile]
     * so force-kill + relaunch reconnects cleanly) or loads previously persisted debug credentials.
     */
    fun resolveAndPersist(intent: Intent?, logFile: File): VaultSyncCredentials? {
        val store = VaultSyncCredentialsStore(debugCredentialsFile(logFile))
        if (intent != null &&
            (intent.getBooleanExtra(EXTRA_VAULT_CLEAR_DEBUG, false) ||
                intent.getStringExtra(EXTRA_VAULT_CLEAR_DEBUG)?.equals("true", ignoreCase = true) == true)
        ) {
            store.clear()
            return null
        }

        val url = intent?.getStringExtra(EXTRA_VAULT_URL)?.trim()?.takeIf { it.isNotEmpty() }
        val deviceId = intent?.getStringExtra(EXTRA_VAULT_DEVICE_ID)?.trim()?.takeIf { it.isNotEmpty() }
        val token = intent?.getStringExtra(EXTRA_VAULT_TOKEN)?.trim()?.takeIf { it.isNotEmpty() }
        val pubkey = intent?.getStringExtra(EXTRA_VAULT_PUBKEY)?.trim()?.takeIf { it.isNotEmpty() }
        val privkey = intent?.getStringExtra(EXTRA_VAULT_PRIVKEY_HEX)?.trim()?.takeIf { it.isNotEmpty() }

        if (url != null && deviceId != null && token != null && pubkey != null) {
            val parsed = VaultSyncCredentials(
                debugBaseUrl = url,
                deviceId = deviceId,
                deviceToken = token,
                vaultPublicKeyHex = pubkey,
                allowDebugLoopbackHttp = url.startsWith("http://", ignoreCase = true),
                debugPrivateKeyHex = privkey,
            )
            if (parsed.isValid) {
                runCatching { store.save(parsed) }
                return parsed
            }
        }

        return store.loadOrNull()
    }
}
