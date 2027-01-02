package app.hearthfit.android.ui.health

import android.app.Application
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import app.hearthfit.core.TrainingJourney
import java.io.IOException
import java.time.Instant
import java.time.temporal.WeekFields
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class CanonicalReplicaTest {
    private fun fixture(name: String) = Json.parseToJsonElement(
        javaClass.getResourceAsStream("/canonical-v1/$name.json")!!.bufferedReader().use { it.readText() },
    )

    private fun open(): SupportSQLiteOpenHelper {
        val context = RuntimeEnvironment.getApplication()
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name("synthetic.db")
                .callback(object : SupportSQLiteOpenHelper.Callback(2) {
                    override fun onCreate(db: SupportSQLiteDatabase) { CanonicalReplica(db) }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = error("unexpected")
                }).build(),
        )
        return helper
    }

    private val screens = listOf("snapshot", "today", "week", "journal_30d", "journal_12m", "journal_all", "health", "muscles")
    private fun verify(db: CanonicalReplica, stage: String) {
        for (period in TrainingJourney.Period.entries) {
            val plain = db.screen(ReplicaScreen.journal(period))
            val expected = plain.journey(period, "", WeekFields.ISO)
            val ranks = requireNotNull(db.journal(period).journal)
            val indexed = ranks.journey(period, plain.date, WeekFields.ISO)
            assertEquals(expected.entries.map { it.id }, indexed.entries.map { it.id })
            assertEquals(expected.copy(entries = emptyList()), indexed.copy(entries = emptyList()))
            for (index in ranks.indices) {
                val pair = requireNotNull(ranks.pair(index))
                assertEquals(expected.entries[index].id, pair.first.entry().id)
                assertEquals(expected.entries.getOrNull(index - 1)?.id, pair.second?.id)
            }
            assertTrue(requireNotNull(db.journal(period, "absent-from-fixtures").journal).isEmpty())
        }
        val expected = fixture("expected").jsonObject.getValue(stage).jsonObject.getValue("screens").jsonObject
        for ((i, screen) in ReplicaScreen.entries.withIndex()) {
            val result = db.screen(screen)
            val reference = expected.getValue(screens[i]).jsonObject
            assertEquals("$stage $screen", reference.getValue("sha256").jsonPrimitive.content, result.sha256())
            reference["totals"]?.jsonObject?.let {
                assertEquals(JournalTotals(it.getValue("workouts").jsonPrimitive.int,
                    it.getValue("active_days").jsonPrimitive.int, it.getValue("active_ms").jsonPrimitive.long), result.totals)
            }
        }
    }

    @Test fun restartAtEveryBoundaryAndVerifyAllScreens() = runBlocking {
        val requested = mutableListOf<String?>()
        for (stage in listOf("snapshot", "changes")) {
            val pages = fixture(stage).jsonArray
            for ((index, exchange) in pages.withIndex()) {
                open().use { helper ->
                    val db = CanonicalReplica(helper.writableDatabase)
                    val position = db.position()
                    val response = exchange.jsonObject.getValue("response").toString()
                    assertEquals(exchange.jsonObject.getValue("cursor").jsonPrimitive.contentOrNull, position.cursor)
                    assertEquals(stage, position.operation)
                    var delivered = false
                    val outcome = runCatching {
                        db.pull {
                            if (delivered) throw IOException("offline")
                            requested.add(it.cursor)
                            delivered = true
                            response
                        }
                    }
                    val after = db.position()
                    assertEquals(after, db.applyPage(position, response))
                    if (index == pages.lastIndex) {
                        outcome.getOrThrow()
                        verify(db, stage)
                    } else {
                        assertTrue(outcome.exceptionOrNull() is IOException)
                        if (stage == "changes") verify(db, "snapshot")
                        else assertTrue(db.screen(ReplicaScreen.Snapshot).rows.isEmpty())
                    }
                }
            }
        }
        assertEquals(listOf(null, "snapshot1", "checkpoint10", "changes1"), requested)
        open().use {
            val db = CanonicalReplica(it.writableDatabase)
            assertEquals("checkpoint12", db.position().cursor)
            assertEquals("w1", db.detail("w2")!!.id)
            assertEquals(120, db.detail("w1")!!.data.hr.mean_bpm)
            verify(db, "changes")
        }
    }

    @Test fun seededRollbackAndExpiryNeverExposeADraft() = runBlocking {
        val random = Random(242)
        val snapshot = fixture("snapshot").jsonArray.map { it.jsonObject.getValue("response").toString() }
        val changes = fixture("changes").jsonArray.map { it.jsonObject.getValue("response").toString() }
        open().use { helper ->
            val db = CanonicalReplica(helper.writableDatabase)
            snapshot.forEach { db.applyPage(db.position(), it) }
            db.enqueue("health_connect", "new", 1, db.screen(ReplicaScreen.JournalAll).rows.last().data)
            repeat(40) {
                val before = db.position()
                runCatching {
                    db.transaction {
                        for (body in changes) {
                            db.applyPage(db.position(), body)
                            if (random.nextBoolean()) error("power loss")
                        }
                        error("before commit")
                    }
                }
                assertEquals(before, db.position())
                assertEquals(1, db.pending().size)
                verify(db, "snapshot")
            }
            db.applyPage(db.position(), changes.first())
            val cursors = mutableListOf<String?>()
            db.pull {
                cursors += it.cursor
                if (it.operation == "changes") throw VaultHttpException(410)
                verify(db, "snapshot")
                snapshot[if (it.cursor == null) 0 else 1]
            }
            assertEquals(listOf("changes1", null, "snapshot1"), cursors)
            assertEquals(1, db.pending().size)
            verify(db, "snapshot")
        }
    }

    @Test fun encryptedRelayUsesOnlyChangesOnReopen() = runBlocking {
        val phone = E2eeKeypair.generate()
        val vault = E2eeKeypair.generate()
        val codec = PulseBridgeE2eeV2Codec(vault, phone.publicHex(), "synthetic")
        val pages = fixture("snapshot").jsonArray.map { it.jsonObject.getValue("response").toString() }
        val checkpoint = "opaque+/=?&"
        val empty = """{"version":1,"revision":10,"reporting_time_zone":"America/Chicago",
            "records":[],"next_cursor":null,"changes_cursor":"new"}"""
        val replies = listOf(pages.first(), pages.last().replace("checkpoint10", checkpoint), empty)
        val requests = mutableListOf<Pair<String, String?>>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            assertEquals("GET", req.method)
            assertEquals("Bearer test", req.header("Authorization"))
            assertEquals("synthetic", req.header("X-Device-Id"))
            assertEquals("1", req.header("x-pulsebridge-e2ee"))
            val path = req.url.encodedPath.removePrefix("/phone")
            assertTrue(path.startsWith("/api/v1/sync/canonical/v1/"))
            val payload = replies[requests.size]
            requests += req.url.encodedPath.substringAfterLast('/') to req.url.queryParameter("cursor")
            val sealed = codec.seal("GET", path, payload.encodeToByteArray())
            Response.Builder().request(req).code(200).message("OK").protocol(Protocol.HTTP_1_1)
                .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                .body(sealed.toResponseBody(PULSEBRIDGE_E2EE_MEDIA_TYPE.toMediaType())).build()
        }.build()
        val client = VaultHealthUploadClient("https://relay.invalid/phone".toHttpUrl(), { "test" },
            phone, vault.publicHex(), "synthetic", http)
        repeat(2) {
            open().use { helper ->
                val db = CanonicalReplica(helper.writableDatabase)
                db.pull(client::replicaPage)
                verify(db, "snapshot")
            }
        }
        assertEquals(listOf("snapshot" to null, "snapshot" to "snapshot1", "changes" to checkpoint), requests)
    }

    @Test fun displayedInputsFollowVaultDatesAndKeepOnlyTheCurrentWake() {
        open().use { helper ->
            val db = CanonicalReplica(helper.writableDatabase)
            for (page in fixture("snapshot").jsonArray) {
                db.applyPage(db.position(), page.jsonObject.getValue("response").toString())
            }
            val model = db.readHome(fullCalendar = true)
            fun ui(now: Instant) = model.today.health(HealthV5UiState(), model.calendar, model.week, now, null, true)
            val wake = Instant.ofEpochMilli(requireNotNull(model.today.today?.sleep).end_ms)
            val today = ui(wake)
            assertEquals(8200, today.core.day?.steps)
            assertEquals(480, today.core.day?.mainSleep?.asleepMinutes)
            assertEquals(wake.atZone(model.today.zone).hour * 60, today.wakeMinuteOfDay)
            assertNotNull(today.resolvedBedtimeLabel)
            val stale = ui(wake.plusSeconds(86400))
            assertNull(stale.core.day?.mainSleep)
            assertNull(stale.readinessScore)
            assertNull(stale.resolvedBedtimeLabel)
            assertEquals(NO_LAST_NIGHT, stale.emptySleepReason())
            assertTrue(stale.sleepNights!!.nights.isNotEmpty())
            assertEquals(2, model.week.workouts.size)
            for (page in fixture("changes").jsonArray) {
                db.applyPage(db.position(), page.jsonObject.getValue("response").toString())
            }
            val merged = db.readHome()
            assertEquals(120, merged.week.workouts.single().asHealthWorkout().averageHeartRate?.toInt())
            assertEquals(3, merged.week.workouts.single().data.sources.size)
            for (period in TrainingJourney.Period.entries) {
                val view = db.screen(ReplicaScreen.journal(period))
                val journey = view.journey(period, "", WeekFields.ISO)
                assertEquals(view.totals!!.count, journey.entries.size)
                assertEquals(view.totals.dates, journey.days)
                assertEquals(view.totals.activeMs, (journey.elapsed * 1000).toLong())
            }
        }
    }

    @Test fun invalidPagesFailClosed() {
        open().use { helper ->
            val db = CanonicalReplica(helper.writableDatabase)
            val pages = fixture("snapshot").jsonArray.map { it.jsonObject.getValue("response").toString() }
            db.applyPage(db.position(), pages.first())
            val before = db.position()
            val valid = pages.last()
            for (bad in listOf(
                valid.replace("\"version\":1", "\"version\":1,\"version\":1"),
                valid.replace("\"version\":1", "\"version\":2"),
                valid.replace("America/Chicago", "UTC"),
                valid.replace("1800000", "9007199254740992"),
                valid.replace("1800000", "1.5"),
                valid.replace("\"revision\":10", "\"revision\":11"),
                valid.replace("checkpoint10", ""),
            )) {
                assertTrue(runCatching { db.applyPage(before, bad) }.isFailure)
                assertEquals(before, db.position())
            }
            db.applyPage(before, valid)
            verify(db, "snapshot")
        }
    }
}
