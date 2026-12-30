package app.hearthfit.android.ui.health

import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class VaultConflictInboxTest {
    @Test fun deviceEndpointKeepsBothChoicesUntilAcknowledged() = runBlocking {
        val item = """{"conflict_id":"c-1","entity_id":"a|b","accepted_value":"pair","incoming_value":"keep_separate",
            "accepted_by_device_id":"a","incoming_by_device_id":"b","status":"open"}"""
        var requests = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("Bearer fixture", request.header("Authorization"))
            requests++
            val body = if (requests == 1) {
                assertEquals("GET", request.method)
                assertEquals("/api/v1/sync/conflicts", request.url.encodedPath)
                assertEquals("triage_decision", request.url.queryParameter("entity_type"))
                """{"open_count":1,"conflicts":[$item]}"""
            } else {
                assertEquals("POST", request.method)
                assertEquals("/api/v1/sync/conflicts/c-1/resolve", request.url.encodedPath)
                val buffer = Buffer()
                request.body!!.writeTo(buffer)
                assertEquals("""{"choice":"apply_incoming"}""", buffer.readUtf8())
                """{"ok":true,"conflict":${item.replace("open", "resolved_apply_incoming")}}"""
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (requests == 2) 409 else 200).message("fixture").body(body.toResponseBody()).build()
        }.build()
        val inbox = VaultConflictInbox("https://vault.invalid/".toHttpUrl(), { "fixture" }, client)
        inbox.refresh()
        val conflict = inbox.conflicts.value.single()
        assertEquals("pair", conflict.accepted)
        assertEquals("keep_separate", conflict.incoming)
        assertTrue(runCatching { inbox.resolve(conflict, VaultChoice.ApplyIncoming) }.exceptionOrNull() is IOException)
        assertEquals(conflict, inbox.conflicts.value.single())
        inbox.resolve(conflict, VaultChoice.ApplyIncoming)
        assertTrue(inbox.conflicts.value.isEmpty())
    }
}
