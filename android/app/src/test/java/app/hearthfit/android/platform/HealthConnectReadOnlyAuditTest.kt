package app.hearthfit.android.platform

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class HealthConnectReadOnlyAuditTest {

    @Test
    fun healthConnectAdapterRequestsStrictlyReadOnlyPermissions() {
        val workoutPerms = HealthConnectAdapter.WORKOUT_READ_PERMISSIONS
        val metricsPerms = HealthConnectAdapter.METRICS_READ_PERMISSIONS
        val requestedBase = HealthConnectAdapter.readPermissions(includeMetrics = false)
        val requestedFull = HealthConnectAdapter.readPermissions(includeMetrics = true)

        assertTrue(workoutPerms.isNotEmpty())
        assertTrue(metricsPerms.isNotEmpty())

        for (permSet in listOf(workoutPerms, metricsPerms, requestedBase, requestedFull)) {
            assertTrue(
                "HealthConnectAdapter must never request write permissions: $permSet",
                permSet.none { it.contains("WRITE", ignoreCase = true) },
            )
            assertTrue(
                "Every requested Health Connect permission must be READ_*: $permSet",
                permSet.all { it.startsWith("android.permission.health.READ_") },
            )
        }
    }

    @Test
    fun manifestAndAdapterDeclareZeroWritePermissionsAndZeroWriteCalls() {
        val appDir = resolveAndroidAppDir()

        val manifest = File(appDir, "src/main/AndroidManifest.xml").readText()
        assertTrue(
            "AndroidManifest.xml must declare read-only Health Connect exercise permission",
            manifest.contains("android.permission.health.READ_EXERCISE"),
        )
        assertFalse(
            "AndroidManifest.xml must declare 0 Health Connect WRITE_* permissions",
            manifest.contains("android.permission.health.WRITE_"),
        )

        val adapterSource = File(
            appDir,
            "src/main/java/app/hearthfit/android/platform/HealthConnectAdapter.kt",
        ).readText()
        val forbiddenApis = listOf(
            "getWritePermission",
            "insertRecords",
            "updateRecords",
            "deleteRecords",
        )
        for (api in forbiddenApis) {
            assertFalse(
                "HealthConnectAdapter.kt must not reference Health Connect mutation API '$api'",
                adapterSource.contains(api),
            )
        }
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
}
