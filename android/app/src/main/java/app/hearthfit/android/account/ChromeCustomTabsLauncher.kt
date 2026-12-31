package app.hearthfit.android.account

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent

/**
 * Launches the brokered Google OIDC sign-in flow in Chrome Custom Tabs
 * (never an embedded WebView — spec §8.2 step 2, §13 criterion 1).
 */
internal fun interface BrowserAuthLauncher {
    fun launch(url: String): Boolean
}

internal class ChromeCustomTabsAuthLauncher(
    private val context: Context,
) : BrowserAuthLauncher {
    override fun launch(url: String): Boolean {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false
        if (uri.scheme != "https" && uri.scheme != "http") return false

        val customTabsLaunched = runCatching {
            val customTabsIntent = CustomTabsIntent.Builder()
                .setShowTitle(true)
                .setShareState(CustomTabsIntent.SHARE_STATE_OFF)
                .build()
            if (context !is Activity) {
                customTabsIntent.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            customTabsIntent.launchUrl(context, uri)
            true
        }.getOrDefault(false)

        if (customTabsLaunched) return true

        // Fallback to external system browser if no Custom Tabs provider is installed
        // (still external browser — never an embedded WebView).
        return runCatching {
            val browserIntent = Intent(Intent.ACTION_VIEW, uri).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
                if (context !is Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(browserIntent)
            true
        }.getOrDefault(false)
    }
}
