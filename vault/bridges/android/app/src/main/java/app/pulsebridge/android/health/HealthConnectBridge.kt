package app.pulsebridge.android.health

import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.changes.Change
import androidx.health.connect.client.changes.DeletionChange
import androidx.health.connect.client.changes.UpsertionChange
import androidx.health.connect.client.request.ChangesTokenRequest
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ElevationGainedRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import kotlin.reflect.KClass

import androidx.health.connect.client.records.Record

data class ChangePageResult(
    val upsertedRecords: List<Record>,
    val deletedIds: List<String>,
    val nextToken: String,
    val tokenExpired: Boolean,
)

/**
 * Health Connect delta-sync coordinator enforcing:
 * 1. Token-before-read bootstrap (never misses changes written during initial backfill).
 * 2. Complete `hasMore` drain loop before advancing persisted per-type change tokens.
 * 3. Preserves full upserted `Record` payloads for E2EE serialization (H7).
 */
class HealthConnectBridge(private val client: HealthConnectClient) {
    companion object {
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
     * Pulls all change pages for `token`, preserving the exact `recordTypes` scope if the token expired (H7).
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
