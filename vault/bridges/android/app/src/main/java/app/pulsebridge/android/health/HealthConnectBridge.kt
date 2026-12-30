package app.pulsebridge.android.health

import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.changes.Change
import androidx.health.connect.client.changes.DeletionChange
import androidx.health.connect.client.changes.UpsertionChange
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ElevationGainedRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.request.ChangesTokenRequest
import kotlin.reflect.KClass

data class ChangePageResult(
    val upsertedRecords: List<Record>,
    val deletedIds: List<String>,
    val nextToken: String,
    val tokenExpired: Boolean,
)

/**
 * Strictly read-only Health Connect delta-sync coordinator enforcing:
 * 1. Read-only Health Connect permissions (`READ_ONLY_PERMISSIONS`; 0 write permissions).
 * 2. Token-before-read bootstrap (never misses changes written during initial backfill).
 * 3. Complete `hasMore` drain loop before advancing persisted per-type change tokens.
 * 4. Preserves full upserted `Record` payloads for E2EE serialization with zero writes/deletes.
 */
class HealthConnectBridge(private val client: HealthConnectClient) {
    companion object {
        const val OUTBOUND_HEALTH_WRITES_ENABLED = false

        const val PERMISSION_READ_EXERCISE_ROUTES =
            "android.permission.health.READ_EXERCISE_ROUTES"

        const val PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND =
            "android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND"

        /**
         * Explicit read-only Health Connect permission set (never requests any WRITE_* permission).
         */
        val READ_ONLY_PERMISSIONS: Set<String> = setOf(
            HealthPermission.getReadPermission(StepsRecord::class),
            HealthPermission.getReadPermission(DistanceRecord::class),
            HealthPermission.getReadPermission(ActiveCaloriesBurnedRecord::class),
            HealthPermission.getReadPermission(TotalCaloriesBurnedRecord::class),
            HealthPermission.getReadPermission(HeartRateRecord::class),
            HealthPermission.getReadPermission(ExerciseSessionRecord::class),
            HealthPermission.getReadPermission(ElevationGainedRecord::class),
            PERMISSION_READ_EXERCISE_ROUTES,
            PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND,
        )

        val SYNCED_RECORD_TYPES = setOf(
            StepsRecord::class,
            DistanceRecord::class,
            TotalCaloriesBurnedRecord::class,
            HeartRateRecord::class,
            ExerciseSessionRecord::class,
            ElevationGainedRecord::class,
        )

        /**
         * Pure pagination helper draining all `hasMore` pages before committing the next token.
         */
        suspend fun drainChanges(
            initialToken: String,
            fetchPage: suspend (String) -> Pair<List<Change>, Pair<String, Boolean>>,
        ): ChangePageResult {
            var token = initialToken
            val upserted = mutableListOf<Record>()
            val deleted = mutableListOf<String>()

            while (true) {
                val (changes, meta) = fetchPage(token)
                val (nextToken, hasMore) = meta
                for (c in changes) {
                    when (c) {
                        is UpsertionChange -> upserted += c.record
                        is DeletionChange -> deleted += c.recordId
                    }
                }
                token = nextToken
                if (!hasMore) break
            }

            return ChangePageResult(
                upsertedRecords = upserted,
                deletedIds = deleted,
                nextToken = token,
                tokenExpired = false,
            )
        }
    }

    suspend fun requestBootstrapToken(recordTypes: Set<KClass<out Record>> = SYNCED_RECORD_TYPES): String {
        return client.getChangesToken(ChangesTokenRequest(recordTypes = recordTypes))
    }

    /**
     * Pulls all change pages for `token`, preserving the exact `recordTypes` scope if the token expired.
     */
    suspend fun pullDelta(
        token: String,
        recordTypes: Set<KClass<out Record>> = SYNCED_RECORD_TYPES,
    ): ChangePageResult {
        val resp = client.getChanges(token)
        if (resp.changesTokenExpired) {
            val fresh = requestBootstrapToken(recordTypes)
            return ChangePageResult(emptyList(), emptyList(), fresh, tokenExpired = true)
        }
        return drainChanges(token) { current ->
            val page = client.getChanges(current)
            page.changes to (page.nextChangesToken to page.hasMore)
        }
    }
}
