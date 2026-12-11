package dev.crumble.android.model

import dev.crumble.android.generated.TranscriptMessageReplyReferencesItemSurface

sealed interface DisplayedReplySurface {
    data object Text : DisplayedReplySurface
    data class ToolCard(val toolCallId: String) : DisplayedReplySurface
}

fun Route?.attentionChat(): String? = when (this) {
    is Route.AgentChat -> id
    else -> null
}

fun Message.attentionEventIDs(surface: DisplayedReplySurface): List<String> = replyReferences.filter { reference ->
    when (val expected = reference.surface) {
        is TranscriptMessageReplyReferencesItemSurface.Variant1 -> surface == DisplayedReplySurface.Text
        is TranscriptMessageReplyReferencesItemSurface.Variant2 -> surface is DisplayedReplySurface.ToolCard && surface.toolCallId == expected.value.toolCallId
    }
}.map { it.eventId }.distinct()

fun AppModel.replyCardReady(message: Message): Boolean = when {
    message.botRequest != null -> botRequests.any { it.id == message.botRequest.id }
    message.credentialRequest != null -> {
        val ref = message.credentialRequest
        val list = botCredentials[selectedAgentID]
        secretRequestState(
            list?.requests?.firstOrNull { ref.answers(it.name, it.requestedAt) }, list != null,
            list?.credentials?.any { it.name == ref.name } == true,
            credentialReadKey(ref) in freshSecretRequests, decisionsFailed,
        ).isReady()
    }
    message.loginRequest != null -> {
        val ref = message.loginRequest
        val list = botLogins[selectedAgentID]
        secretRequestState(
            list?.requests?.firstOrNull { ref.answers(it.name, it.requestedAt) }, list != null,
            list?.logins?.any { it.name == ref.name } == true,
            loginReadKey(ref) in freshSecretRequests, decisionsFailed,
        ).isReady()
    }
    else -> false
}

private fun SecretRequestState<*>.isReady() = this is SecretRequestState.Waiting || this == SecretRequestState.Saved || this == SecretRequestState.Declined
