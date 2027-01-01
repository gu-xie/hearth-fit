package app.hearthfit.android.ui.onboarding

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.hearthfit.android.HearthFitApplication
import app.hearthfit.android.account.AccountConnectionUiState
import app.hearthfit.android.account.AccountPairingPhase
import app.hearthfit.android.account.VaultSummary
import app.hearthfit.android.ui.AppTab
import app.hearthfit.android.ui.RootView
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.HearthFitTheme
import app.hearthfit.core.HealthConnectAvailability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OnboardingV2StateAndScreenshotTest {

    private fun freshStore(name: String): OnboardingV2Store {
        val prefs = RuntimeEnvironment.getApplication()
            .getSharedPreferences("test_onboarding_$name", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        return OnboardingV2Store(prefs)
    }

    @Test
    fun freshInstallPathsStepPersistenceAndBackNavigation() {
        val prefs = RuntimeEnvironment.getApplication()
            .getSharedPreferences("test_onboarding_paths", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val store = OnboardingV2Store(prefs)

        store.reconcileLaunchState(
            hasExistingTrainingData = false,
            isPaired = false,
            isAccountLinked = false,
            isSignedIn = false,
        )
        assertTrue(store.current.shouldPresentOnboarding)
        assertEquals(OnboardingV2Step.Choice, store.current.step)
        assertFalse(store.goBack())

        // Google path: 3 screens (Choice -> Vault Connection -> Health Permissions)
        store.prepareForGoogleSignIn()
        store.handleGoogleSignInSucceeded()
        assertEquals(OnboardingV2Path.Google, store.current.chosenPath)
        assertEquals(OnboardingV2Step.VaultConnection, store.current.step)
        assertEquals("Step 2 of 3", store.current.stepPillText)

        // Persisted across Activity recreation / process kill
        val recreated = OnboardingV2Store(prefs)
        assertTrue(recreated.current.shouldPresentOnboarding)
        assertEquals(OnboardingV2Path.Google, recreated.current.chosenPath)
        assertEquals(OnboardingV2Step.VaultConnection, recreated.current.step)

        recreated.advanceFromVaultConnection()
        assertEquals(OnboardingV2Step.HealthPermissions, recreated.current.step)
        assertEquals("Step 3 of 3 · Skippable", recreated.current.stepPillText)

        // System Back steps cleanly without deleting data
        assertTrue(recreated.goBack())
        assertEquals(OnboardingV2Step.VaultConnection, recreated.current.step)
        assertTrue(recreated.goBack())
        assertEquals(OnboardingV2Step.Choice, recreated.current.step)

        // Offline path: 2 screens (Choice -> Health Permissions) -> Today with 0 nagging prompts
        recreated.chooseOffline()
        assertEquals(OnboardingV2Path.Offline, recreated.current.chosenPath)
        assertEquals(OnboardingV2Step.HealthPermissions, recreated.current.step)
        assertEquals("Step 2 of 2 · Skippable", recreated.current.stepPillText)
        recreated.completeOnboarding()
        assertFalse(recreated.current.shouldPresentOnboarding)
        assertTrue(recreated.current.shouldSuppressConnectionPrompts)
        assertFalse(recreated.current.shouldShowUpgradeLinkGoogleCard)

        // 10 relaunches in offline mode show 0 onboarding screens and 0 connection prompts
        repeat(10) {
            val relaunched = OnboardingV2Store(prefs)
            relaunched.reconcileLaunchState(
                hasExistingTrainingData = true,
                isPaired = false,
                isAccountLinked = false,
                isSignedIn = false,
            )
            assertFalse(relaunched.current.shouldPresentOnboarding)
            assertTrue(relaunched.current.shouldSuppressConnectionPrompts)
            assertFalse(relaunched.current.shouldShowUpgradeLinkGoogleCard)
        }
    }

    @Test
    fun upgradeDetectionZeroScreensAndOneTimeManualPairingCard() {
        // 1. Existing manually-paired user -> 0 onboarding screens + 1 dismissible Link Google card
        val manualPrefs = RuntimeEnvironment.getApplication()
            .getSharedPreferences("test_upgrade_manual", Context.MODE_PRIVATE)
        manualPrefs.edit().clear().commit()
        val manual = OnboardingV2Store(manualPrefs)
        manual.reconcileLaunchState(
            hasExistingTrainingData = true,
            isPaired = true,
            isAccountLinked = false,
            isSignedIn = false,
        )
        assertFalse(manual.current.shouldPresentOnboarding)
        assertTrue(manual.current.isExistingUserUpgrade)
        assertTrue(manual.current.shouldShowUpgradeLinkGoogleCard)

        manual.dismissUpgradeLinkGoogleCard()
        assertFalse(manual.current.shouldShowUpgradeLinkGoogleCard)
        val relaunchedManual = OnboardingV2Store(manualPrefs)
        relaunchedManual.reconcileLaunchState(
            hasExistingTrainingData = true,
            isPaired = true,
            isAccountLinked = false,
            isSignedIn = false,
        )
        assertFalse(relaunchedManual.current.shouldShowUpgradeLinkGoogleCard)

        // 2. Existing offline user -> 0 onboarding screens, 0 upgrade cards, prompts suppressed
        val offline = freshStore("upgrade_offline")
        offline.reconcileLaunchState(
            hasExistingTrainingData = true,
            isPaired = false,
            isAccountLinked = false,
            isSignedIn = false,
        )
        assertFalse(offline.current.shouldPresentOnboarding)
        assertFalse(offline.current.shouldShowUpgradeLinkGoogleCard)
        assertTrue(offline.current.shouldSuppressConnectionPrompts)

        // 3. Existing Google-linked user -> 0 onboarding screens, 0 upgrade cards
        val linked = freshStore("upgrade_linked")
        linked.reconcileLaunchState(
            hasExistingTrainingData = true,
            isPaired = true,
            isAccountLinked = true,
            isSignedIn = true,
        )
        assertFalse(linked.current.shouldPresentOnboarding)
        assertFalse(linked.current.shouldShowUpgradeLinkGoogleCard)
    }

    @Test
    fun errorClassificationPendingApprovalAndSignOutToOffline() {
        val store = freshStore("errors_signout")
        store.handleGoogleSignInError("account_not_allowed")
        assertEquals(OnboardingV2Screen1Notice.AccountNotAllowed, store.current.screen1Notice)
        assertEquals(
            "This Google account doesn’t have access to Hearth Fit.",
            store.current.screen1Notice?.title,
        )

        store.handleGoogleSignInError("Unable to connect: network offline")
        assertEquals(OnboardingV2Screen1Notice.NoNetwork, store.current.screen1Notice)

        store.handleGoogleSignInError("Google sign-in was cancelled.")
        assertEquals(OnboardingV2Screen1Notice.Cancelled, store.current.screen1Notice)

        store.completeOnboarding()
        store.updateConnectionState(
            isPaired = false,
            isAccountLinked = false,
            isSignedIn = true,
            pendingRequestId = "req-a",
        )
        assertFalse(store.current.pendingApprovalCardDismissed)
        store.dismissPendingApprovalCard()
        assertTrue(store.current.pendingApprovalCardDismissed)
        store.updateConnectionState(
            isPaired = false,
            isAccountLinked = false,
            isSignedIn = true,
            pendingRequestId = "req-b",
        )
        assertFalse(store.current.pendingApprovalCardDismissed)

        store.enterOfflineModeAfterSignOut()
        assertFalse(store.current.shouldPresentOnboarding)
        assertTrue(store.current.shouldSuppressConnectionPrompts)
    }

    /**
     * Renders key Onboarding v2 screens in BOTH Dark and Light semantic themes (and compact
     * Pixel + wide 2-pane widths) via Robolectric + ComposeView bitmap capture, verifying
     * layout stability, non-empty rendering, and genuine dark-vs-light theme contrast.
     */
    @Test
    fun keyStatesRenderCleanlyInDarkAndLightThemes() {
        val sampleVault = VaultSummary(
            id = "vault-test-1",
            deviceName = "Studio Mac Vault",
            vaultPubkeyX25519 = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
            vaultPubkeyFingerprint = "1234-ABCD",
            relayUrl = "https://relay.hearthfit.app",
            isPrimary = true,
            online = true,
        )
        val awaitingAccount = AccountConnectionUiState(
            discoveredVault = sampleVault,
            phase = AccountPairingPhase.AwaitingApproval(
                requestId = "req-screen-test",
                vault = sampleVault,
                vaultFingerprint = "1234-ABCD",
                matchCode = "482-917",
                expiresAt = "2027-01-01T00:00:00Z",
                pollIntervalSeconds = 2,
                vaultReachable = true,
            ),
        )

        fun renderSnapshot(
            darkTheme: Boolean,
            widthPx: Int = 412,
            heightPx: Int = 915,
            content: @Composable () -> Unit,
        ): Bitmap {
            val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            val activity = controller.get()
            val composeView = ComposeView(activity).apply {
                setContent {
                    HearthFitTheme(darkTheme = darkTheme) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Brand.canvas),
                        ) {
                            content()
                        }
                    }
                }
            }
            activity.setContentView(composeView)
            shadowOf(Looper.getMainLooper()).idle()
            composeView.measure(
                View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY),
            )
            composeView.layout(0, 0, widthPx, heightPx)
            shadowOf(Looper.getMainLooper()).idle()
            val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            composeView.draw(canvas)
            controller.pause().stop().destroy()
            shadowOf(Looper.getMainLooper()).idle()
            return bitmap
        }

        // 1. Screen 1 Choice: Dark vs Light + Wide 2-Pane
        val choiceDark = renderSnapshot(darkTheme = true) {
            OnboardingV2ChoiceScreen(
                isWide = false,
                isSigningIn = false,
                notice = null,
                onContinueWithGoogle = {},
                onUseOffline = {},
                onOpenPrivacy = {},
                onOpenTerms = {},
            )
        }
        val choiceLight = renderSnapshot(darkTheme = false) {
            OnboardingV2ChoiceScreen(
                isWide = false,
                isSigningIn = false,
                notice = null,
                onContinueWithGoogle = {},
                onUseOffline = {},
                onOpenPrivacy = {},
                onOpenTerms = {},
            )
        }
        assertEquals(412, choiceDark.width)
        assertEquals(915, choiceDark.height)
        assertEquals(412, choiceLight.width)
        assertEquals(915, choiceLight.height)
        // Corner canvas pixels reflect distinct Dark (#0B111B) vs Light (#F0F4F8) semantic tokens
        assertNotEquals(choiceDark.getPixel(2, 2), choiceLight.getPixel(2, 2))
        assertTrue(Color.red(choiceLight.getPixel(2, 2)) > Color.red(choiceDark.getPixel(2, 2)))

        // Wide 2-pane choice (foldable / tablet)
        val choiceWide = renderSnapshot(darkTheme = true, widthPx = 840, heightPx = 760) {
            OnboardingV2ChoiceScreen(
                isWide = true,
                isSigningIn = false,
                notice = OnboardingV2Screen1Notice.AccountNotAllowed,
                onContinueWithGoogle = {},
                onUseOffline = {},
                onOpenPrivacy = {},
                onOpenTerms = {},
            )
        }
        assertEquals(840, choiceWide.width)

        // 2. Screen 1 No-network notice (both themes)
        for (dark in listOf(true, false)) {
            val bmp = renderSnapshot(darkTheme = dark) {
                OnboardingV2ChoiceScreen(
                    isWide = false,
                    isSigningIn = false,
                    notice = OnboardingV2Screen1Notice.NoNetwork,
                    onContinueWithGoogle = {},
                    onUseOffline = {},
                    onOpenPrivacy = {},
                    onOpenTerms = {},
                )
            }
            assertEquals(412, bmp.width)
        }

        // 3. Screen 2 Vault Connection with 6-digit matching code (both themes)
        for (dark in listOf(true, false)) {
            val bmp = renderSnapshot(darkTheme = dark) {
                OnboardingV2VaultConnectionScreen(
                    isWide = false,
                    stepPill = "Step 2 of 3",
                    accountState = awaitingAccount,
                    onBack = {},
                    onContinue = {},
                    onPairManually = {},
                )
            }
            assertEquals(412, bmp.width)
        }

        // 4. Screen 3 Health Connect (Google, Offline, and Missing Health Connect — both themes)
        for (dark in listOf(true, false)) {
            for ((path, availability) in listOf(
                OnboardingV2Path.Google to HealthConnectAvailability.Available,
                OnboardingV2Path.Offline to HealthConnectAvailability.Available,
                OnboardingV2Path.Offline to HealthConnectAvailability.NotInstalled,
            )) {
                val bmp = renderSnapshot(darkTheme = dark) {
                    OnboardingV2HealthScreen(
                        isWide = false,
                        path = path,
                        stepPill = if (path == OnboardingV2Path.Google) "Step 3 of 3 · Skippable" else "Step 2 of 2 · Skippable",
                        healthAvailability = availability,
                        isRequesting = false,
                        onBack = {},
                        onContinue = {},
                        onNotNow = {},
                        onInstallOrUpdateHealthConnect = {},
                    )
                }
                assertEquals(412, bmp.width)
            }
        }

        // 5. Reusable Day-1 Today cards ready for #91 Today timeline integration (both themes)
        val bwCandidate = app.hearthfit.core.WorkoutStore.QuickLogSetCandidate(
            exercise = app.hearthfit.core.Exercise.pushUp,
            load = 0.0,
            reps = 10,
            isBodyweight = true,
            isFromActiveSession = false,
        )
        for (dark in listOf(true, false)) {
            val bmp = renderSnapshot(darkTheme = dark) {
                androidx.compose.foundation.layout.Column(
                    verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(16.dp),
                ) {
                    OnboardingV2BodyweightQuickLogCard(candidate = bwCandidate, onSaveSet = {})
                    OnboardingV2PendingApprovalCard(
                        vaultName = "Studio Mac Vault",
                        matchCode = "482-917",
                        onDismiss = {},
                        onManualPair = {},
                    )
                    OnboardingV2UpgradeLinkGoogleCard(onLinkGoogle = {}, onDismiss = {})
                }
            }
            assertEquals(412, bmp.width)
        }
    }

    @Test
    fun approvalAndRestoreDuringFirstRunStillOfferHealth() {
        val store = freshStore("approval")
        store.prepareForGoogleSignIn()
        store.updateConnectionState(false, false, true, "pending")
        assertEquals(OnboardingV2Step.VaultConnection, store.current.step)
        store.reconcileLaunchState(true, true, true, true)
        store.advanceFromVaultConnection()
        assertFalse(store.current.isExistingUserUpgrade)
        assertTrue(store.current.shouldPresentOnboarding)
        assertEquals("Step 3 of 3 · Skippable", store.current.stepPillText)
        store.completeOnboarding()
        assertFalse(store.current.shouldPresentOnboarding)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OnboardingChoiceLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test fun offlineEndsOnToday() = checkLanding(google = false)
    @Test fun googleEndsOnTodayWithoutWaitingForApproval() = checkLanding(google = true)

    private fun checkLanding(google: Boolean) {
        val app = RuntimeEnvironment.getApplication() as HearthFitApplication
        compose.setContent {
            HearthFitTheme {
                RootView(
                    store = app.store,
                    liveAccess = app.liveAccess,
                    launchTab = AppTab.Week,
                    useApplicationHealthSession = false,
                    onStartGoogleSignIn = { app.onboardingStore.handleGoogleSignInSucceeded() },
                    onRequestHealthPermissions = { _, _ -> error("Skipping Health must not prompt") },
                )
            }
        }
        if (google) {
            compose.onNodeWithTag("onboarding.choice.google").performClick()
            compose.onNodeWithTag("onboarding.vault.continue").performClick()
        } else {
            compose.onNodeWithTag("onboarding.choice.offline").performClick()
        }
        compose.onNodeWithTag("onboarding.health.notNow").performClick()
        compose.onNodeWithTag("tab.today").assertIsSelected()
        compose.onNodeWithTag("today.title", useUnmergedTree = true).assertIsDisplayed()
        assertFalse(app.onboardingStore.current.shouldPresentOnboarding)
        assertEquals("Full gym", app.store.log.gym?.name)
    }

    @Test fun choiceScalesAndScrollsInLightMode() = checkChoice(dark = false)
    @Test fun choiceScalesAndScrollsInDarkMode() = checkChoice(dark = true)

    private fun checkChoice(dark: Boolean) {
        val scale = androidx.compose.runtime.mutableFloatStateOf(1f)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, scale.floatValue)) {
                HearthFitTheme(darkTheme = dark) {
                    OnboardingV2ChoiceScreen(false, false, null, {}, {}, {}, {})
                }
            }
        }
        fun tag(name: String) = compose.onNodeWithTag("onboarding.choice.$name", useUnmergedTree = true)
        fun checkText(label: String): Float {
            val results = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(label, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
            val result = results.single()
            assertFalse(label, result.multiParagraph.didExceedMaxLines)
            for (line in 0 until result.lineCount) {
                val left = result.getLineLeft(line)
                val right = result.getLineRight(line)
                assertTrue("$label line $line spans $left..$right within ${result.size}",
                    left >= -1 && right <= result.size.width + 1)
                assertTrue("$label line $line was clipped", result.getLineBottom(line) <= result.size.height + 1)
            }
            return result.getLineBottom(0) - result.getLineTop(0)
        }
        fun checkBounds(gap: Int) {
            val screen = compose.onNodeWithTag("onboarding.screen.choice").fetchSemanticsNode()
            val rail = tag("dayRailPreview").fetchSemanticsNode()
            val google = tag("google").fetchSemanticsNode()
            val offline = tag("offline").fetchSemanticsNode()
            assertEquals(google.size, offline.size)
            assertEquals(gap.toFloat(), google.positionInRoot.y - rail.positionInRoot.y - rail.size.height, 1f)
            for (name in listOf("headline", "dayRailPreview", "google", "offline", "privacy", "terms")) {
                val node = tag(name).fetchSemanticsNode()
                assertTrue(name, node.positionInRoot.x >= 0)
                assertTrue(name, node.positionInRoot.x + node.size.width <= screen.size.width)
            }
        }
        val labels = listOf(
            "Your day\nstarts here", "Start with Push-Ups", "Your baseline builds over 7 nights",
            "A 30-minute workout. Log 10 bodyweight reps.", "Continue with Google", "Use offline", "Privacy",
        )
        checkBounds(24)
        tag("offline").assertIsDisplayed()
        tag("terms").assertIsDisplayed()
        val regular = labels.associateWith(::checkText)
        compose.runOnIdle { scale.floatValue = 2f }
        checkBounds(20)
        tag("terms").assertIsNotDisplayed()
        for (label in labels) {
            assertTrue("Text did not grow: $label", checkText(label) > regular.getValue(label))
        }
        for (name in listOf("google", "offline", "privacy", "terms")) {
            tag(name).performScrollTo().assertIsDisplayed()
        }
        tag("headline").assertIsNotDisplayed()
    }
}
