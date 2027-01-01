package app.hearthfit.android

import app.hearthfit.android.platform.HealthConnectChangeTokenStore
import app.hearthfit.android.platform.HealthConnectFeatureSupport
import app.hearthfit.android.platform.HealthConnectReadSet
import app.hearthfit.android.platform.computeReadWindow
import java.nio.file.Files
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import java.time.Duration
import java.time.Instant
import javax.xml.parsers.DocumentBuilderFactory

/**
 * §14 Criterion (37) shared parity table test & Issue #68 manifest / ProGuard / window contract.
 *
 * Reads `vault/contracts/health-read-set.json` directly from the repository root and enforces
 * 1:1 parity across `HealthConnectReadSet`, `AndroidManifest.xml`, merged release manifest,
 * and `proguard-rules.pro`.
 */
class HealthConnectV1PermissionsTest {

    private data class ReadSetContract(
        val androidPermissions: Set<String>,
        val featureGatedPermissions: Set<String>,
        val foregroundConsentOnlyPermissions: Set<String>,
        val deferredAndroidPermissions: Set<String>,
        val deferredCategories: Set<String>,
        val deferredAliases: Set<String>,
    )

    private fun loadContract(): ReadSetContract {
        val repoRoot = resolveRepoRoot()
        val contractFile = File(repoRoot, "vault/contracts/health-read-set.json")
        assertTrue(
            "Shared parity contract must exist at ${contractFile.absolutePath}",
            contractFile.isFile,
        )
        val root = Json.parseToJsonElement(contractFile.readText()).jsonObject
        val deferred = root.getValue("deferred_excluded").jsonObject

        fun stringSet(obj: Map<String, kotlinx.serialization.json.JsonElement>, key: String): Set<String> =
            obj.getValue(key).jsonArray.map { it.jsonPrimitive.content }.toSet()

        return ReadSetContract(
            androidPermissions = stringSet(root, "android_permissions"),
            featureGatedPermissions = stringSet(root, "android_feature_gated_permissions"),
            foregroundConsentOnlyPermissions = stringSet(root, "android_foreground_consent_only_permissions"),
            deferredAndroidPermissions = stringSet(deferred, "android_permissions"),
            deferredCategories = stringSet(deferred, "categories"),
            deferredAliases = stringSet(deferred, "metric_aliases"),
        )
    }

    @Test
    fun readSetMatchesSharedParityContractAndExcludesForegroundRoutesAndDeferredTypes() {
        val contract = loadContract()

        // Exact 26 permissions matching vault/contracts/health-read-set.json 1:1
        assertEquals(26, contract.androidPermissions.size)
        assertEquals(contract.androidPermissions, HealthConnectReadSet.ALL_26_READ_PERMISSIONS)
        assertEquals(contract.androidPermissions, HealthConnectReadSet.MANIFEST_READ_PERMISSIONS)

        // Cardio detail & calories fallback permissions (TotalCaloriesBurned, Distance, Exercise [cycling cadence], Steps [steps cadence])
        for (cardioPerm in listOf(
            HealthConnectReadSet.READ_EXERCISE,
            HealthConnectReadSet.READ_ACTIVE_CALORIES_BURNED,
            HealthConnectReadSet.READ_TOTAL_CALORIES_BURNED,
            HealthConnectReadSet.READ_HEART_RATE,
            HealthConnectReadSet.READ_DISTANCE,
            HealthConnectReadSet.READ_ELEVATION_GAINED,
            HealthConnectReadSet.READ_STEPS,
        )) {
            assertTrue("Missing cardio read permission $cardioPerm", cardioPerm in contract.androidPermissions)
            assertTrue("Missing cardio read permission in DATA_READ_PERMISSIONS: $cardioPerm", cardioPerm in HealthConnectReadSet.DATA_READ_PERMISSIONS)
        }

        // Zero WRITE_* permissions
        assertTrue(
            "ALL_26_READ_PERMISSIONS must contain zero WRITE_* permissions",
            HealthConnectReadSet.ALL_26_READ_PERMISSIONS.none { it.contains("WRITE", ignoreCase = true) },
        )

        // Bulk request when all features are supported = exact 25 (excludes foreground-only READ_EXERCISE_ROUTES)
        val allSupported = HealthConnectFeatureSupport(
            skinTemperature = true,
            history = true,
            background = true,
            activityIntensity = true,
        )
        val expectedBulk = contract.androidPermissions - contract.foregroundConsentOnlyPermissions
        assertEquals(25, expectedBulk.size)
        assertEquals(expectedBulk, HealthConnectReadSet.bulkRequestPermissions(allSupported))
        for (fgOnly in contract.foregroundConsentOnlyPermissions) {
            assertFalse(
                "Foreground-consent-only permission must NEVER be in bulkRequestPermissions: $fgOnly",
                fgOnly in HealthConnectReadSet.bulkRequestPermissions(allSupported),
            )
        }

        // Feature-gated exclusion for every permission in contract.android_feature_gated_permissions
        val expectedFeatureGated = setOf(
            HealthConnectReadSet.READ_ACTIVITY_INTENSITY,
            HealthConnectReadSet.READ_SKIN_TEMPERATURE,
            HealthConnectReadSet.READ_HEALTH_DATA_HISTORY,
            HealthConnectReadSet.READ_HEALTH_DATA_IN_BACKGROUND,
        )
        assertEquals(contract.featureGatedPermissions, expectedFeatureGated)

        val noneSupported = HealthConnectFeatureSupport(
            skinTemperature = false,
            history = false,
            background = false,
            activityIntensity = false,
        )
        val bulkWhenNoneSupported = HealthConnectReadSet.bulkRequestPermissions(noneSupported)
        assertEquals(expectedBulk - contract.featureGatedPermissions, bulkWhenNoneSupported)
        for (gated in contract.featureGatedPermissions) {
            assertFalse(
                "Feature-gated permission $gated must be excluded when feature is unavailable",
                gated in bulkWhenNoneSupported,
            )
        }

        // Individual toggle check for each feature-gated permission
        assertFalse(
            HealthConnectReadSet.READ_ACTIVITY_INTENSITY in
                HealthConnectReadSet.bulkRequestPermissions(allSupported.copy(activityIntensity = false)),
        )
        assertFalse(
            HealthConnectReadSet.READ_SKIN_TEMPERATURE in
                HealthConnectReadSet.bulkRequestPermissions(allSupported.copy(skinTemperature = false)),
        )
        assertFalse(
            HealthConnectReadSet.READ_HEALTH_DATA_HISTORY in
                HealthConnectReadSet.bulkRequestPermissions(allSupported.copy(history = false)),
        )
        assertFalse(
            HealthConnectReadSet.READ_HEALTH_DATA_IN_BACKGROUND in
                HealthConnectReadSet.bulkRequestPermissions(allSupported.copy(background = false)),
        )

        // unavailableFeaturePermissions returns permission names only
        val unavailableAll = HealthConnectReadSet.unavailableFeaturePermissions(noneSupported)
        assertEquals(contract.featureGatedPermissions, unavailableAll.toSet())
        assertTrue(unavailableAll.all { it.startsWith("android.permission.health.READ_") })
        assertTrue(HealthConnectReadSet.unavailableFeaturePermissions(allSupported).isEmpty())

        // Zero deferred/excluded permissions or type keys anywhere in read set
        for (deferredPerm in contract.deferredAndroidPermissions) {
            assertFalse(
                "Deferred permission must not be in ALL_26_READ_PERMISSIONS: $deferredPerm",
                deferredPerm in HealthConnectReadSet.ALL_26_READ_PERMISSIONS,
            )
        }
        val shipTypeKeys = HealthConnectReadSet.SHIP_LIST_TYPES.map { it.typeKey.lowercase() }.toSet()
        val shipPermissions = HealthConnectReadSet.SHIP_LIST_TYPES.map { it.permission }.toSet()
        for (deferredPerm in contract.deferredAndroidPermissions) {
            assertFalse(
                "Deferred permission must not be in SHIP_LIST_TYPES: $deferredPerm",
                deferredPerm in shipPermissions,
            )
        }
        val forbiddenKeys = contract.deferredCategories + contract.deferredAliases
        for (key in forbiddenKeys) {
            assertFalse(
                "Deferred type key must not appear in SHIP_LIST_TYPES: $key",
                key.lowercase() in shipTypeKeys,
            )
        }
    }

    @Test
    fun manifestAndMergedReleaseManifestMatchContract26PermissionsQueriesRationaleAndAlias() {
        val contract = loadContract()
        val appDir = resolveAndroidAppDir()
        val mainManifest = File(appDir, "src/main/AndroidManifest.xml")
        assertManifestContract(mainManifest, contract)

        val mergedReleaseManifest = File(
            appDir,
            "build/intermediates/merged_manifest/release/processReleaseMainManifest/AndroidManifest.xml",
        )
        if (mergedReleaseManifest.isFile) {
            assertManifestContract(mergedReleaseManifest, contract)
        }
    }

    @Test
    fun proguardRulesKeepHealthConnectRecordsPermissionsChangesContractsIpcAndSerializers() {
        val appDir = resolveAndroidAppDir()
        val rules = File(appDir, "proguard-rules.pro").readText()

        val requiredPatterns = listOf(
            "androidx.health.connect.client.records.**",
            "androidx.health.connect.client.permission.**",
            "androidx.health.connect.client.changes.**",
            "androidx.health.connect.client.contracts.**",
            "androidx.health.platform.client.**",
            "app.hearthfit.android.**\$\$serializer",
            "-keep enum app.hearthfit.android.**",
        )
        for (pattern in requiredPatterns) {
            assertTrue(
                "proguard-rules.pro must contain keep rule for '$pattern'",
                rules.contains(pattern),
            )
        }
    }

    @Test
    fun changeTokenStoreOneTimeCardioBackfillResetsCardioTokensOnceAndIsIdempotent() {
        val dir = Files.createTempDirectory("hc-token-backfill-test").toFile()
        try {
            val store = HealthConnectChangeTokenStore(File(dir, "tokens.json"))
            store.save("exercise_session", "tok-ex-1")
            store.save("active_calories", "tok-ac-1")
            store.save("total_calories", "tok-tc-1")
            store.save("heart_rate", "tok-hr-1")
            store.save("distance", "tok-dist-1")
            store.save("sleep_session", "tok-sleep-1")

            assertEquals(0, store.cardioBackfillVersion())
            assertTrue(store.prepareOneTimeCardioBackfillIfNeeded())

            // Cardio tokens were cleared for one-time re-read; unrelated sleep token preserved.
            assertEquals(null, store.load("exercise_session"))
            assertEquals(null, store.load("active_calories"))
            assertEquals(null, store.load("total_calories"))
            assertEquals(null, store.load("heart_rate"))
            assertEquals(null, store.load("distance"))
            assertEquals("tok-sleep-1", store.load("sleep_session"))

            // Save fresh tokens and stamp migration complete.
            store.save("exercise_session", "tok-ex-2")
            store.markCardioBackfillComplete()
            assertEquals(HealthConnectChangeTokenStore.CURRENT_CARDIO_BACKFILL_VERSION, store.cardioBackfillVersion())

            // Second sync is a no-op; tokens remain intact.
            assertFalse(store.prepareOneTimeCardioBackfillIfNeeded())
            assertEquals("tok-ex-2", store.load("exercise_session"))
            assertEquals("tok-sleep-1", store.load("sleep_session"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun computeReadWindowClampsTo30DaysWhenHistoryPermissionMissing() {
        val now = Instant.parse("2028-04-10T12:00:00Z")
        val ninetyDaysAgo = now.minus(Duration.ofDays(90))
        val fourteenDaysAgo = now.minus(Duration.ofDays(14))

        // 90d with history granted -> full 90d, historyLimited = false
        val withHistory = computeReadWindow(
            requestedStart = ninetyDaysAgo,
            now = now,
            hasHistoryPermission = true,
        )
        assertEquals(ninetyDaysAgo, withHistory.effectiveStart)
        assertFalse(withHistory.historyLimited)

        // 90d without history -> clamped to now - 30d + 1m, historyLimited = true
        val clamped = computeReadWindow(
            requestedStart = ninetyDaysAgo,
            now = now,
            hasHistoryPermission = false,
        )
        val expectedSafeStart = now.minus(Duration.ofDays(30)).plus(Duration.ofMinutes(1))
        assertEquals(expectedSafeStart, clamped.effectiveStart)
        assertTrue(clamped.historyLimited)

        // 14d without history -> full 14d, historyLimited = false
        val withinThirty = computeReadWindow(
            requestedStart = fourteenDaysAgo,
            now = now,
            hasHistoryPermission = false,
        )
        assertEquals(fourteenDaysAgo, withinThirty.effectiveStart)
        assertFalse(withinThirty.historyLimited)
    }

    private fun assertManifestContract(manifestFile: File, contract: ReadSetContract) {
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val doc = factory.newDocumentBuilder().parse(manifestFile)
        val androidNs = "http://schemas.android.com/apk/res/android"

        // 1. Exact 26 android.permission.health.* permissions, 0 WRITE_*, 0 deferred
        val declaredHealthPermissions = elementsByTag(doc, "uses-permission")
            .map { it.getAttributeNS(androidNs, "name") }
            .filter { it.startsWith("android.permission.health.") }
            .toSet()

        assertEquals(
            "Manifest (${manifestFile.name}) must declare exact 26 contract Health Connect permissions",
            contract.androidPermissions,
            declaredHealthPermissions,
        )
        assertTrue(
            "Manifest (${manifestFile.name}) must declare zero WRITE_* permissions",
            declaredHealthPermissions.none { it.contains("WRITE", ignoreCase = true) },
        )
        for (deferredPerm in contract.deferredAndroidPermissions) {
            assertFalse(
                "Manifest (${manifestFile.name}) must not declare deferred permission $deferredPerm",
                deferredPerm in declaredHealthPermissions,
            )
        }

        // 2. <queries><package android:name="com.google.android.apps.healthdata" /></queries>
        val queriedPackages = elementsByTag(doc, "queries")
            .flatMap { q -> childElements(q, "package") }
            .map { it.getAttributeNS(androidNs, "name") }
            .toSet()
        assertTrue(
            "Manifest (${manifestFile.name}) must query com.google.android.apps.healthdata",
            "com.google.android.apps.healthdata" in queriedPackages,
        )

        // 3. MainActivity declares ACTION_SHOW_PERMISSIONS_RATIONALE + CATEGORY_DEFAULT
        val mainActivity = elementsByTag(doc, "activity")
            .firstOrNull { it.getAttributeNS(androidNs, "name").endsWith(".MainActivity") }
        assertTrue("MainActivity must be declared in ${manifestFile.name}", mainActivity != null)
        val rationaleFilter = childElements(mainActivity!!, "intent-filter").firstOrNull { filter ->
            val actions = childElements(filter, "action").map { it.getAttributeNS(androidNs, "name") }
            val categories = childElements(filter, "category").map { it.getAttributeNS(androidNs, "name") }
            "androidx.health.ACTION_SHOW_PERMISSIONS_RATIONALE" in actions &&
                "android.intent.category.DEFAULT" in categories
        }
        assertTrue(
            "MainActivity must declare ACTION_SHOW_PERMISSIONS_RATIONALE with android.intent.category.DEFAULT",
            rationaleFilter != null,
        )

        // 4. <activity-alias> ViewPermissionUsageActivity for Android 14+
        val alias = elementsByTag(doc, "activity-alias").firstOrNull {
            it.getAttributeNS(androidNs, "name").endsWith("ViewPermissionUsageActivity")
        }
        assertTrue("ViewPermissionUsageActivity alias must be declared in ${manifestFile.name}", alias != null)
        assertTrue(
            "ViewPermissionUsageActivity must target .MainActivity",
            alias!!.getAttributeNS(androidNs, "targetActivity").endsWith(".MainActivity"),
        )
        assertEquals("true", alias.getAttributeNS(androidNs, "exported"))
        assertEquals(
            "android.permission.START_VIEW_PERMISSION_USAGE",
            alias.getAttributeNS(androidNs, "permission"),
        )
        val usageFilter = childElements(alias, "intent-filter").firstOrNull { filter ->
            val actions = childElements(filter, "action").map { it.getAttributeNS(androidNs, "name") }
            val categories = childElements(filter, "category").map { it.getAttributeNS(androidNs, "name") }
            "android.intent.action.VIEW_PERMISSION_USAGE" in actions &&
                "android.intent.category.HEALTH_PERMISSIONS" in categories
        }
        assertTrue(
            "ViewPermissionUsageActivity must declare VIEW_PERMISSION_USAGE + HEALTH_PERMISSIONS",
            usageFilter != null,
        )
    }

    private fun elementsByTag(doc: org.w3c.dom.Document, tag: String): List<Element> {
        val nodes = doc.getElementsByTagName(tag)
        return (0 until nodes.length).mapNotNull { nodes.item(it) as? Element }
    }

    private fun childElements(parent: Element, tag: String): List<Element> {
        val nodes = parent.getElementsByTagName(tag)
        return (0 until nodes.length).mapNotNull { nodes.item(it) as? Element }
    }

    private fun resolveAndroidAppDir(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        val candidates = listOf(
            cwd,
            File(cwd, "app"),
            File(cwd, "android/app"),
        )
        return candidates.firstOrNull { File(it, "src/main/AndroidManifest.xml").isFile }
            ?: error("Could not locate android/app directory from ${cwd.absolutePath}")
    }

    private fun resolveRepoRoot(): File {
        var dir: File? = resolveAndroidAppDir()
        while (dir != null) {
            if (File(dir, "vault/contracts/health-read-set.json").isFile) {
                return dir
            }
            dir = dir.parentFile
        }
        error("Could not locate repository root containing vault/contracts/health-read-set.json")
    }
}
