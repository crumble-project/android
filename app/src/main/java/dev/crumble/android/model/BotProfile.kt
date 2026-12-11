package dev.crumble.android.model

data class ChoiceOption(val value: String, val label: String)

const val WEB_SEARCH_ACCOUNT_DEFAULT = "default"

val WEB_SEARCH_OPTIONS = listOf(
    ChoiceOption(WEB_SEARCH_ACCOUNT_DEFAULT, "Account default"),
    ChoiceOption("exa", "Exa"),
)

/** Set-up providers, plus the current one when its key is gone, so the owner sees why. */
private fun providerOptions(providers: List<ProviderStatus>, current: String): List<ChoiceOption> {
    val ready = providers.filter { it.configured }.map { ChoiceOption(it.provider, it.name ?: it.provider) }
    val gone = current.takeIf { it.isNotEmpty() && ready.none { option -> option.value == it } }?.let { id ->
        ChoiceOption(id, "${providers.firstOrNull { it.provider == id }?.name ?: id} (not set up)")
    }
    return listOfNotNull(gone) + ready
}

fun desktopProviderOptions(providers: List<ProviderStatus>, current: String): List<ChoiceOption> =
    listOf(ChoiceOption("", "Same as the bot")) + providerOptions(providers, current)

fun botProviderOptions(providers: List<ProviderStatus>, current: String): List<ChoiceOption> =
    listOfNotNull(ChoiceOption("", "Choose a provider").takeIf { current.isEmpty() }) + providerOptions(providers, current)

fun desktopModelHint(providers: List<ProviderStatus>, provider: String, modelCount: Int): String = when {
    providers.none { it.provider == provider && it.configured } ->
        "Add an API key or sign in for this provider in the web app to load its models."
    modelCount > 0 -> "$modelCount models available."
    else -> "Type a model ID."
}

/** What the bot list says under a bot's name. */
fun botListLine(agent: Agent, working: Boolean): String =
    if (working) "Working…" else preview(agent.lastMessage ?: "").nilIfEmpty ?: "No messages yet"
