package dev.crumble.android

import dev.crumble.android.model.AppModel
import dev.crumble.android.model.NATIVE_AUTH_CALLBACK
import dev.crumble.android.network.APIClient
import dev.crumble.android.network.HttpRequestData
import dev.crumble.android.network.HttpResponseData
import dev.crumble.android.network.HttpStreamResponse
import dev.crumble.android.network.HttpTransport
import dev.crumble.android.storage.InMemoryCredentialStore
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import dev.crumble.android.model.CrumbleJson
import org.junit.Assert.*
import org.junit.Test

internal fun authQuery(url: String): Map<String, String> = URI(url).rawQuery.split("&").associate {
    val pair = it.split("=", limit = 2)
    pair[0] to URLDecoder.decode(pair[1], "UTF-8")
}

internal fun AppModel.completeSignIn() {
    val state = authQuery(checkNotNull(beginSignIn())).getValue("state")
    handleSignInCallback("$NATIVE_AUTH_CALLBACK?code=one-use&state=$state")
}

private const val SERVER = "https://crumble.example"
private const val EXCHANGE = "/api/auth/native/exchange"
private class AccountTransport : HttpTransport {
    val requests = mutableListOf<HttpRequestData>()
    var gate: CompletableDeferred<Unit>? = null
    var agentsGate: CompletableDeferred<Unit>? = null
    var tokenBody = """{"token":"new-session"}"""
    var agentsStatus = 200
    override suspend fun execute(request: HttpRequestData): HttpResponseData {
        requests.add(request)
        if (request.pathWithQuery == EXCHANGE) gate?.await()
        if (request.pathWithQuery == "/v1/agents") agentsGate?.await()
        val (status, body) = when (request.pathWithQuery) {
            EXCHANGE -> 200 to tokenBody
            "/v1/agents" -> agentsStatus to "[]"
            "/api/auth/get-session" -> 200 to """{"user":{"id":"me"}}"""
            else -> 200 to "{}"
        }
        return HttpResponseData(status, body.toByteArray())
    }
    override suspend fun openStream(request: HttpRequestData): HttpStreamResponse = throw UnsupportedOperationException()
}

@OptIn(ExperimentalCoroutinesApi::class)
class AccountTests {
    @Test fun browserSignInUsesPkceAndStoresOnlyValidatedCrumbleSession() = runTest {
        val transport = AccountTransport()
        val gate = CompletableDeferred<Unit>().also { transport.gate = it }
        val store = InMemoryCredentialStore()
        val model = AppModel(credentials = store, scope = backgroundScope, transport = transport, loadCredentials = false)
        model.serverURL = "$SERVER/"
        val url = model.beginSignIn()!!
        val query = authQuery(url)
        assertEquals("$SERVER/api/auth/native/start", url.substringBefore('?'))
        assertEquals(setOf("redirect_uri", "state", "code_challenge"), query.keys)
        assertEquals(NATIVE_AUTH_CALLBACK, query["redirect_uri"])
        assertEquals(32, Base64.getUrlDecoder().decode(query.getValue("state")).size)
        assertTrue(model.savingConnection)
        model.serverURL = "https://other.example"
        val callback = "$NATIVE_AUTH_CALLBACK?code=one-use&state=${query["state"]}"
        model.handleSignInCallback(callback)
        model.handleSignInCallback(callback)
        runCurrent()
        assertEquals("", model.token)
        assertEquals(null, store.read("server-token"))
        val request = transport.requests.single()
        assertEquals("$SERVER$EXCHANGE", request.url)
        assertFalse(request.headers.containsKey("Authorization"))
        val body = CrumbleJson.parseToJsonElement(String(request.body!!)).jsonObject
        assertEquals(setOf("code", "codeVerifier"), body.keys)
        assertEquals("one-use", body.getValue("code").jsonPrimitive.content)
        val verifier = body.getValue("codeVerifier").jsonPrimitive.content
        assertEquals(32, Base64.getUrlDecoder().decode(verifier).size)
        assertFalse(url.contains(verifier))
        val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        assertEquals(challenge, query["code_challenge"])
        gate.complete(Unit)
        runCurrent()
        assertEquals("new-session", model.token)
        assertEquals("new-session", store.read("server-token"))
        assertEquals(SERVER, store.read("server-url"))
        assertFalse(model.savingConnection)
        assertEquals("Connected", model.notice)
        model.handleSignInCallback(callback)
        runCurrent()
        assertEquals(1, transport.requests.count { it.pathWithQuery == EXCHANGE })
    }

    @Test fun unsolicitedMalformedAndMismatchedCallbacksDoNotExchange() = runTest {
        val transport = AccountTransport()
        val model = AppModel(scope = backgroundScope, transport = transport, loadCredentials = false)
        model.handleSignInCallback("$NATIVE_AUTH_CALLBACK?code=x&state=unsolicited")
        model.serverURL = SERVER
        val state = authQuery(model.beginSignIn()!!).getValue("state")
        for (url in listOf(
            "evil:/auth/callback?code=x&state=$state",
            "ng.crumbli.android://evil/auth/callback?code=x&state=$state",
            "ng.crumbli.android:/auth/other?code=x&state=$state",
            "$NATIVE_AUTH_CALLBACK?code=x&state=wrong",
            "$NATIVE_AUTH_CALLBACK?code=x&state=$state#fragment",
            "$NATIVE_AUTH_CALLBACK?code=x&state=$state&token=secret",
            "$NATIVE_AUTH_CALLBACK?code=x&code=y&state=$state",
            "$NATIVE_AUTH_CALLBACK?code=&state=$state",
            "$NATIVE_AUTH_CALLBACK?code=%ZZ&state=$state",
        )) model.handleSignInCallback(url)
        runCurrent()
        assertTrue(transport.requests.isEmpty())
        model.cancelSignIn()
        model.handleSignInCallback("$NATIVE_AUTH_CALLBACK?code=x&state=$state")
        runCurrent()
        assertTrue(transport.requests.isEmpty())
    }

    @Test fun canceledExchangeCannotReplaceANewerConnection() = runTest {
        val transport = AccountTransport()
        val gate = CompletableDeferred<Unit>().also { transport.gate = it }
        val model = AppModel(scope = backgroundScope, transport = transport, loadCredentials = false)
        model.serverURL = SERVER
        model.completeSignIn()
        runCurrent()
        model.cancelSignIn()
        transport.gate = null
        model.serverURL = "https://new.example"
        model.completeSignIn()
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertEquals("https://new.example", model.client?.baseURL)
        assertEquals("new-session", model.token)
        assertFalse(model.savingConnection)
    }

    @Test fun aStaleCallbackCannotConsumeANewerTransaction() = runTest {
        val transport = AccountTransport()
        val model = AppModel(scope = backgroundScope, transport = transport, loadCredentials = false)
        model.serverURL = SERVER
        val oldState = authQuery(model.beginSignIn()!!).getValue("state")
        val newState = authQuery(model.beginSignIn()!!).getValue("state")
        assertNotEquals(oldState, newState)
        model.handleSignInCallback("$NATIVE_AUTH_CALLBACK?code=old&state=$oldState")
        runCurrent()
        assertTrue(model.savingConnection)
        assertTrue(transport.requests.isEmpty())
        model.handleSignInCallback("$NATIVE_AUTH_CALLBACK?code=new&state=$newState")
        runCurrent()
        assertEquals("new-session", model.token)
    }

    @Test fun cancelingDuringValidationCannotInstallTheSession() = runTest {
        val transport = AccountTransport()
        val gate = CompletableDeferred<Unit>().also { transport.agentsGate = it }
        val store = InMemoryCredentialStore()
        val model = AppModel(credentials = store, scope = backgroundScope, transport = transport, loadCredentials = false)
        model.serverURL = SERVER
        model.completeSignIn()
        runCurrent()
        assertTrue(model.savingConnection)
        assertTrue(transport.requests.any { it.pathWithQuery == "/v1/agents" })
        model.cancelSignIn()
        gate.complete(Unit)
        runCurrent()
        assertEquals("", model.token)
        assertNull(store.read("server-token"))
        assertFalse(model.savingConnection)
    }

    @Test fun invalidServerAddressesDoNotStartSignIn() {
        val model = AppModel(loadCredentials = false)
        for (url in listOf("not a url", "ftp://example.com", "https://user:pass@example.com", "$SERVER?token=secret", "$SERVER#fragment")) {
            model.serverURL = url
            assertNull(model.beginSignIn())
            assertFalse(model.savingConnection)
            assertEquals("Enter a valid server URL.", model.errorText)
        }
    }

    @Test fun failedValidationKeepsTheOldConnectionAndDoesNotPersistToken() = runTest {
        val transport = AccountTransport().apply { agentsStatus = 503 }
        val store = InMemoryCredentialStore(mapOf("server-token" to "old"))
        val model = AppModel(client = APIClient(SERVER, "old", transport), credentials = store, scope = backgroundScope, transport = transport)
        model.serverURL = SERVER
        model.completeSignIn()
        runCurrent()
        assertEquals("old", model.client?.token)
        assertEquals("old", store.read("server-token"))
        assertFalse(model.savingConnection)
        assertTrue(model.errorText.isNotEmpty())
    }

    @Test fun emptyOrNonStringExchangeTokensAreRejected() = runTest {
        for (body in listOf("{}", "{\"token\":\"\"}", "{\"token\":123}")) {
            val transport = AccountTransport().apply { tokenBody = body }
            val model = AppModel(scope = backgroundScope, transport = transport, loadCredentials = false)
            model.serverURL = SERVER
            model.completeSignIn()
            runCurrent()
            assertEquals("", model.token)
            assertFalse(transport.requests.any { it.pathWithQuery == "/v1/agents" })
            assertFalse(model.savingConnection)
        }
    }
}
