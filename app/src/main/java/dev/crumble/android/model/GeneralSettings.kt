package dev.crumble.android.model

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import dev.crumble.android.network.APIClient

enum class ThemeChoice(val value: String, val label: String) {
    System("system", "System"),
    Light("light", "Light"),
    Dark("dark", "Dark"),
    ;

    companion object {
        fun of(value: String?): ThemeChoice? = entries.firstOrNull { it.value == value }
    }
}

fun replyNotificationsDescription(enabled: Boolean, allowed: Boolean): String = when {
    !allowed -> "Blocked for Crumble in Android's settings."
    enabled -> "Replies from chats you don't have open show as notifications."
    else -> "Off on this device."
}

/** The web app's settings, or one of its pages; the web app serves them from the server's origin. */
fun webSettingsURL(baseURL: String, page: String? = null): String? {
    val uri = runCatching { URI(baseURL.trim()) }.getOrNull() ?: return null
    if (uri.scheme == null || uri.host == null) return null
    val origin = "${uri.scheme}://${uri.host}" + if (uri.port > 0) ":${uri.port}" else ""
    return "$origin/settings" + page?.let { "/$it" }.orEmpty()
}

const val NATIVE_AUTH_CALLBACK = "ng.crumbli.android:/auth/callback"

/** In-memory only: a process restart must start a fresh sign-in. */
internal class NativeSignIn(val serverURL: String) {
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private fun random() = encoder.encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) })
    val state = random()
    val codeVerifier = random()
    var exchanging = false
    val browserURL: String
        get() {
            val challenge = encoder.encodeToString(MessageDigest.getInstance("SHA-256").digest(codeVerifier.toByteArray(StandardCharsets.US_ASCII)))
            return "$serverURL/api/auth/native/start?redirect_uri=${APIClient.escape(NATIVE_AUTH_CALLBACK)}&state=$state&code_challenge=$challenge"
        }

    fun callbackCode(url: String): String? = runCatching {
        val uri = URI(url)
        require(uri.scheme == "ng.crumbli.android" && uri.rawAuthority == null && uri.rawPath == "/auth/callback" && uri.rawFragment == null)
        val pairs = uri.rawQuery.orEmpty().split("&").map {
            val parts = it.split("=", limit = 2)
            require(parts.size == 2)
            URLDecoder.decode(parts[0], "UTF-8") to URLDecoder.decode(parts[1], "UTF-8")
        }
        require(pairs.size == 2 && pairs.map { it.first }.toSet() == setOf("code", "state"))
        require(pairs.single { it.first == "state" }.second == state)
        pairs.single { it.first == "code" }.second.takeIf { it.isNotBlank() }
    }.getOrNull()
}
