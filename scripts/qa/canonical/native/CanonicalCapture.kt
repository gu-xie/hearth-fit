package app.hearthfit.android.ui.health

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Test

class CanonicalCapture {
    @Test fun capture() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        check(context.packageName == "app.hearthfit.android.replicatest")
        val credentials = VaultSyncCredentials(deviceId = "synthetic", deviceToken = "fixture",
            vaultPublicKeyHex = "73".repeat(32))
        val files = ReplicaFiles(context)
        fun open() = CanonicalReplica(files.connect(credentials))
        fun row(kind: String, id: String, data: String) = buildJsonObject {
            put("kind", kind)
            put("id", id)
            put("data", Json.parseToJsonElement(data))
        }
        fun records(view: ReplicaView) = JsonArray(view.rows.map { row(it.kind, it.id, it.data) })
        fun save(name: String, payload: JsonObject) = File(context.cacheDir, name).writeText(payload.toString())

        try {
            for (op in listOf("snapshot", "changes")) {
                val pages = instrumentation.context.assets.open("canonical-v1/$op.json").bufferedReader()
                    .use { Json.parseToJsonElement(it.readText()).jsonArray }
                for (page in pages) {
                    val replica = open()
                    val request = replica.position()
                    check(request.operation == op)
                    check(request.cursor == page.jsonObject.getValue("cursor").jsonPrimitive.contentOrNull)
                    replica.applyPage(request, page.jsonObject.getValue("response").toString())
                    files.close()
                }
                val persisted = open()
                val stored = persisted.db.query("SELECT kind,id,value FROM records").use { cursor ->
                    buildJsonArray {
                        while (cursor.moveToNext()) add(row(cursor.getString(0), cursor.getString(1), cursor.getString(2)))
                    }
                }
                save("android_store-$op.json", buildJsonObject {
                    put("version", 1)
                    put("revision", persisted.position().revision)
                    put("reporting_time_zone", persisted.position().zone)
                    val today = stored.single { it.jsonObject["kind"]?.jsonPrimitive?.content == "today" }
                    put("reporting_date", today.jsonObject.getValue("data").jsonObject.getValue("date"))
                    put("records", stored)
                })
                files.close()

                val model = open()
                val snapshot = model.screen(ReplicaScreen.Snapshot)
                val screens = mapOf("today" to ReplicaScreen.Today, "week" to ReplicaScreen.Week,
                    "health" to ReplicaScreen.Health, "muscles" to ReplicaScreen.Muscles,
                    "journal_30d" to ReplicaScreen.Journal30, "journal_12m" to ReplicaScreen.Journal12,
                    "journal_all" to ReplicaScreen.JournalAll)
                save("android_model-$op.json", buildJsonObject {
                    put("version", 1)
                    put("revision", model.position().revision)
                    put("reporting_time_zone", snapshot.zone.id)
                    put("reporting_date", snapshot.date.toString())
                    put("records", records(snapshot))
                    putJsonObject("screens") {
                        for ((name, screen) in screens) putJsonObject(name) {
                            val result = model.screen(screen)
                            put("records", records(result))
                            result.totals?.let { t ->
                                putJsonObject("totals") {
                                    put("workouts", t.count)
                                    put("active_days", t.dates)
                                    put("active_ms", t.activeMs)
                                }
                            }
                        }
                        putJsonObject("workout_details") {
                            putJsonArray("records") {
                                for (item in snapshot.workouts) {
                                    val detail = checkNotNull(model.detail(item.id))
                                    add(row("workout", detail.id, Json.encodeToString(detail.data)))
                                }
                            }
                        }
                    }
                })
                files.close()
            }
        } finally {
            files.unlink()
        }
    }
}
