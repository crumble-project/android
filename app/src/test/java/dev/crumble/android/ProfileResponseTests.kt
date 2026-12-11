package dev.crumble.android

import dev.crumble.android.model.AgentDraft
import dev.crumble.android.model.AppModel
import dev.crumble.android.model.CrumbleJson
import dev.crumble.android.model.Route
import dev.crumble.android.network.APIClient
import dev.crumble.android.network.HttpRequestData
import dev.crumble.android.network.HttpResponseData
import dev.crumble.android.network.HttpStreamResponse
import dev.crumble.android.network.HttpTransport
import dev.crumble.android.ui.importAvatar
import dev.crumble.android.ui.placeholderAvatar
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

private val REVISION = "a".repeat(64)
private val NEXT_REVISION = "b".repeat(64)

private fun profileResponse(memory: String = "Remember tea", revision: String = REVISION): String = """{
    "id":"a1","name":"Ada","description":"Helper","instructions":"Be precise",
    "avatar":${CrumbleJson.encodeToJsonElement(placeholderAvatar("a1").copy(material = "glass"))},
    "memory":${CrumbleJson.encodeToJsonElement(memory)},"profileRevision":"$revision",
    "provider":"openai","model":"gpt","tools":["memory","web"],"mcpServers":[],"delegates":[],
    "createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-01-01T00:00:00Z"
}"""

private class ProfileTransport(val handler: (HttpRequestData) -> Pair<Int, String>) : HttpTransport {
    val requests = mutableListOf<HttpRequestData>()
    override suspend fun execute(request: HttpRequestData): HttpResponseData {
        requests.add(request)
        val (status, body) = handler(request)
        return HttpResponseData(status, body.toByteArray())
    }
    override suspend fun openStream(request: HttpRequestData): HttpStreamResponse = error("No streams")
    fun patch() = CrumbleJson.parseToJsonElement(requests.single { it.method == "PATCH" }.body!!.decodeToString()).jsonObject
}

@OptIn(ExperimentalCoroutinesApi::class)
class ProfileResponseTests {
    @Test
    fun profileWithoutLegacyFieldsPreservesMemoryRevisionAndAvatarMaterial() = runTest {
        val api = APIClient("https://example.com", "session", ProfileTransport { 200 to profileResponse() })
        val bot = api.agent("a1")
        assertEquals("Remember tea", bot.memory)
        assertEquals(REVISION, bot.profileRevision)
        assertEquals("glass", bot.avatar!!.material)
        assertTrue(bot.enabled)
    }

    @Test
    fun memorySavePatchesTheProfileWithTheRevisionThatOpenedTheDraft() = runTest {
        val transport = ProfileTransport { request ->
            200 to if (request.method == "PATCH") profileResponse("New note", NEXT_REVISION) else profileResponse()
        }
        val api = APIClient("https://example.com", "session", transport)
        val model = AppModel(client = api, scope = this)
        model.agents = listOf(api.agent("a1"))
        model.openMemoryForm("a1", "a1")
        model.memoryDraft = model.memoryDraft!!.copy(content = "New note")
        model.saveMemory()
        assertEquals("New note", model.agents.single().memory)
        runCurrent()
        val request = transport.requests.single { it.method == "PATCH" }
        assertEquals("/v1/agents/a1", request.pathWithQuery)
        assertEquals(setOf("memory", "expectedProfileRevision"), transport.patch().keys)
        assertEquals(REVISION, transport.patch().getValue("expectedProfileRevision").jsonPrimitive.content)
        assertEquals(NEXT_REVISION, model.agents.single().profileRevision)
    }

    @Test
    fun conflictingMemorySaveRestoresTheBotAndKeepsTheDraft() = runTest {
        val transport = ProfileTransport { request ->
            if (request.method == "PATCH") 409 to """{"error":"Profile changed"}""" else 200 to profileResponse()
        }
        val api = APIClient("https://example.com", "session", transport)
        val model = AppModel(client = api, scope = this)
        model.agents = listOf(api.agent("a1"))
        model.openMemoryForm("a1", "a1")
        model.memoryDraft = model.memoryDraft!!.copy(content = "My unsaved note")
        model.saveMemory()
        runCurrent()
        assertEquals("Remember tea", model.agents.single().memory)
        assertEquals("My unsaved note", model.memoryDraft!!.content)
        assertEquals(REVISION, model.memoryDraft!!.profileRevision)
    }

    @Test
    fun conflictingProfileSaveKeepsTheDraftAndItsRevision() = runTest {
        val transport = ProfileTransport { request ->
            if (request.method == "PATCH") 409 to """{"error":"Profile changed"}""" else 200 to profileResponse()
        }
        val api = APIClient("https://example.com", "session", transport)
        val model = AppModel(client = api, scope = this)
        model.agents = listOf(api.agent("a1"))
        model.agentDraft = AgentDraft(isNew = false, agentID = "a1", name = "Edited", provider = "openai", model = "gpt", profileRevision = REVISION)
        model.saveAgentEditor()
        runCurrent()
        assertEquals("Ada", model.agents.single().name)
        assertEquals("Edited", model.agentDraft!!.name)
        assertEquals(REVISION, model.agentDraft!!.profileRevision)
        assertFalse(transport.patch().containsKey("enabled"))
        assertEquals(REVISION, transport.patch().getValue("expectedProfileRevision").jsonPrimitive.content)
    }

    @Test
    fun avatarSaveCarriesRevisionAndAdoptsTheNewRevision() = runTest {
        val transport = ProfileTransport { request ->
            200 to if (request.method == "PATCH") profileResponse(revision = NEXT_REVISION) else profileResponse()
        }
        val api = APIClient("https://example.com", "session", transport)
        val model = AppModel(client = api, scope = this)
        model.agents = listOf(api.agent("a1"))
        model.pickAvatarBot("a1")
        model.saveAvatar()
        runCurrent()
        assertEquals(REVISION, transport.patch().getValue("expectedProfileRevision").jsonPrimitive.content)
        assertEquals("glass", transport.patch().getValue("avatar").jsonObject.getValue("material").jsonPrimitive.content)
        assertEquals(NEXT_REVISION, model.agents.single().profileRevision)
    }

    @Test
    fun importingAvatarGeometryPreservesMaterial() {
        val current = placeholderAvatar("a1").copy(material = "glass")
        val definition = CrumbleJson.encodeToJsonElement(placeholderAvatar("other").definition).toString()
        assertEquals("glass", importAvatar(definition, current).getOrThrow().material)
    }

    @Test
    fun memoryPageReadsProfilesInsteadOfRemovedMemoryRoutes() = runTest {
        val transport = ProfileTransport { request ->
            200 to if (request.pathWithQuery == "/v1/agents") "[${profileResponse().dropLast(1)},\"status\":\"idle\"}]" else profileResponse()
        }
        val model = AppModel(client = APIClient("https://example.com", "session", transport), scope = this)
        model.openPanel(Route.Memory)
        runCurrent()
        assertEquals("Remember tea", model.agents.single().memory)
        assertTrue(model.memoryErrors.isEmpty())
        assertEquals(setOf("/v1/agents", "/v1/agents/a1"), transport.requests.map { it.pathWithQuery }.toSet())
        assertTrue(transport.requests.all { it.method == "GET" })
    }

    @Test
    fun avatarConflictKeepsTheDraftRevisionEvenAfterAProfileRefresh() = runTest {
        val transport = ProfileTransport { request ->
            if (request.method == "PATCH") 409 to """{"error":"Profile changed"}""" else 200 to profileResponse()
        }
        val api = APIClient("https://example.com", "session", transport)
        val model = AppModel(client = api, scope = this)
        val original = api.agent("a1")
        model.agents = listOf(original)
        model.pickAvatarBot("a1")
        val draft = original.avatar!!.copy(color = "#123456")
        model.changeAvatar(draft)
        model.agents = listOf(original.copy(profileRevision = NEXT_REVISION))
        model.saveAvatar()
        runCurrent()
        assertEquals(REVISION, transport.patch().getValue("expectedProfileRevision").jsonPrimitive.content)
        assertEquals(draft, model.avatarPage.value)
        assertFalse(model.avatarPage.saving)
        assertFalse(model.avatarPage.saved)
    }

    @Test
    fun pinningABotSkillSendsOnlyTheSupportedLifecycleField() = runTest {
        val transport = ProfileTransport { 200 to """{
            "id":"s1","name":"Triage","instructions":"Sort work","description":"Triage work",
            "documents":[{"path":"references/rules.md","content":"Read these rules"}],
            "agentId":"a1","createdBy":"bot","sourceExecutionId":null,"useCount":2,
            "lastUsedAt":null,"pinned":true,"createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-01-01T00:00:00Z"
        }""" }
        val skill = APIClient("https://example.com", "session", transport).pinBotSkill("a1", "s1", true)
        assertTrue(skill.pinned)
        assertEquals("Read these rules", skill.documents.single().content)
        assertEquals(setOf("pinned"), transport.patch().keys)
        assertEquals("/v1/agents/a1/skills/s1", transport.requests.single().pathWithQuery)
    }

    @Test
    fun defaultSkillCatalogDecodesTheHandlerObjectShape() = runTest {
        val transport = ProfileTransport { 200 to """[{"id":"triage","name":"Triage","description":"Sort work","instructions":"Start here","path":"/skills/triage","source":"bundled"}]""" }
        val skills = APIClient("https://example.com", "session", transport).sharedSkills()
        assertEquals("Triage", skills.single().name)
        assertEquals("Sort work", skills.single().description)
        assertTrue(skills.single().isDefault)
    }
}
