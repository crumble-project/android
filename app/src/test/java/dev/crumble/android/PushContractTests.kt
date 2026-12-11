package dev.crumble.android

import dev.crumble.android.model.ActivityEvent
import dev.crumble.android.network.APIClient
import dev.crumble.android.network.SSEClosedError
import dev.crumble.android.push.PushRegistration
import dev.crumble.android.push.parsePushReplyData
import dev.crumble.android.push.parsePushReplyPayload
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PushContractTests {
    @Test
    fun retiredGroupReplyPushesAreIgnored() {
        assertNull(parsePushReplyData(mapOf(
            "type" to "group-reply", "eventId" to "e1", "serverId" to "s1",
            "agentId" to "a1", "groupId" to "g1",
        )))
        assertNull(parsePushReplyPayload(
            """{"type":"group-reply","eventId":"e1","serverId":"s1","agentId":"a1","groupId":"g1"}""",
        ))
    }

    @Test
    fun parsesValidReplyAndNormalizesEmptyEntryId() {
        val event = parsePushReplyPayload(
            """{"type":"reply","eventId":"e1","serverId":"s1","agentId":"a1","agentName":"Atlas","entryId":"","origin":"user","createdAt":"2026-10-18T10:00:00Z"}""",
        )
        assertEquals(ActivityEvent(type = "reply", agentId = "a1", agentName = "Atlas", origin = "user", preview = "", eventId = "e1", serverId = "s1", createdAt = "2026-10-18T10:00:00Z"), event)
    }

    @Test
    fun rejectsInvalidReplyAndPreservesBotOriginForPolicy() {
        assertNull(parsePushReplyPayload("""{"type":"reply","eventId":"","serverId":"s1","agentId":"a1"}"""))
        assertEquals("bot", parsePushReplyData(mapOf(
            "type" to "reply", "eventId" to "e1", "serverId" to "s1", "agentId" to "a1", "origin" to "bot",
        ))?.origin)
    }

    @Test
    fun pushApiUsesEscapedInstallationIdAndIndependentAttention() = runTest {
        val (client, stub) = StubTransport.client(token = "token") { request ->
            when (request.method) {
                "GET" -> 200 to """{"serverId":"s1","transports":{"apns":false,"fcm":true}}"""
                "PUT" -> if (request.pathWithQuery.startsWith("/v1/chat-attention/")) 204 to "" else 200 to """{"serverId":"s1","remoteDelivery":true}"""
                "DELETE", "POST" -> 204 to ""
                else -> 500 to ""
            }
        }
        assertTrue(client.pushInfo().transports["fcm"] == true)
        client.registerPushDevice("installation/id", PushRegistration(token = "fcm-token"))
        val registration = stub.requests[1]
        assertEquals("PUT", registration.method)
        assertEquals("/v1/push/devices/installation%2Fid", registration.pathWithQuery)
        assertEquals("Bearer token", registration.headers["Authorization"])
        assertTrue(String(registration.body!!, StandardCharsets.UTF_8).contains("\"platform\":\"android\""))
        client.putChatAttentionView("installation/id", null)
        assertEquals("/v1/chat-attention/views/installation%2Fid", stub.requests[2].pathWithQuery)
        val presenceBody = String(stub.requests[2].body!!, StandardCharsets.UTF_8)
        assertTrue(presenceBody.contains("\"chat\":null"))
        client.unregisterPushDevice("installation/id")
        assertEquals("DELETE", stub.requests[3].method)
        client.putChatAttentionView("view", "a2")
        assertEquals("""{"chat":{"kind":"bot","id":"a2"}}""", String(stub.requests[4].body!!, StandardCharsets.UTF_8))
        client.postChatAttentionSeen("a2", listOf("reply-1"))
        assertEquals("/v1/chat-attention/seen", stub.requests[5].pathWithQuery)
        assertEquals("""{"chat":{"kind":"bot","id":"a2"},"eventIds":["reply-1"]}""", String(stub.requests[5].body!!, StandardCharsets.UTF_8))
    }

    @Test
    fun pinsEventsDoNotInterruptDirectReplyDelivery() = runTest {
        val pins = """{"pinnedConversations":["agent:a1","agent:a2"]}"""
        val reply = """{"type":"reply","eventId":"e1","serverId":"s1","agentId":"a1","agentName":"Ada","entryId":"a1:1","origin":"user","preview":"hi","createdAt":"2026-11-25T00:00:00Z"}"""
        // The server sends pins separately and wraps reply payloads in activity events.
        val (client, stub) = StubTransport.client { 200 to "event: pins\ndata: $pins\n\nevent: activity\ndata: $reply\n\n" }
        val received = mutableListOf<ActivityEvent>()
        try {
            client.activityEvents { received.add(it) }
        } catch (_: SSEClosedError) {
            // Only the finite fixture's expected EOF is accepted, not parsing or delivery errors.
        }
        assertEquals("/v1/events", stub.requests.single().pathWithQuery)
        assertEquals(listOf("e1"), received.map { it.eventId })
        assertEquals("hi", received.single().preview)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsBlankInstallationId() = runTest {
        val (client, _) = StubTransport.client { 204 to "" }
        client.unregisterPushDevice(" ")
    }
}
