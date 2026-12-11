package dev.crumble.android

import dev.crumble.android.generated.BotAvatarDefinition
import dev.crumble.android.generated.LearnedChange
import dev.crumble.android.model.ActivityRecord
import dev.crumble.android.model.Agent
import dev.crumble.android.model.AppModel
import dev.crumble.android.model.CrumbleJson
import dev.crumble.android.model.DiffLine
import dev.crumble.android.model.Route
import dev.crumble.android.model.diff
import dev.crumble.android.model.lineDiff
import dev.crumble.android.model.revertPrompt
import dev.crumble.android.network.APIClient
import dev.crumble.android.network.HttpRequestData
import dev.crumble.android.network.HttpResponseData
import dev.crumble.android.network.HttpStreamResponse
import dev.crumble.android.network.HttpTransport
import dev.crumble.android.ui.placeholderAvatar
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import java.util.Collections
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val TIME = "2026-10-18T10:00:00Z"

private fun packageJson(
    id: String,
    agentId: String? = "a1",
    name: String = "Triage",
    instructions: String = "Sort things",
    pinned: Boolean = false,
    origin: String? = null,
) = """{"id":"$id","name":"$name","instructions":"$instructions","createdAt":"$TIME","updatedAt":"$TIME","agentId":${agentId?.let { "\"$it\"" } ?: "null"},"description":"","documents":[{"path":"ref.md","content":"Doc"}],"createdBy":"owner","sourceExecutionId":null,"useCount":0,"lastUsedAt":null,"state":"active","pinned":$pinned${origin?.let { ",\"origin\":$it" } ?: ""}}"""

private const val ORIGIN = """{"repository":"owner/repo","branch":"main","path":"skills/triage","commit":"abcdef123456","digest":"d"}"""

private fun sharedRow(id: String, update: String = "null", origin: String = ORIGIN) =
    """{"id":"$id","name":"$id","instructions":"Do it","createdAt":"$TIME","updatedAt":"$TIME","source":"shared","description":"Short","origin":$origin,"update":$update}"""

private fun skillJson(id: String, name: String = "Saved") =
    """{"id":"$id","name":"$name","instructions":"Do it","createdAt":"$TIME","updatedAt":"$TIME"}"""

private fun changeJson(id: String, before: String = "null", after: String = "null", target: String = "skill", targetId: String = "p1", agentId: String? = "a1", action: String = "update") =
    """{"id":"$id","agentId":${agentId?.let { "\"$it\"" } ?: "null"},"actor":"bot","target":"$target","targetId":"$targetId","action":"$action","before":$before,"after":$after,"source":null,"revertsId":null,"createdAt":"$TIME"}"""

private fun listing(vararg rows: String) =
    """{"repository":"owner/repo","branch":"main","commit":"c1","path":"","skills":[${rows.joinToString(",")}],"omitted":0}"""

private fun candidate(path: String, status: String = "new") =
    """{"path":"$path","name":"$path","description":"","status":"$status","problem":null,"skipped":[],"skillId":null}"""

private fun changeOf(json: String) = CrumbleJson.decodeFromString(LearnedChange.serializer(), json)

/** Answers by "METHOD path", holding back any request whose key is in `held`. */
private class Script : HttpTransport {
    val requests: MutableList<HttpRequestData> = Collections.synchronizedList(mutableListOf())
    val held = mutableMapOf<String, CompletableDeferred<Unit>>()
    val responses = mutableMapOf<String, Pair<Int, String>>()
    /** Answers before `responses`, for requests told apart by their body. */
    var override: (HttpRequestData) -> Pair<Int, String>? = { null }
    var running = 0
    var mostRunning = 0

    override suspend fun execute(request: HttpRequestData): HttpResponseData {
        val key = "${request.method} ${request.pathWithQuery}"
        requests.add(request)
        synchronized(this) {
            running += 1
            mostRunning = maxOf(mostRunning, running)
        }
        delay(1)
        held[key]?.await()
        synchronized(this) { running -= 1 }
        val (status, body) = override(request) ?: responses[key] ?: (500 to """{"error":"unscripted $key"}""")
        return HttpResponseData(status, body.toByteArray(StandardCharsets.UTF_8))
    }

    override suspend fun openStream(request: HttpRequestData) =
        HttpStreamResponse(404, ByteArrayInputStream(ByteArray(0)))

    fun hold(key: String) = CompletableDeferred<Unit>().also { held[key] = it }
    fun sent(key: String) = requests.filter { "${it.method} ${it.pathWithQuery}" == key }
    fun bodyOf(key: String) = sent(key).single().body!!.toString(StandardCharsets.UTF_8).let { CrumbleJson.parseToJsonElement(it).jsonObject }
}

private val BOTS = listOf(Agent(id = "a1", name = "Ada", enabled = true), Agent(id = "a2", name = "Kev", enabled = true))

@OptIn(ExperimentalCoroutinesApi::class)
class SkillsMemoryAvatarTests {
    private fun model(scope: TestScope, transport: Script) = AppModel(
        client = APIClient("http://example.com", "token", transport),
        scope = scope.backgroundScope,
    ).also { it.agents = BOTS }

    private fun TestScope.settle() {
        testScheduler.advanceTimeBy(50)
        runCurrent()
    }

    private fun packageOf(id: String, name: String, pinned: Boolean = false) =
        CrumbleJson.decodeFromString(dev.crumble.android.generated.SkillPackage.serializer(), packageJson(id, name = name, pinned = pinned))

    @Test
    fun failedPinRestoresTheSkillsPreviousState() = runTest {
        val transport = Script().apply {
            responses["PATCH /v1/agents/a1/skills/p1"] = 500 to """{"error":"busy"}"""
        }
        val app = model(this, transport)
        app.agentSkills = mapOf("a1" to listOf(packageOf("p1", "Triage")))
        app.toggleSkillPin("a1", "p1")
        assertTrue(app.agentSkills.getValue("a1").single().pinned)
        settle()
        assertFalse(app.agentSkills.getValue("a1").single().pinned)
    }

    @Test
    fun failedSkillDeletionRestoresTheSkill() = runTest {
        val transport = Script().apply {
            responses["DELETE /v1/agents/a1/skills/p1"] = 500 to """{"error":"busy"}"""
        }
        val app = model(this, transport)
        app.agentSkills = mapOf("a1" to listOf(packageOf("p1", "Triage")))
        app.deleteAgentSkill("a1", "p1")
        assertTrue(app.agentSkills.getValue("a1").isEmpty())
        settle()
        assertEquals("p1", app.agentSkills.getValue("a1").single().id)
    }

    // Change history

    @Test
    fun diffsAreLineBasedLikeTheWebsite() {
        assertEquals(
            listOf(DiffLine(' ', "a"), DiffLine('-', "b"), DiffLine('+', "x"), DiffLine('+', "y"), DiffLine(' ', "c")),
            lineDiff(listOf("a", "b", "c"), listOf("a", "x", "y", "c")),
        )
        val skill = changeOf(changeJson("c1", before = "null", after = packageJson("p1", name = "New"), target = "skill", targetId = "p1", agentId = "a1", action = "create"))
        assertEquals(
            listOf("# New", "", "", "Sort things", "", "--- ref.md", "Doc"),
            skill.diff().map { it.text },
        )
        assertTrue(skill.diff().all { it.kind == '+' })
        assertEquals("The skill is deleted again. The revert is recorded, so you can undo it too.", revertPrompt(skill))
        val updated = changeOf(changeJson("c2", before = packageJson("p1", instructions = "Old"), after = packageJson("p1", instructions = "New")))
        assertEquals(listOf(DiffLine('-', "Old"), DiffLine('+', "New")), updated.diff().filter { it.kind != ' ' })
        assertTrue(revertPrompt(updated).startsWith("The skill goes back"))
    }

    @Test
    fun changesPageWithTheLastIDAndStopAtAShortPage() = runTest {
        val page = (1..50).joinToString(",") { changeJson("c$it") }
        val transport = Script().apply {
            responses["GET /v1/changes?limit=50"] = 200 to "[$page]"
            responses["GET /v1/changes?limit=50&before=c50"] = 200 to "[${changeJson("c51")}]"
        }
        val app = model(this, transport)

        app.openChanges()
        settle()
        assertTrue(app.changesHasMore)
        app.loadMoreChanges()
        settle()

        assertEquals(51, app.changes.size)
        assertFalse(app.changesHasMore)
    }

    @Test
    fun aFailedHistoryLoadReports() = runTest {
        val transport = Script().apply { responses["GET /v1/changes?limit=50"] = 500 to """{"error":"down"}""" }
        val app = model(this, transport)

        app.openChanges()
        settle()

        assertEquals("down", app.changesError)
        assertFalse(app.changesLoading)
    }

    @Test
    fun revertingRestoresTheRecordAtOnceAndRollsBackOnFailure() = runTest {
        val change = changeOf(changeJson("c1", before = packageJson("p1", name = "Before"), after = packageJson("p1", name = "After")))
        val transport = Script().apply { responses["POST /v1/changes/c1/revert"] = 500 to """{"error":"no"}""" }
        val gate = transport.hold("POST /v1/changes/c1/revert")
        val app = model(this, transport)
        app.agentSkills = mapOf("a1" to listOf(packageOf("p1", "After"), packageOf("p2", "Other")))

        app.revertChange(change)
        settle()
        assertEquals(listOf("Before", "Other"), app.agentSkills.getValue("a1").map { it.name })
        assertTrue("change:c1" in app.pendingMutations)
        app.agentSkills = app.agentSkills + ("a1" to app.agentSkills.getValue("a1").map { if (it.id == "p2") it.copy(name = "Newer") else it })
        gate.complete(Unit)
        settle()

        assertEquals(listOf("After", "Newer"), app.agentSkills.getValue("a1").map { it.name })
        assertEquals("no", app.errorText)
    }

    @Test
    fun revertingACreationDeletesTheRecordAndConfirmsWithTheRevertChange() = runTest {
        val change = changeOf(changeJson("c1", after = packageJson("p1"), target = "skill", targetId = "p1", agentId = "a1", action = "create"))
        val transport = Script().apply {
            responses["POST /v1/changes/c1/revert"] = 201 to changeJson("c2", before = packageJson("p1"), target = "skill", targetId = "p1", agentId = "a1", action = "revert")
        }
        val app = model(this, transport)
        app.agentSkills = mapOf("a1" to listOf(packageOf("p1", "One")))
        app.agents = app.agents.map { it.copy(skills = emptyList()) }
        app.changes = listOf(change)

        app.revertChange(change)
        runCurrent()
        assertTrue(app.agentSkills["a1"]!!.isEmpty())
        settle()

        assertEquals(listOf("c2", "c1"), app.changes.map { it.id })
    }

    @Test
    fun revertingADeletedBotSkillBringsItBack() = runTest {
        val change = changeOf(changeJson("c1", before = packageJson("s1", name = "Back"), targetId = "s1", action = "delete"))
        val transport = Script().apply { responses["POST /v1/changes/c1/revert"] = 500 to """{"error":"no"}""" }
        val app = model(this, transport)

        app.revertChange(change)
        runCurrent()
        assertEquals(listOf("Back"), app.agentSkills.getValue("a1").map { it.name })
        settle()
        assertTrue(app.agentSkills.getValue("a1").isEmpty())
    }

    @Test
    fun historyWithoutABotCannotMutateSharedSkills() = runTest {
        val transport = Script()
        val app = model(this, transport)
        val change = changeOf(changeJson("c1", agentId = null))

        app.revertChange(change)
        settle()

        assertTrue(transport.requests.isEmpty())
        assertTrue(app.sharedSkills.isEmpty())
        assertTrue(app.pendingMutations.isEmpty())
    }

    @Test
    fun activityFeedKeepsChangesTypedForDiffAndRevert() = runTest {
        val body = """{"activities":[{"id":"c1","agentId":null,"agentName":null,"timestamp":1,"kind":"change","change":${changeJson("c1", before = packageJson("p1", name = "Old"), after = packageJson("p1", name = "New"))}}],"hasMore":false,"nextCursor":null}"""
        val transport = Script().apply { responses["GET /v1/activity/feed?limit=50"] = 200 to body }
        val app = model(this, transport)

        app.openPanel(Route.Activity)
        settle()

        val record: ActivityRecord = app.activities.single()
        assertEquals("c1", record.change?.id)
    }

    // Avatars

    @Test
    fun savingAnAvatarAppliesAtOnceLocksThePageAndConfirms() = runTest {
        val transport = Script().apply { responses["PATCH /v1/agents/a1"] = 200 to agentFixture("a1", "Ada") }
        val gate = transport.hold("PATCH /v1/agents/a1")
        val app = model(this, transport)
        val edited: BotAvatarDefinition = placeholderAvatar("x").copy(color = "#123456")
        app.pickAvatarBot("a1")
        app.changeAvatar(edited)

        app.saveAvatar()
        settle()
        assertTrue(app.avatarPage.saving)
        assertFalse(app.avatarPage.saved)
        assertEquals("#123456", app.agents.first().avatar?.color)
        app.changeAvatar(edited.copy(color = "#000000"))
        app.pickAvatarBot("a2")
        assertEquals("#123456", app.avatarPage.value.color)
        assertEquals("a1", app.avatarPage.botID)

        gate.complete(Unit)
        settle()

        assertTrue(app.avatarPage.saved)
        assertFalse(app.avatarPage.saving)
        assertEquals("#38bdf8", app.agents.first().avatar?.color)
        val sent = transport.bodyOf("PATCH /v1/agents/a1")
        assertEquals(setOf("avatar"), sent.keys)
        assertEquals("\"#123456\"", sent["avatar"]!!.jsonObject["color"].toString())
        app.changeAvatar(edited)
        assertFalse(app.avatarPage.saved)
    }

    @Test
    fun aFailedAvatarSaveRestoresTheBotAndKeepsTheDraft() = runTest {
        val transport = Script().apply { responses["PATCH /v1/agents/a1"] = 500 to """{"error":"no"}""" }
        val gate = transport.hold("PATCH /v1/agents/a1")
        val app = model(this, transport)
        val original = placeholderAvatar("o")
        val edited = placeholderAvatar("x").copy(color = "#123456")
        app.agents = listOf(BOTS[0].copy(avatar = original), BOTS[1])
        app.pickAvatarBot("a1")
        assertEquals(original, app.avatarPage.value)
        app.changeAvatar(edited)

        app.saveAvatar()
        settle()
        app.agents = app.agents.map { it.copy(description = "Newer") }
        gate.complete(Unit)
        settle()

        assertEquals(original, app.agents.first().avatar)
        assertEquals("Newer", app.agents.first().description)
        assertEquals(edited, app.avatarPage.value)
        assertFalse(app.avatarPage.saving)
        assertFalse(app.avatarPage.saved)
        assertEquals("no", app.errorText)
    }

    @Test
    fun previewOnlyCannotSave() = runTest {
        val transport = Script()
        val app = model(this, transport)
        val value = app.avatarPage.value

        app.saveAvatar()
        app.pickAvatarBot("")
        settle()

        assertEquals(value, app.avatarPage.value)
        assertTrue(transport.requests.isEmpty())
    }
}
