package dev.crumble.android

import dev.crumble.android.model.ActivityEvent
import dev.crumble.android.model.Agent
import dev.crumble.android.model.AppModel
import dev.crumble.android.model.ChatSnapshot
import dev.crumble.android.model.JobKind
import dev.crumble.android.model.JobRef
import dev.crumble.android.model.botStatusLine
import dev.crumble.android.model.matches
import dev.crumble.android.network.APIClient
import dev.crumble.android.network.HttpRequestData
import dev.crumble.android.network.HttpResponseData
import dev.crumble.android.network.HttpStreamResponse
import dev.crumble.android.network.HttpTransport
import dev.crumble.android.network.SSEClosedError
import java.io.ByteArrayInputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ConsumerStatusTests {
    private val bot = Agent(id = "a", name = "Ada", enabled = true)

    @Test
    fun jobsWithTheSameNameOnDifferentToolsDoNotMatch() {
        assertFalse(JobRef(JobKind.coding, "fix").matches(JobRef(JobKind.desktop, "fix")))
    }

    @Test
    fun aHistoricalToolStatusDoesNotChangeJobIdentity() {
        assertTrue(JobRef(JobKind.coding, "fix", "working").matches(JobRef(JobKind.coding, "fix", "idle")))
        assertFalse(JobRef(JobKind.coding, "fix").matches(JobRef(JobKind.coding, "other")))
    }

    @Test
    fun ownerAttentionAndFailureAreNotShownAsWorking() = runTest {
        val model = AppModel(scope = backgroundScope)
        for (status in listOf("question", "blocked", "failed", "idle")) {
            model.agents = listOf(bot.copy(status = status))
            model.workingBots = setOf(bot.id)
            model.selectAgent(bot.id)
            model.snapshot = ChatSnapshot(working = "thinking")
            assertFalse("$status must beat stale chat work", model.isWorking(bot.id))
        }
        assertEquals("Question", botStatusLine(bot.copy(status = "question"), false))
        assertEquals("Needs your decision", botStatusLine(bot.copy(status = "blocked"), false))
        assertEquals("Failed", botStatusLine(bot.copy(status = "failed"), false))
    }

    @Test
    fun thinkingRemainsDistinctOnTheHomeScreen() {
        assertEquals("Thinking…", botStatusLine(bot.copy(status = "thinking"), false))
    }

    @Test
    fun aLateStatusPollCannotReplaceANewerActivityStatus() = runTest {
        val gate = CompletableDeferred<Unit>()
        val transport = object : HttpTransport {
            override suspend fun execute(request: HttpRequestData): HttpResponseData {
                gate.await()
                return HttpResponseData(200, snapshotFixture(ChatSnapshot(agentId = bot.id, status = "idle")).toByteArray())
            }
            override suspend fun openStream(request: HttpRequestData): HttpStreamResponse = error("not used")
        }
        val model = AppModel(client = APIClient("https://example.test", "token", transport), scope = backgroundScope)
        model.agents = listOf(bot)
        val polling = launch { model.refreshBotStatuses() }
        runCurrent()
        model.handleActivity(ActivityEvent(type = "bot-status", agentId = bot.id, status = "blocked"))
        gate.complete(Unit)
        polling.join()
        assertEquals("blocked", model.agents.single().status)
        assertFalse(model.isWorking(bot.id))
    }

    @Test
    fun theActivityStreamDeliversStatusFramesWithoutATypeDiscriminator() = runTest {
        val stream = "event: bot-status\ndata: {\"agentId\":\"a\",\"status\":\"question\"}\n\n" +
            "event: activity\ndata: {\"type\":\"chat-preview\",\"agentId\":\"a\",\"agentName\":\"Ada\",\"lastMessage\":\"Hello\"}\n\n"
        val transport = object : HttpTransport {
            override suspend fun execute(request: HttpRequestData): HttpResponseData = error("not used")
            override suspend fun openStream(request: HttpRequestData) = HttpStreamResponse(200, ByteArrayInputStream(stream.toByteArray()))
        }
        val model = AppModel(scope = backgroundScope)
        model.agents = listOf(bot)
        val received = mutableListOf<ActivityEvent>()
        try {
            APIClient("https://example.test", "token", transport).activityEvents {
                received.add(it)
                model.handleActivity(it)
            }
        } catch (_: SSEClosedError) {
            // A finite test stream closes normally after its frames.
        }
        assertEquals(listOf("bot-status", "chat-preview"), received.map { it.type })
        assertEquals("question", model.agents.single().status)
        assertEquals("Hello", model.agents.single().lastMessage)
    }
}
