package dev.crumble.android.model

/** What the home screen says under a bot's name. */
fun botStatusLine(agent: Agent, working: Boolean): String = when (agent.status) {
    "thinking" -> "Thinking…"
    "working" -> "Working…"
    "failed" -> "Failed"
    "question" -> "Question"
    "blocked" -> "Needs your decision"
    else -> when {
        agent.status == null && working -> "Working…"
        agent.enabled -> agent.description?.nilIfEmpty ?: "Ready"
        else -> "Paused"
    }
}
