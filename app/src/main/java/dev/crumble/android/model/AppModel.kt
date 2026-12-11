package dev.crumble.android.model

import kotlinx.serialization.builtins.ListSerializer
import dev.crumble.android.generated.JobHistoryItem
import kotlinx.serialization.json.JsonObject
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.crumble.android.generated.BotAvatarDefinition
import dev.crumble.android.generated.LearnedChange
import dev.crumble.android.generated.ScriptRun
import dev.crumble.android.generated.SkillPackage
import dev.crumble.android.generated.BotRequest
import dev.crumble.android.generated.CredentialRequest
import dev.crumble.android.generated.Credentials
import dev.crumble.android.generated.LoginRequest
import dev.crumble.android.generated.Logins
import dev.crumble.android.generated.PasswordManager
import dev.crumble.android.generated.Capabilities
import dev.crumble.android.network.APIClient
import dev.crumble.android.network.APIError
import dev.crumble.android.network.CHANGES_PAGE
import dev.crumble.android.network.HttpTransport
import dev.crumble.android.network.UrlConnectionTransport
import dev.crumble.android.network.domain
import dev.crumble.android.network.edited
import dev.crumble.android.network.friendlyError
import dev.crumble.android.push.ChatAttention
import dev.crumble.android.storage.CredentialStore
import dev.crumble.android.storage.InMemoryCredentialStore
import dev.crumble.android.ui.BotState
import dev.crumble.android.ui.placeholderAvatar
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID
import dev.crumble.android.generated.ReasoningPreview
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement

/** The website's sidebar pages, reached from the account menu. Everything else lives under Settings. */
val WORKSPACE_PAGES: List<Route> get() = listOf(Route.Memory, Route.Tasks, Route.Activity)

/** The website's settings sections, grouped the way Android's Settings groups its rows. */
val SETTINGS_GROUPS: List<List<Route>> get() = listOf(
    listOf(Route.General),
    listOf(Route.Skills, Route.Avatars),
)

val SETTINGS_PAGES: List<Route> get() = SETTINGS_GROUPS.flatten()

sealed class Route {
    data class AgentChat(val id: String) : Route()
    data object Memory : Route()
    data object Skills : Route()
    data object Tasks : Route()
    data object Activity : Route()
    data object Avatars : Route()
    data object Settings : Route()
    data object General : Route()
    data object Account : Route()
    data object NewChat : Route()

    /** Where Back leads. Null is Home. */
    val parent: Route?
        get() = when {
            this in SETTINGS_PAGES -> Settings
            this in WORKSPACE_PAGES || this == Settings -> Account
            else -> null
        }

    val title: String
        get() = when (this) {
            is AgentChat -> "Chat"
            Memory -> "Memory"
            Skills -> "Skills"
            Tasks -> "Automations"
            Activity -> "Activity"
            Avatars -> "Avatars"
            Settings -> "Settings"
            General -> "General"
            Account -> "Account"
            NewChat -> "New chat"
        }
}

data class AgentDraft(
    val id: UUID = UUID.randomUUID(),
    val isNew: Boolean,
    val agentID: String,
    val profileRevision: String? = null,
    var memory: String = "",
    var name: String = "",
    var description: String = "",
    var enabled: Boolean = true,
    var provider: String = "",
    var model: String = "",
    var instructions: String = "You are a thoughtful, capable personal assistant.",
    var avatar: BotAvatarDefinition? = null,
    var thinking: String = "off",
    var temperature: String = "",
    var maxOutput: String = "",
    var toolsMemory: Boolean = true,
    var toolsDelegate: Boolean = false,
    var mcpServers: Set<String> = emptySet(),
    var skills: List<Skill> = emptyList(),
    var sharedSkills: Set<String> = emptySet(),
    /** The bot request this draft edits; saving approves the request with the edits. */
    val botRequestID: String? = null,
    /** Tools the proposal asks for beyond the toggles every draft has. */
    var otherTools: Set<String> = emptySet(),
    /** Null follows the account's default. */
    var webSearchProvider: String? = null,
    /** Empty follows the bot's own provider and model. */
    var desktopProvider: String = "",
    var desktopModel: String = "",
    /** What the bot had when the editor opened; a granted tool stays visible when the server stops offering it. */
    val initialTools: Set<String> = emptySet(),
) {
    val chosenDesktopModel: ModelChoice?
        get() = desktopModel.trim().nilIfEmpty?.takeIf { desktopProvider.isNotEmpty() }?.let { ModelChoice(desktopProvider, it) }
}

data class MemoryDraft(
    val id: UUID = UUID.randomUUID(),
    val memoryID: String,
    var content: String,
    val profileRevision: String? = null,
    /** The owner is fixed when editing; null means shared. */
    var agentID: String? = null,
)

data class SkillDraft(
    val id: UUID = UUID.randomUUID(),
    val skillID: String,
    /** Null for a shared library skill; fixed bot owner for personal skills. */
    var agentID: String? = null,
    var name: String = "",
    var instructions: String = "",
    /** Bots that use a shared skill. */
    var usedBy: Set<String> = emptySet(),
)

/** The Avatars page: a definition being tried, and the bot it saves to, if any. */
data class AvatarPage(
    val botID: String = "",
    val profileRevision: String? = null,
    val value: BotAvatarDefinition = placeholderAvatar("crumble"),
    val saving: Boolean = false,
    val saved: Boolean = false,
)

data class TaskDraft(
    val id: UUID = UUID.randomUUID(),
    val scheduleID: String,
    var agentID: String,
    var name: String = "",
    var prompt: String = "",
    var kind: String = "prompt",
    var command: String = "",
    var timeoutSeconds: String = "600",
    var notify: Boolean = true,
    var onEvent: Boolean = false,
    var eventSourceID: String = "",
    var repeats: Boolean = false,
    /** The owner chose Custom, so a cron that happens to fit a preset stays in the raw field. */
    var customCron: Boolean = false,
    var cron: String = "0 9 * * *",
    var runDate: Instant = Instant.now().plusSeconds(3600).truncatedTo(ChronoUnit.MINUTES),
    var timezone: String = ZoneId.systemDefault().id,
    var enabled: Boolean = true,
)

private fun defaultAppScope(): CoroutineScope {
    val dispatcher = try {
        // Test if Main dispatcher is available in this environment
        Dispatchers.Main.immediate.isDispatchNeeded(kotlin.coroutines.EmptyCoroutineContext)
        Dispatchers.Main.immediate
    } catch (_: Throwable) {
        Dispatchers.Unconfined
    }
    return CoroutineScope(SupervisorJob() + dispatcher)
}

private const val DECISION_POLL_MS = 5_000L
private const val BOT_STATUS_POLL_MS = 5_000L
private const val JOB_REFRESH_MS = 3_000L
private const val IDLE_JOB_REFRESH_MS = 15_000L
private const val DESKTOP_STATUS_MS = 10_000L
private const val DESKTOP_HAND_BACK_ATTEMPTS = 3
private const val JOB_PAGE_SIZE = 100
private const val JOB_TRANSCRIPT_PAGE_SIZE = 200
private const val RECENT_CHAT_PREFIX = "recent-chat:"
private const val COMPOSER_DRAFT_PREFIX = "composer-draft:"
private const val DRAFT_SAVE_DELAY_MS = 500L
private const val THEME_KEY = "theme"
private val DRAFT_TOOLS = setOf("memory", "delegate")
private const val STILL_SAVING = "That change is still saving. Try again in a moment."
private const val BOT_RECORD = "agent:"
private const val MEMORY_RECORD = "memory:"
private const val SCHEDULE_RECORD = "schedule:"
private const val SKILL_RECORD = "skill:"
private const val BOT_SKILL_RECORD = "agent-skill:"

/**
 * The app's state and the actions that change it. Network work runs in coroutines on the model's
 * scope; results from a replaced connection or a previous agent are dropped.
 */
@Stable
class AppModel(
    client: APIClient? = null,
    private val credentials: CredentialStore = InMemoryCredentialStore(),
    private val notifier: ReplyNotifier = NoOpNotifier,
    private val scope: CoroutineScope = defaultAppScope(),
    environment: Map<String, String> = emptyMap(),
    loadCredentials: Boolean = client == null,
    private val transport: HttpTransport = UrlConnectionTransport,
    private val onSignOut: suspend (APIClient) -> Unit = {},
    private val onSessionReset: () -> Unit = {},
    private val onNotificationsChanged: () -> Unit = {},
) {
    val chatAttention = ChatAttention(scope)
    var attentionWindowID: String = ""
        private set

    fun newAttentionView(): String {
        attentionWindowID = newRequestID()
        chatAttention.newView()
        return attentionWindowID
    }

    private var botSnapshotRevision = 0
    private var attentionRefresh: Job? = null

    fun updateChatAttention() {
        chatAttention.update(client, appActive, route.attentionChat())
    }

    var serverURL by mutableStateOf("http://127.0.0.1:7337")
    var token by mutableStateOf("")
    var email by mutableStateOf("")
    var botRequests by mutableStateOf<List<BotRequest>>(emptyList())
    var decisionsLoaded by mutableStateOf(false)
    var decisionsFailed by mutableStateOf(false)
    var decidingIDs by mutableStateOf<Set<String>>(emptySet())
    var decisionErrors by mutableStateOf<Map<String, String>>(emptyMap())
    private var decisionsJob: Job? = null
    private var decisionsKey = ""
    var jobs by mutableStateOf<List<JobSummary>>(emptyList())
    var jobsLoaded by mutableStateOf(false)
    var jobsFailed by mutableStateOf(false)
    var showingJobs by mutableStateOf(false)
    var showingBotDetails by mutableStateOf(false)
    /** Bots the last status check found running; the selected bot's stream is fresher while it is open. */
    var workingBots by mutableStateOf<Set<String>>(emptySet())
    var jobPanel by mutableStateOf<JobPanel?>(null)
    private var jobsFollow: Job? = null
    private var chatJobsLoad: Job? = null
    private var chatJobsKey = ""
    private var jobPanelVersion = 0
    var botDesktop by mutableStateOf<BotDesktop?>(null)
        private set
    var desktopPreview by mutableStateOf<DesktopPreview?>(null)
        private set
    private var desktopAPI: APIClient? = null
    private var desktopFollow: Job? = null
    private var desktopTake: Job? = null
    private var desktopVersion = 0
    private var desktopPreviewPoll: Job? = null
    private var desktopPreviewVersion = 0
    private var desktopPreviewLink = 0
    var client: APIClient? by mutableStateOf(client)
        private set
    private var generation = 0
    var signingOut by mutableStateOf(false)
        private set

    var agents by mutableStateOf<List<Agent>>(emptyList())
    /** Null is home, the bot overview. */
    var route by mutableStateOf<Route?>(null)
    var selectedAgentID by mutableStateOf("")
        private set
    private var selectionVersion = 0
    private var awaitingInitialSnapshot = false
    private val recentChats = mutableMapOf<String, ChatSnapshot>()

    /** Names the server and account, so what one session stored never reaches another. */
    private fun sessionDigest(): String {
        val api = client
        val identity = "${api?.baseURL}\n${api?.token}"
        return MessageDigest.getInstance("SHA-256")
            .digest(identity.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    private fun cacheKey(id: String) = "$RECENT_CHAT_PREFIX${sessionDigest()}:$id"

    private fun cachedChat(id: String): ChatSnapshot? {
        val key = cacheKey(id)
        return recentChats[key] ?: runCatching {
            credentials.read(key)?.let { CrumbleJson.decodeFromString(ChatSnapshot.serializer(), it) }
        }.getOrNull()?.also { recentChats[key] = it }
    }

    private fun forgetCachedChat(id: String) {
        val key = cacheKey(id)
        recentChats.remove(key)
        credentials.delete(key)
    }

    /** Keep only recent confirmed rows; uploads and transient run state are never persisted here. */
    private fun cacheRecentChat() {
        if (selectedAgentID.isEmpty()) return
        val confirmed = messages.filter { it.deliveryState == MessageDeliveryState.confirmed }
        val tail = confirmed.takeLast(5)
        // Keep an entry intact so the history cursor cannot skip another row from that entry.
        val boundary = tail.firstOrNull()?.entryId
        val retained = if (boundary == null) tail else confirmed.dropWhile { it.entryId != boundary }
        val cached = ChatSnapshot(
            agentId = selectedAgentID,
            messages = retained,
            hasMore = hasMore || confirmed.size > retained.size,
            oldestEntryId = retained.firstOrNull()?.entryId ?: oldestEntryID.nilIfEmpty,
        )
        val key = cacheKey(selectedAgentID)
        if (recentChats[key] == cached) return
        recentChats[key] = cached
        runCatching { credentials.write(key, CrumbleJson.encodeToString(ChatSnapshot.serializer(), cached)) }
    }

    var snapshot by mutableStateOf<ChatSnapshot?>(null)
    var messages by mutableStateOf<List<Message>>(emptyList())
    var hasMore by mutableStateOf(false)
    var oldestEntryID by mutableStateOf("")
    var loadingOlder by mutableStateOf(false)
    var expanded by mutableStateOf<Set<String>>(emptySet())

    private var composerText by mutableStateOf("")

    /** The selected bot's text. Assigning it saves it, so nothing that changes the selection may write it. */
    var draft: String
        get() = composerText
        set(value) {
            if (value == composerText) return
            composerText = value
            saveDraft(botDraft(selectedAgentID), value)
        }
    var attachments by mutableStateOf<List<PendingAttachment>>(emptyList())
    var replyTo by mutableStateOf<Message?>(null)

    /** The other bots' composers; the selected bot's lives in `draft`, `attachments`, and `replyTo`. */
    private val parkedComposers = mutableMapOf<String, ChatComposer>()

    /** Text waiting to reach the store, by key; empty means delete. Attachments and reply targets are never stored. */
    private val unsavedDrafts = mutableMapOf<String, String>()
    private var draftSave: Job? = null

    private fun botDraft(id: String): String? =
        if (id.isEmpty() || client?.token.isNullOrEmpty()) null else "$COMPOSER_DRAFT_PREFIX${sessionDigest()}:bot:$id"

    // Encrypting on every keystroke would slow typing, so the store sees the text once it settles.
    private fun saveDraft(key: String?, text: String) {
        unsavedDrafts[key ?: return] = text
        draftSave?.cancel()
        draftSave = scope.launch {
            delay(DRAFT_SAVE_DELAY_MS)
            saveDrafts()
        }
    }

    /** Runs when the app leaves the screen too, because the system may end the process without warning. */
    fun saveDrafts() {
        draftSave?.cancel()
        for ((key, text) in unsavedDrafts) {
            runCatching { if (text.isEmpty()) credentials.delete(key) else credentials.write(key, text) }
        }
        unsavedDrafts.clear()
    }

    private fun savedDraft(key: String?): String {
        if (key == null) return ""
        return unsavedDrafts[key] ?: runCatching { credentials.read(key) }.getOrNull().orEmpty()
    }

    private fun forgetDrafts() {
        draftSave?.cancel()
        unsavedDrafts.clear()
        credentials.deletePrefixed(COMPOSER_DRAFT_PREFIX)
    }

    private data class PendingSend(
        val content: String,
        val replyTo: String,
        val attachments: List<PendingAttachment>,
        val uploadedFiles: MutableMap<UUID, String> = mutableMapOf(),
    )

    private data class PendingPreview(
        val requestID: String,
        val text: String,
    )

    /** Optimistic rows and their upload payloads survive changing the selected bot. */
    private val pendingMessages = mutableMapOf<String, MutableList<Message>>()
    private val pendingSends = mutableMapOf<String, MutableMap<String, PendingSend>>()
    private val pendingPreviews = mutableMapOf<String, PendingPreview>()

    /** File bytes are scoped to the connection and chat; screenshots retain their entry/index key. */
    var attachmentBytes by mutableStateOf<Map<String, ByteArray>>(emptyMap())
        private set
    private val deletedFileKeys = mutableSetOf<String>()

    private var activeRequests = 0
    var pendingMutations by mutableStateOf<Set<String>>(emptySet())
        private set
    var mutationRevision = 0
        private set

    /** What each pending mutation changes, as "kind:id"; a read keeps these records as they are here. */
    private val activeRecords = mutableMapOf<String, Set<String>>()

    /** The revision each record's last mutation settled at, so a read can tell it started too early. */
    private val settledRecords = mutableMapOf<String, Int>()
    var loading by mutableStateOf(false)
    var errorText by mutableStateOf("")
    var notice by mutableStateOf("")
    var streamStatus by mutableStateOf("")
    var savingConnection by mutableStateOf(false)
        private set
    private var streamJob: Job? = null
    private var activityJob: Job? = null

    var agentMemories by mutableStateOf<Map<String, List<Memory>>>(emptyMap())
    private var memoryLoadVersion = 0
    var sharedMemories by mutableStateOf<List<Memory>>(emptyList())
    /** Why an owner's memories didn't load, by bot ID, or SKILLS_SHARED for shared memory. */
    var memoryErrors by mutableStateOf<Map<String, String>>(emptyMap())
    /** Null shows every owner; otherwise SKILLS_SHARED or a bot's ID. */
    var memoryScope by mutableStateOf<String?>(null)
    var sharedSkills by mutableStateOf<List<SharedSkill>>(emptyList())
    var agentSkills by mutableStateOf<Map<String, List<SkillPackage>>>(emptyMap())
    var agentSkillErrors by mutableStateOf<Map<String, String>>(emptyMap())
        private set
    var changes by mutableStateOf<List<LearnedChange>>(emptyList())
    var showingChanges by mutableStateOf(false)
    var changesLoading by mutableStateOf(false)
        private set
    var changesHasMore by mutableStateOf(false)
        private set
    var changesError by mutableStateOf("")
    private var changesVersion = 0
    var avatarPage by mutableStateOf(AvatarPage())
    var schedules by mutableStateOf<List<Schedule>>(emptyList())
    var schedulesLoaded by mutableStateOf(false)
    var schedulesError by mutableStateOf("")
    var executions by mutableStateOf<List<Execution>>(emptyList())
    var scriptRuns by mutableStateOf<Map<String, List<ScriptRun>>>(emptyMap())
    var taskRunsLoading by mutableStateOf(false)
    var taskRunsError by mutableStateOf("")
    private var taskRunsVersion = 0
    var taskTab by mutableStateOf(TaskTab.Tasks)
        private set
    var capabilities by mutableStateOf<Capabilities?>(null)
    val desktopAvailable: Boolean
        get() = capabilities?.desktop == true
    val jobsAvailable: Boolean
        get() = jobs.isNotEmpty() || capabilities?.coding == true || desktopAvailable
    var eventSources by mutableStateOf<List<EventSource>>(emptyList())
    var eventSourcesLoaded by mutableStateOf(false)
    var eventSourcesError by mutableStateOf("")
    private var eventSourcesVersion = 0
    var deletingEventSources by mutableStateOf<Set<String>>(emptySet())
    var eventSourceErrors by mutableStateOf<Map<String, String>>(emptyMap())
    var activityFeed by mutableStateOf(ActivityFeedState())
    val activities: List<ActivityRecord>
        get() = activityFeed.items
    private var activityLoadVersion = 0
    var mcpServers by mutableStateOf<List<MCPServer>>(emptyList())
    var providers by mutableStateOf<List<ProviderStatus>>(emptyList())
    var models by mutableStateOf<List<ModelSummary>>(emptyList())
    var desktopModels by mutableStateOf<List<ModelSummary>>(emptyList())

    var agentDraft by mutableStateOf<AgentDraft?>(null)
    var memoryDraft by mutableStateOf<MemoryDraft?>(null)
    var eventSourceDraft by mutableStateOf<EventSourceDraft?>(null)
    var skillDraft by mutableStateOf<SkillDraft?>(null)
    var showingPalette by mutableStateOf(false)
    var theme by mutableStateOf(ThemeChoice.of(credentials.read(THEME_KEY)) ?: ThemeChoice.System)
        private set
    private var accountTheme = theme
    private var themeSaving = false
    private var themeChanges = 0
    private val notificationSettings = NotificationSettings(credentials)
    var replyNotifications by mutableStateOf(notificationSettings.replies)
        private set
    var notificationSound by mutableStateOf(notificationSettings.sound)
        private set
    /** Android's own verdict, reported by the activity. */
    var notificationsAllowed by mutableStateOf(true)
    var botCredentials by mutableStateOf<Map<String, Credentials>>(emptyMap())
    var botLogins by mutableStateOf<Map<String, Logins>>(emptyMap())
    var credentialForm by mutableStateOf<CredentialForm?>(null)
    var loginForm by mutableStateOf<LoginForm?>(null)
    var freshSecretRequests by mutableStateOf<Set<String>>(emptySet())
    var passwordManagers by mutableStateOf<List<PasswordManager>>(emptyList())

    /** How a bot's requests for one kind of secret are read and answered; credentials and logins behave alike. */
    private class SecretOps<D>(
        val kind: String,
        val read: suspend (APIClient, String) -> D,
        val decline: suspend (APIClient, String, String) -> Unit,
        val withoutRequest: (D, String) -> D,
        val restored: (D, D, String) -> D,
        val lists: () -> Map<String, D>,
        val store: (Map<String, D>) -> Unit,
    )

    private val credentialOps = SecretOps(
        kind = "credential",
        read = { api, id -> api.credentials(id) },
        decline = { api, id, name -> api.declineCredential(id, name) },
        withoutRequest = { list, name -> list.copy(requests = list.requests.filterNot { it.name == name }) },
        restored = { list, before, name -> list.restored(before, name) },
        lists = { botCredentials },
        store = { botCredentials = it },
    )

    private val loginOps = SecretOps(
        kind = "login",
        read = { api, id -> api.logins(id) },
        decline = { api, id, name -> api.declineLogin(id, name) },
        withoutRequest = { list, name -> list.copy(requests = list.requests.filterNot { it.name == name }) },
        restored = { list, before, name -> list.restored(before, name) },
        lists = { botLogins },
        store = { botLogins = it },
    )

    private val secretRevisions = mutableMapOf<String, Int>()

    var confirmingDelete by mutableStateOf(false)


    var appActive by mutableStateOf(true)

    init {
        if (loadCredentials) {
            val savedUrl = credentials.read("server-url")
            if (!savedUrl.isNullOrEmpty()) serverURL = savedUrl
            val savedToken = credentials.read("server-token")
            if (savedToken != null) token = savedToken
            credentials.read("account-email")?.let { email = it }
        }
        val envUrl = environment["CRUMBLE_URL"]?.trim()
        if (!envUrl.isNullOrEmpty()) {
            serverURL = envUrl.trimmingTrailingSlashes
        }
        val envToken = environment["CRUMBLE_TOKEN"]
        if (!envToken.isNullOrEmpty()) {
            token = envToken
        }
        if (this.client == null) {
            this.client = APIClient(baseURL = serverURL, token = token)
        }
    }

    val selectedAgent: Agent?
        get() = agents.firstOrNull { it.id == selectedAgentID }

    fun botState(agent: Agent): BotState = when {
        isWorking(agent.id) -> BotState.working
        !agent.enabled && (agent.status == null || agent.status == "idle") -> BotState.sleeping
        else -> BotState.idle
    }

    /** Authoritative bot status wins over chat execution state and local delivery state. */
    fun isWorking(agentID: String): Boolean {
        val status = agents.firstOrNull { it.id == agentID }?.status
        if (status != null) return status == "working" || status == "thinking"
        val live = snapshot?.takeIf { agentID == selectedAgentID }
        return live?.isRunning ?: (agentID in workingBots)
    }

    private var botStatusRevision = 0L

    private fun updateBotStatus(agentID: String, status: String) {
        botStatusRevision += 1
        agents = agents.map { if (it.id == agentID) it.copy(status = status) else it }
    }

    /** Reads every bot's status. A failed read keeps what was known rather than calling the bot idle. */
    suspend fun refreshBotStatuses() {
        val api = client ?: return
        val gen = generation
        val revision = botStatusRevision
        val ids = agents.filter { it.enabled && !it.id.startsWith("pending:") }.map { it.id }
        val results = coroutineScope {
            ids.map { id -> async { id to attempt { api.chat(id, limit = 1) } } }.awaitAll()
        }
        if (generation != gen) return
        if (client !== api || botStatusRevision != revision) return
        results.forEach { (id, result) -> result.getOrNull()?.status?.let { updateBotStatus(id, it) } }
        val running = results.mapNotNull { (id, result) ->
            result.getOrNull()?.let { chat ->
                id to (chat.status?.let { it == "thinking" || it == "working" } ?: chat.isRunning)
            }
        }.toMap()
        val known = agents.mapTo(HashSet()) { it.id }
        workingBots = (workingBots.filterTo(HashSet()) { running[it] != false } + running.filterValues { it }.keys)
            .filterTo(HashSet()) { it in known }
    }

    /** Keeps statuses fresh for as long as the caller shows the bot list. */
    suspend fun followBotStatuses() {
        while (currentCoroutineContext().isActive) {
            if (appActive) refreshBotStatuses()
            delay(BOT_STATUS_POLL_MS)
        }
    }

    // MARK: Requests

    private fun request(work: suspend (APIClient) -> (() -> Unit)?) {
        val currentClient = client
        if (currentClient == null) {
            errorText = "Connect to your server in Settings."
            return
        }
        val gen = generation
        activeRequests += 1
        loading = true
        errorText = ""
        scope.launch {
            try {
                val apply = work(currentClient)
                if (generation != gen) return@launch
                finishRequest()
                apply?.invoke()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (generation != gen) return@launch
                finishRequest()
                errorText = friendlyError(e)
            }
        }
    }

    private fun finishRequest() {
        activeRequests = maxOf(0, activeRequests - 1)
        loading = activeRequests > 0
    }

    /** Applies local intent immediately; failed requests restore only the affected record. */
    fun optimisticMutation(
        key: String,
        update: () -> Unit,
        rollback: () -> Unit,
        fail: (String) -> Unit = { errorText = it },
        touches: Set<String> = emptySet(),
        onBusy: () -> Unit = { errorText = STILL_SAVING },
        work: suspend (APIClient) -> (() -> Unit)?,
    ) {
        val currentClient = client
        if (currentClient == null) {
            errorText = "Connect to your server in Settings."
            return
        }
        if (pendingMutations.contains(key)) {
            onBusy()
            return
        }
        pendingMutations = pendingMutations + key
        activeRecords[key] = touches + key
        val gen = generation
        mutationRevision += 1
        update()
        activeRequests += 1
        loading = true
        errorText = ""
        scope.launch {
            try {
                val confirm = work(currentClient)
                if (generation != gen) return@launch
                settleMutation(key)
                finishRequest()
                confirm?.invoke()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (generation != gen) return@launch
                settleMutation(key)
                finishRequest()
                rollback()
                fail(friendlyError(e))
            }
        }
    }

    private fun settleMutation(key: String) {
        pendingMutations = pendingMutations - key
        mutationRevision += 1
        activeRecords.remove(key).orEmpty().forEach { settledRecords[it] = mutationRevision }
    }

    /** Whether a read from `revision` may predate a change that finished, so it must fetch again. */
    private fun settledSince(revision: Int, vararg kinds: String): Boolean =
        settledRecords.any { (record, at) -> at > revision && kinds.any(record::startsWith) }

    /** The server's list, with records that have a mutation on its way kept as they are here. */
    private fun <T> withLocalChanges(loaded: List<T>, local: List<T>, kind: String, idOf: (T) -> String): List<T> {
        val changing = activeRecords.values.flatten().filter { it.startsWith(kind) }.map { it.removePrefix(kind) }.toSet()
        if (changing.isEmpty()) return loaded
        val mine = local.associateBy(idOf)
        val known = loaded.mapTo(HashSet(), idOf)
        return loaded.mapNotNull { if (idOf(it) in changing) mine[idOf(it)] else it } +
            local.filter { idOf(it) in changing && idOf(it) !in known }
    }

    private fun applyBots(loaded: List<Agent>) {
        agents = withLocalChanges(loaded, agents, BOT_RECORD, Agent::id)
    }

    fun showNotice(text: String) {
        notice = text
        scope.launch {
            delay(2500L)
            if (notice == text) notice = ""
        }
    }

    // MARK: Agents and chat

    fun refresh() {
        loadAccount()
        loadBotList()
        loadCapabilities()
    }

    private fun loadBotList() {
        val revision = mutationRevision
        request { api ->
            val loaded = api.agents()
            return@request {
                if (settledSince(revision, BOT_RECORD)) {
                    loadBotList()
                } else {
                    applyBots(loaded)
                    var chosen = selectedAgentID
                    if (agents.none { it.id == chosen }) {
                        chosen = agents.firstOrNull { !it.id.startsWith("pending:") }?.id ?: ""
                    }
                    val inConversation = route is Route.AgentChat
                    if (chosen.isEmpty() || (!inConversation && chosen != selectedAgentID)) {
                        cancelStream()
                        switchComposer(chosen)
                        selectedAgentID = chosen
                        snapshot = null
                        messages = emptyList()
                    } else if (route is Route.AgentChat) {
                        selectAgent(chosen)
                    }
                    // A reconnect emptied the open page, and its reads may need the bots that just arrived.
                    route?.takeUnless { inConversation }?.let(::openPanel)
                }
            }
        }
    }

    fun navigate(to: Route?) {
        when (to) {
            null -> openHome()
            is Route.AgentChat -> {
                if (to.id != selectedAgentID || route != to) {
                    selectAgent(to.id)
                }
            }
            else -> openPanel(to)
        }
    }

    /** Parks what the owner is writing to the selected bot and picks up what they left with `id`. */
    private fun switchComposer(id: String) {
        if (id == selectedAgentID) return
        val current = ChatComposer(draft, attachments, replyTo)
        if (current != ChatComposer()) parkedComposers[selectedAgentID] = current
        val next = parkedComposers.remove(id) ?: ChatComposer(draft = savedDraft(botDraft(id)))
        composerText = next.draft
        attachments = next.attachments
        replyTo = next.replyTo
    }

    /** Opens the bot's one continuous chat and follows its event stream. */
    fun selectAgent(id: String) {
        if (route != Route.AgentChat(id)) clearSecretDrafts()
        if (id != selectedAgentID) showingBotDetails = false
        stopChat()
        // A refresh reselects the same bot, which must not take the desktop away from its owner.
        if (botDesktop?.agentID != id) closeBotDesktop()
        selectionVersion += 1
        val version = selectionVersion
        switchComposer(id)
        selectedAgentID = id
        route = Route.AgentChat(id)
        botRequests = emptyList()
        decisionsLoaded = false
        decisionsFailed = false
        decisionErrors = emptyMap()
        freshSecretRequests = emptySet()
        jobs = emptyList()
        jobsLoaded = false
        jobsFailed = false
        if (agentDraft?.botRequestID != null) agentDraft = null
        val cached = cachedChat(id)
        snapshot = cached?.copy(messages = null)
        messages = cached?.messages.orEmpty() + pendingMessages[id].orEmpty()
        hasMore = cached?.hasMore ?: false
        oldestEntryID = cached?.oldestEntryId ?: ""
        awaitingInitialSnapshot = true
        loadingOlder = false
        // A stream begins with a fresh snapshot. Reopening a cached chat needs no extra GET.
        if (cached != null) {
            client?.let { api -> streamJob = scope.launch { streamChat(api, id, version) } }
            return
        }
        request { api ->
            val snap = api.chat(id, limit = 5)
            return@request {
                if (selectionVersion == version && selectedAgentID == id) {
                    applySnapshot(snap)
                    streamJob = scope.launch { streamChat(api, id, version) }
                }
            }
        }
    }

    /** Keeps older pages the owner already loaded; snapshots only carry the newest page. */
    fun applySnapshot(incoming: ChatSnapshot) {
        botSnapshotRevision += 1
        val incomingMessages = incoming.messages ?: emptyList()
        val acknowledged = incomingMessages.mapNotNull { it.requestId }.toSet()
        if (acknowledged.isNotEmpty()) {
            // A send that only looked failed arrived after all, so its restored draft must not go out again.
            val restored = pendingMessages[selectedAgentID].orEmpty()
                .filter { it.deliveryState == MessageDeliveryState.failed && it.requestId in acknowledged }
                .mapNotNull { pendingSends[selectedAgentID]?.get(it.requestId) }
            if (restored.any(::composerHolds)) clearComposer()
            pendingMessages[selectedAgentID]?.removeAll { acknowledged.contains(it.requestId ?: "") }
            for (reqId in acknowledged) {
                pendingSends[selectedAgentID]?.remove(reqId)
                if (pendingPreviews[selectedAgentID]?.requestID == reqId) {
                    pendingPreviews.remove(selectedAgentID)
                }
            }
        }
        val local = pendingMessages[selectedAgentID] ?: emptyList()
        val confirmed = if (awaitingInitialSnapshot) {
            // Cached rows may be far behind. Replace them to avoid a hole in the history cursor.
            hasMore = incoming.hasMore ?: false
            oldestEntryID = incoming.oldestEntryId ?: ""
            awaitingInitialSnapshot = false
            incomingMessages
        } else {
            mergeMessages(
                messages.filter { it.deliveryState == MessageDeliveryState.confirmed },
                incomingMessages,
            )
        }
        messages = reconcileDeletedFiles("bot/$selectedAgentID", confirmed + local)
        snapshot = incoming.copy(messages = null)
        incoming.status?.let { updateBotStatus(selectedAgentID, it) }
        cacheRecentChat()
        followDecisions()
        refreshChatJobs()
    }

    fun cancelStream() {
        stopChat()
        closeBotDesktop()
    }

    private fun stopChat() {
        snapshot?.let { workingBots = if (it.isRunning) workingBots + selectedAgentID else workingBots - selectedAgentID }
        streamJob?.cancel()
        streamJob = null
        streamStatus = ""
        decisionsJob?.cancel()
        decisionsKey = ""
        closeJobs()
    }

    private fun hasPendingDecision(): Boolean =
        messages.any { message ->
            message.botRequest?.let { ref -> botRequests.any { it.id == ref.id && it.status == "pending" } } == true ||
                message.credentialRequest?.let { ref -> botCredentials[selectedAgentID]?.requests?.any { ref.answers(it.name, it.requestedAt) } } == true ||
                message.loginRequest?.let { ref -> botLogins[selectedAgentID]?.requests?.any { ref.answers(it.name, it.requestedAt) } } == true
        }

    private fun secretRefs() = messages.flatMap {
        listOfNotNull(it.credentialRequest?.let(::credentialReadKey), it.loginRequest?.let(::loginReadKey))
    }

    private suspend fun loadDecisions(api: APIClient, agentID: String) {
        try {
            val requests = if (messages.any { it.botRequest != null }) api.botRequests(agentID) else emptyList()
            val asked = secretRefs().toSet()
            val credentialMark = secretMark("credential", agentID)
            val loginMark = secretMark("login", agentID)
            val credentialList = if (messages.any { it.credentialRequest != null }) api.credentials(agentID) else null
            val loginList = if (messages.any { it.loginRequest != null }) api.logins(agentID) else null
            if (selectedAgentID != agentID) return
            botRequests = requests
            if (credentialList != null && secretSettled("credential", agentID, credentialMark)) botCredentials = botCredentials + (agentID to credentialList)
            if (loginList != null && secretSettled("login", agentID, loginMark)) botLogins = botLogins + (agentID to loginList)
            freshSecretRequests = asked
            val editing = agentDraft?.botRequestID
            if (editing != null && requests.none { it.id == editing && it.status == "pending" }) agentDraft = null
            decisionsLoaded = true
            decisionsFailed = false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (selectedAgentID == agentID) decisionsFailed = true
        }
    }

    // Another client, a stopped job, or a restart can settle a decision, so keep reading while one waits.
    private fun followDecisions() {
        val refs = messages.flatMap {
            listOfNotNull(it.botRequest?.id)
        } + secretRefs()
        val key = selectedAgentID + "\n" + refs.joinToString("\n")
        val api = client
        if (refs.isEmpty() || key == decisionsKey || api == null) return
        val agentID = selectedAgentID
        decisionsKey = key
        decisionsJob?.cancel()
        decisionsJob = scope.launch {
            do {
                loadDecisions(api, agentID)
                if (decisionsFailed || hasPendingDecision()) delay(DECISION_POLL_MS)
            } while (isActive && (decisionsFailed || hasPendingDecision()))
        }
    }

    private fun decide(id: String, work: suspend (APIClient, String) -> (() -> Unit)?) {
        val api = client ?: return
        if (id in decidingIDs) return
        val agentID = selectedAgentID
        val gen = generation
        decidingIDs = decidingIDs + id
        decisionErrors = decisionErrors - id
        scope.launch {
            try {
                val confirm = work(api, agentID)
                if (generation == gen) confirm?.invoke()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == gen) decisionErrors = decisionErrors + (id to friendlyError(e))
            } finally {
                decidingIDs = decidingIDs - id
            }
            if (generation == gen) loadDecisions(api, agentID)
        }
    }

    fun decideBotRequest(id: String, approve: Boolean) = decide(id) { api, agentID ->
        if (approve) {
            val created = api.approveBotRequest(agentID, id)
            return@decide { addCreatedBot(created) }
        }
        api.declineBotRequest(agentID, id)
        null
    }

    private fun addCreatedBot(created: Agent) {
        if (agents.none { it.id == created.id }) agents = agents + created
    }

    /** Opens the bot editor on a pending request's proposal; its save button approves the edits. */
    fun openBotRequestEditor(id: String) {
        val request = botRequests.firstOrNull { it.id == id && it.status == "pending" } ?: return
        val proposal = request.proposal
        val tools = proposal.tools.orEmpty()
        val draft = AgentDraft(
            isNew = true,
            agentID = "",
            name = proposal.name,
            description = proposal.description.orEmpty(),
            enabled = true,
            provider = proposal.provider.orEmpty(),
            model = proposal.model.orEmpty(),
            instructions = proposal.instructions.orEmpty(),
            avatar = proposal.avatar.domain(),
            thinking = proposal.inference?.thinkingLevel ?: "off",
            temperature = proposal.inference?.temperature?.toString().orEmpty(),
            maxOutput = proposal.inference?.maxOutputTokens?.toString().orEmpty(),
            toolsMemory = "memory" in tools,
            toolsDelegate = "delegate" in tools,
            mcpServers = proposal.mcpServers.orEmpty().toSet(),
            botRequestID = id,
            otherTools = tools.toSet() - DRAFT_TOOLS,
            webSearchProvider = proposal.webSearchProvider,
            desktopProvider = proposal.desktopModel?.provider.orEmpty(),
            desktopModel = proposal.desktopModel?.model.orEmpty(),
            initialTools = tools.toSet(),
        )
        errorText = ""
        decisionErrors = decisionErrors - id
        agentDraft = draft
        loadEditorData(draft.provider)
    }

    private fun approveEditedBotRequest(id: String, draft: AgentDraft, input: Agent) {
        val request = botRequests.firstOrNull { it.id == id } ?: return
        decide(id) { api, agentID ->
            val created = api.approveBotRequest(agentID, id, request.proposal.edited(input))
            return@decide {
                addCreatedBot(created)
                if (agentDraft?.id == draft.id) agentDraft = null
            }
        }
    }

    // MARK: Jobs

    private suspend fun loadJobs(api: APIClient, agentID: String, gen: Int = generation) {
        fun current() = generation == gen && selectedAgentID == agentID
        try {
            val loaded = coroutineScope {
                val coding = async { api.jobs(agentID, JobKind.coding) }
                val desktop = async { api.jobs(agentID, JobKind.desktop) }
                coding.await() + desktop.await()
            }
            if (!current()) return
            jobs = loaded
            jobsLoaded = true
            jobsFailed = false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (current()) jobsFailed = true
        }
    }

    // A job card's status only changes when a job message arrives; the panel follows progress itself.
    private fun refreshChatJobs() {
        val api = client ?: return
        val count = messages.count { jobOf(it) != null || isJobOrigin(it.origin?.kind) }
        val key = "$selectedAgentID\n$count"
        if (messages.none { jobOf(it) != null } || key == chatJobsKey) return
        val agentID = selectedAgentID
        chatJobsKey = key
        chatJobsLoad?.cancel()
        chatJobsLoad = scope.launch { loadJobs(api, agentID) }
    }

    private suspend fun loadJobHistory(api: APIClient, agentID: String, job: JobRef, version: Int) {
        try {
            val pending = jobPanel?.takeIf { jobPanelVersion == version }?.items
                ?.filterIsInstance<JobHistoryItem.Variant3>()?.filter { it.value.result == null }?.map { it.value.id }?.toMutableSet() ?: return
            val page = api.jobHistory(agentID, job, before = null, limit = JOB_PAGE_SIZE)
            val refreshed = page.items.associateByTo(mutableMapOf()) { it.id }
            pending.removeAll(refreshed.keys)
            var next = page.oldestEntryId.takeIf { page.hasMore }
            val visited = mutableSetOf<String>()
            while (pending.isNotEmpty() && next != null && visited.add(next)) {
                val older = api.jobHistory(agentID, job, before = next, limit = JOB_PAGE_SIZE)
                older.items.filter { it.id in pending }.forEach { refreshed[it.id] = it }
                pending.removeAll(refreshed.keys)
                next = older.oldestEntryId.takeIf { older.hasMore }
            }
            val panel = jobPanel?.takeIf { jobPanelVersion == version } ?: return
            jobPanel = panel.copy(
                messages = mergeJobPages(panel.messages, page.messages),
                items = mergeJobItems(panel.items.map { refreshed[it.id] ?: it }, page.items),
                hasMore = if (panel.loaded) panel.hasMore else page.hasMore == true,
                oldestEntryID = if (panel.loaded) panel.oldestEntryID else page.oldestEntryId,
                loaded = true,
                failed = false,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            jobPanel = jobPanel?.takeIf { jobPanelVersion == version }?.copy(failed = true) ?: jobPanel
        }
    }

    private fun followJobs() {
        val api = client ?: return
        val agentID = selectedAgentID
        jobsFollow?.cancel()
        jobsFollow = scope.launch {
            var seenStatus: String? = null
            while (isActive) {
                loadJobs(api, agentID)
                val panel = jobPanel
                val status = panel?.let { open -> jobs.firstOrNull { it.ref.matches(open.job) }?.status }
                if (panel != null && (!panel.loaded || panel.failed || jobWorking(status) || status != seenStatus)) {
                    loadJobHistory(api, agentID, panel.job, jobPanelVersion)
                }
                seenStatus = status
                val watched = if (panel != null) jobWorking(status) else jobs.any { jobWorking(it.status) }
                delay(if (watched) JOB_REFRESH_MS else IDLE_JOB_REFRESH_MS)
            }
        }
    }

    fun openBotDetails() {
        showingBotDetails = true
        schedulesError = ""
        loadSchedules()
        loadEventSources()
    }

    fun openJobList() {
        showingJobs = true
        followJobs()
    }

    fun closeJobList() {
        showingJobs = false
        if (jobPanel == null) jobsFollow?.cancel()
    }

    fun openJob(job: JobRef) {
        jobPanelVersion += 1
        jobPanel = JobPanel(job.copy(status = null))
        followJobs()
    }

    fun closeJob() {
        jobPanelVersion += 1
        jobPanel = null
        if (!showingJobs) jobsFollow?.cancel()
    }

    fun retryJobHistory() = followJobs()

    private fun closeJobs() {
        jobsFollow?.cancel()
        chatJobsLoad?.cancel()
        chatJobsKey = ""
        jobPanelVersion += 1
        jobPanel = null
        showingJobs = false
    }

    fun loadEarlierJobActivity() {
        val panel = jobPanel ?: return
        val api = client ?: return
        val before = panel.oldestEntryID ?: return
        if (panel.loadingEarlier) return
        val agentID = selectedAgentID
        val version = jobPanelVersion
        jobPanel = panel.copy(loadingEarlier = true)
        scope.launch {
            try {
                val page = api.jobHistory(agentID, panel.job, before, JOB_PAGE_SIZE)
                val current = jobPanel?.takeIf { jobPanelVersion == version } ?: return@launch
                val known = current.messages.map { it.id }.toSet()
                val knownItems = current.items.map { it.id }.toSet()
                jobPanel = current.copy(
                    messages = page.messages.filterNot { it.id in known } + current.messages,
                    items = page.items.filterNot { it.id in knownItems } + current.items,
                    hasMore = page.hasMore == true,
                    oldestEntryID = page.oldestEntryId,
                    loadingEarlier = false,
                    failed = false,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                jobPanel = jobPanel?.takeIf { jobPanelVersion == version }?.copy(loadingEarlier = false, failed = true) ?: jobPanel
            }
        }
    }

    /** Reads every page of the open job's transcript, then hands its Markdown to `write`. */
    fun downloadJobTranscript(write: suspend (String) -> Unit) {
        val panel = jobPanel ?: return
        val api = client ?: return
        if (panel.downloading) return
        val agentID = selectedAgentID
        val version = jobPanelVersion
        jobPanel = panel.copy(downloading = true, downloadFailed = false)
        scope.launch {
            val failed = try {
                val pages = mutableListOf<List<Message>>()
                var before: String? = null
                do {
                    val page = api.jobHistory(agentID, panel.job, before, JOB_TRANSCRIPT_PAGE_SIZE)
                    pages.add(page.messages.orEmpty())
                    before = page.oldestEntryId.takeIf { page.hasMore == true }
                } while (before != null)
                write(jobMarkdown(panel.job, pages.asReversed().flatten()))
                false
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                true
            }
            jobPanel = jobPanel?.takeIf { jobPanelVersion == version }?.copy(downloading = false, downloadFailed = failed) ?: jobPanel
        }
    }

    fun openBotDesktop(agentID: String = selectedAgentID) {
        val api = client ?: return
        if (agentID.isEmpty() || botDesktop?.agentID == agentID) return
        closeBotDesktop()
        desktopVersion += 1
        val version = desktopVersion
        desktopAPI = api
        botDesktop = BotDesktop(agentID)
        desktopFollow = scope.launch { followDesktopControl(api, agentID, version) }
        reconnectDesktopViewer()
        syncDesktopPreview()
    }

    fun reconnectDesktopViewer() {
        val desktop = botDesktop ?: return
        val api = desktopAPI ?: return
        if (desktop.viewer.connecting) return
        val version = desktopVersion
        fun finish(link: DesktopLink) {
            if (version == desktopVersion) botDesktop = botDesktop?.copy(viewer = link)
        }
        finish(DesktopLink(connecting = true))
        scope.launch {
            try {
                finish(DesktopLink(api.desktopViewerURL(api.createDesktopViewer(desktop.agentID))))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                finish(DesktopLink(error = friendlyError(e)))
            }
        }
    }

    /** Taking control pauses the bot's desktop job, so it reads as done only once the server confirms. */
    fun setDesktopHolder(holder: String) {
        val desktop = botDesktop ?: return
        val api = desktopAPI ?: return
        if (desktop.control == null || desktop.taking != null) return
        val version = desktopVersion
        botDesktop = desktop.copy(taking = holder, takeError = "")
        desktopTake = scope.launch {
            try {
                val control = api.setDesktopHolder(desktop.agentID, holder)
                if (version == desktopVersion) {
                    botDesktop = botDesktop?.let { it.copy(control = newerControl(it.control, control), taking = null) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (version == desktopVersion) botDesktop = botDesktop?.copy(taking = null, takeError = friendlyError(e))
            }
        }
    }

    /** The viewer's connection ended or its page failed; the link is spent. */
    fun desktopViewerLost(url: String) {
        botDesktop?.takeIf { it.viewer.url == url }?.let { botDesktop = it.copy(viewer = DesktopLink(error = DESKTOP_UNAVAILABLE)) }
        desktopPreview?.takeIf { it.viewer.url == url }?.let { desktopPreview = it.copy(viewer = DesktopLink(error = DESKTOP_UNAVAILABLE)) }
    }

    /** Leaving hands control back so the bot's job can continue. `leaving` must outlive the screen. */
    fun closeBotDesktop(leaving: CoroutineScope = scope) {
        val desktop = botDesktop ?: return
        val api = desktopAPI
        desktopVersion += 1
        botDesktop = null
        desktopAPI = null
        desktopFollow?.cancel()
        desktopFollow = null
        val take = desktopTake
        desktopTake = null
        if (api != null && (desktop.owner || desktop.taking == DESKTOP_OWNER)) {
            leaving.launch {
                // A take still in flight must land first, or it would leave the owner holding a closed desktop.
                take?.join()
                handBackDesktop(api, desktop.agentID)
            }
        }
        syncDesktopPreview()
    }

    private suspend fun handBackDesktop(api: APIClient, agentID: String) {
        repeat(DESKTOP_HAND_BACK_ATTEMPTS) { attempt ->
            try {
                api.setDesktopHolder(agentID, DESKTOP_BOT)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                if (attempt < DESKTOP_HAND_BACK_ATTEMPTS - 1) delay(1_000L shl attempt)
            }
        }
        errorText = DESKTOP_HAND_BACK_FAILED
    }

    private suspend fun followDesktopControl(api: APIClient, agentID: String, version: Int) {
        var backoffMs = 500L
        while (scope.isActive) {
            try {
                api.desktopEvents(agentID) { control ->
                    if (version != desktopVersion) return@desktopEvents
                    backoffMs = 500L
                    botDesktop = botDesktop?.let { it.copy(control = newerControl(it.control, control)) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (e is APIError && e.statusCode == 401) {
                    if (version == desktopVersion) botDesktop = botDesktop?.copy(takeError = friendlyError(e))
                    return
                }
            }
            delay(backoffMs)
            backoffMs = minOf(backoffMs * 2, 8_000L)
        }
    }

    /** Machine state has no live event, so the preview polls it while it is on screen. */
    fun watchDesktopPreview(agentID: String) {
        val api = client ?: return
        if (desktopPreview?.agentID == agentID) return
        stopDesktopPreview()
        val version = desktopPreviewVersion
        desktopPreview = DesktopPreview(agentID)
        desktopPreviewPoll = scope.launch {
            while (isActive) {
                val running = try {
                    api.desktopRunning(agentID)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    desktopPreview?.running ?: false
                }
                if (version != desktopPreviewVersion) return@launch
                desktopPreview = desktopPreview?.copy(running = running)
                syncDesktopPreview()
                delay(DESKTOP_STATUS_MS)
            }
        }
    }

    fun stopDesktopPreview() {
        desktopPreviewVersion += 1
        desktopPreviewLink += 1
        desktopPreviewPoll?.cancel()
        desktopPreviewPoll = null
        desktopPreview = null
    }

    fun wakeDesktop() {
        desktopPreview = desktopPreview?.copy(asked = true)
        syncDesktopPreview()
    }

    /** Until asked, the link only watches: it neither boots the machine nor keeps it awake. */
    private fun syncDesktopPreview() {
        val preview = desktopPreview ?: return
        val api = client ?: return
        if (!preview.awake || botDesktop != null) {
            if (!preview.viewer.idle) {
                desktopPreviewLink += 1
                desktopPreview = preview.copy(viewer = DesktopLink())
            }
            return
        }
        if (!preview.viewer.idle) return
        val version = desktopPreviewLink
        fun finish(link: DesktopLink) {
            if (version == desktopPreviewLink) desktopPreview = desktopPreview?.copy(viewer = link)
        }
        finish(DesktopLink(connecting = true))
        scope.launch {
            try {
                finish(DesktopLink(api.desktopViewerURL(api.createDesktopViewer(preview.agentID, passive = !preview.asked))))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                finish(DesktopLink(error = friendlyError(e)))
            }
        }
    }

    private suspend fun streamChat(api: APIClient, id: String, version: Int) {
        var backoffMs = 500L
        while (scope.isActive) {
            try {
                api.chatEvents(id, limit = 5) { snap ->
                    if (selectionVersion != version || client !== api) return@chatEvents
                    applySnapshot(snap)
                    streamStatus = ""
                    errorText = ""
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (selectionVersion != version) return
                if (e is APIError && e.statusCode == 401) {
                    errorText = friendlyError(e)
                    streamStatus = "Disconnected"
                    return
                }
                streamStatus = "Reconnecting…"
            }
            delay(backoffMs)
            backoffMs = minOf(backoffMs * 2, 8_000L)
        }
    }

    /** Follows server-wide activity for notifications, reconnecting as the chat stream does. */
    fun followActivity() {
        activityJob?.cancel()
        val api = client ?: return
        val gen = generation
        activityJob = scope.launch {
            var backoffMs = 500L
            while (isActive && generation == gen) {
                try {
                    api.activityEvents { event ->
                        if (generation != gen) return@activityEvents
                        handleActivity(event)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    if (e is APIError && e.statusCode == 401) return@launch
                }
                delay(backoffMs)
                backoffMs = minOf(backoffMs * 2, 8_000L)
            }
        }
    }

    fun handleActivity(event: ActivityEvent) {
        if (event.type == "bot-status" && event.status != null) {
            updateBotStatus(event.agentId, event.status)
            return
        }
        if (event.type == "chat-preview" && event.lastMessage != null && pendingPreviews[event.agentId] == null) {
            val idx = agents.indexOfFirst { it.id == event.agentId }
            if (idx >= 0) {
                val updated = agents.toMutableList()
                updated[idx] = updated[idx].copy(lastMessage = event.lastMessage)
                agents = updated
            }
        }
        if (event.type == "reply") refreshAttentionReferences(event)
        val context = NotificationContext(appActive = appActive, route = route)
        notifier.handle(event, context)
    }

    private fun refreshAttentionReferences(event: ActivityEvent) {
        val api = client ?: return
        if (!appActive) return
        val chat = event.agentId
        if (route.attentionChat() != chat) return
        val version = selectionVersion
        val revision = botSnapshotRevision
        attentionRefresh?.cancel()
        attentionRefresh = scope.launch {
            try {
                val incoming = api.chat(chat, limit = 5)
                if (client === api && route.attentionChat() == chat && selectionVersion == version && botSnapshotRevision == revision) applySnapshot(incoming)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }

    fun loadOlder() {
        if (awaitingInitialSnapshot || loadingOlder || !hasMore || oldestEntryID.isEmpty()) return
        val id = selectedAgentID
        val before = oldestEntryID
        val version = selectionVersion
        loadingOlder = true
        request { api ->
            try {
                val page = api.chatHistory(id, before = before, limit = 100)
                return@request {
                    if (selectionVersion == version) {
                        loadingOlder = false
                        messages = reconcileDeletedFiles("bot/$id", mergeMessages(messages, page.messages ?: emptyList()))
                        hasMore = page.hasMore ?: false
                        oldestEntryID = page.oldestEntryId ?: ""
                    }
                }
            } catch (e: Throwable) {
                if (selectionVersion == version) loadingOlder = false
                throw e
            }
        }
    }

    fun sendMessage() {
        if (client == null || snapshot == null) return
        val content = draft.trim()
        val files = attachments
        if (content.isEmpty() && files.isEmpty()) return
        val id = selectedAgentID
        val reply = replyTo?.entryId ?: ""
        val failed = pendingMessages[id].orEmpty().firstOrNull { message ->
            val record = pendingSends[id]?.get(message.requestId)
            message.deliveryState == MessageDeliveryState.failed && record != null && composerHolds(record) &&
                (reply.isEmpty() || reply == record.replyTo)
        }
        if (failed != null) {
            redeliver(failed, restoreDraft = true)
            return
        }
        val requestID = newRequestID()
        val optimistic = Message(
            id = "local:$requestID",
            role = "user",
            content = JsonPrimitive(content),
            replyTo = reply.nilIfEmpty,
            replyPreview = replyTo?.text?.nilIfEmpty,
            timestamp = System.currentTimeMillis(),
            attachments = files.map {
                AttachmentInfo(
                    name = it.name,
                    mimeType = it.mimeType,
                    size = it.data.size,
                    kind = if (it.isImage) "image" else "file",
                )
            },
            requestId = requestID,
            deliveryState = MessageDeliveryState.sending,
        )
        clearComposer()
        pendingMessages.getOrPut(id) { mutableListOf() }.add(optimistic)
        val record = PendingSend(content = content, replyTo = reply, attachments = files)
        pendingSends.getOrPut(id) { mutableMapOf() }[requestID] = record
        val previewText = content.nilIfEmpty ?: files.firstOrNull()?.let { "Attachment: ${it.name}" } ?: ""
        pendingPreviews[id] = PendingPreview(requestID = requestID, text = previewText)
        val agentIndex = agents.indexOfFirst { it.id == id }
        if (agentIndex >= 0) {
            val updated = agents.toMutableList()
            updated[agentIndex] = updated[agentIndex].copy(lastMessage = previewText)
            agents = updated
        }
        messages = messages + optimistic
        deliverMessage(id, requestID, record, restoreDraft = true)
    }

    /** Re-sends a failed optimistic row with its original idempotency key and attachments. */
    fun retryMessage(message: Message) = redeliver(message, restoreDraft = false)

    private fun redeliver(message: Message, restoreDraft: Boolean) {
        val requestID = message.requestId ?: return
        if (client == null || message.deliveryState != MessageDeliveryState.failed) return
        val id = selectedAgentID
        val record = pendingSends[id]?.get(requestID) ?: return
        if (!markMessage(id, requestID, MessageDeliveryState.sending)) return
        if (composerHolds(record)) clearComposer()
        deliverMessage(id, requestID, record, restoreDraft)
    }

    private fun composerHolds(record: PendingSend) =
        draft.trim() == record.content && attachments.map { it.id } == record.attachments.map { it.id }

    private fun clearComposer() {
        draft = ""
        attachments = emptyList()
        replyTo = null
    }

    /** Sets a row's state wherever it is shown; false once a snapshot has already confirmed it. */
    private fun markMessage(id: String, requestID: String, state: MessageDeliveryState): Boolean {
        val list = pendingMessages[id] ?: return false
        val index = list.indexOfFirst { it.requestId == requestID }
        if (index < 0) return false
        list[index] = list[index].copy(deliveryState = state)
        if (selectedAgentID == id) {
            messages = messages.map { if (it.requestId == requestID) it.copy(deliveryState = state) else it }
        }
        return true
    }

    private fun deliverMessage(id: String, requestID: String, record: PendingSend, restoreDraft: Boolean) {
        val api = client ?: return
        val gen = generation
        scope.launch {
            try {
                fun checkCurrent() {
                    if (generation != gen || pendingSends[id]?.get(requestID) !== record) {
                        throw CancellationException("Send no longer belongs to this connection or chat")
                    }
                }
                checkCurrent()
                val files = record.attachments.map { attachment ->
                    currentCoroutineContext().ensureActive()
                    checkCurrent()
                    record.uploadedFiles[attachment.id] ?: api.uploadFile(id, attachment).also { fileID ->
                        currentCoroutineContext().ensureActive()
                        checkCurrent()
                        record.uploadedFiles[attachment.id] = fileID
                    }
                }
                checkCurrent()
                api.sendChatMessage(
                    agentID = id,
                    content = record.content,
                    requestID = requestID,
                    replyTo = record.replyTo,
                    files = files,
                )
                if (generation != gen) return@launch
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (generation != gen || !markMessage(id, requestID, MessageDeliveryState.failed)) return@launch
                discardRejectedFiles(record, e)
                if (selectedAgentID == id) errorText = "Message was not confirmed: ${friendlyError(e)}"
                if (restoreDraft) restoreComposer(id, record)
            }
            if (pendingPreviews[id]?.requestID == requestID) pendingPreviews.remove(id)
        }
    }

    private fun discardRejectedFiles(record: PendingSend, error: Throwable) {
        if (error !is APIError || error.statusCode != 400) return
        val message = friendlyError(error)
        if (message == "File not found in this library" || message.endsWith(" was deleted from the library")) {
            record.uploadedFiles.clear()
        }
    }

    /** Text the owner wrote since sending is never overwritten; the failed row still holds the message. */
    private fun restoreComposer(id: String, record: PendingSend) {
        if (selectedAgentID == id) {
            if (draft.isEmpty() && attachments.isEmpty()) {
                draft = record.content
                attachments = record.attachments
            }
            return
        }
        val parked = parkedComposers[id] ?: ChatComposer()
        if (parked.draft.isEmpty() && parked.attachments.isEmpty()) {
            parkedComposers[id] = parked.copy(draft = record.content, attachments = record.attachments)
            saveDraft(botDraft(id), record.content)
        }
    }

    fun addAttachment(attachment: PendingAttachment) {
        if (attachments.size >= AttachmentLimits.COUNT) {
            errorText = "A message can carry up to ${AttachmentLimits.COUNT} files."
            return
        }
        attachments = attachments + attachment
    }

    fun removeAttachment(id: UUID) {
        attachments = attachments.filterNot { it.id == id }
    }

    private fun reconcileDeletedFiles(chat: String, transcript: List<Message>): List<Message> {
        for (message in transcript) {
            for (file in message.attachments.orEmpty()) {
                if (file.deleted && file.id.isNotEmpty()) deletedFileKeys.add("$generation/$chat/${file.id}")
            }
        }
        if (deletedFileKeys.isEmpty()) return transcript
        attachmentBytes = attachmentBytes.filterKeys { it !in deletedFileKeys }
        return transcript.map { message ->
            val files = message.attachments ?: return@map message
            if (files.none { !it.deleted && "$generation/$chat/${it.id}" in deletedFileKeys }) return@map message
            message.copy(attachments = files.map { file ->
                if ("$generation/$chat/${file.id}" in deletedFileKeys) AttachmentInfo(id = file.id, deleted = true) else file
            })
        }
    }

    fun attachmentImageBytes(message: Message, index: Int): ByteArray? {
        val entryID = message.entryId
        if (!entryID.isNullOrEmpty()) {
            val file = message.attachments?.getOrNull(index)
            if (file?.deleted == true) return null
            val key = file?.id?.nilIfEmpty?.let { "$generation/bot/$selectedAgentID/$it" } ?: "$entryID/$index"
            return attachmentBytes[key]
        }
        val requestID = message.requestId ?: return null
        val files = pendingSends[selectedAgentID]?.get(requestID)?.attachments ?: return null
        if (index !in files.indices || !files[index].isImage) return null
        return files[index].data
    }

    suspend fun loadAttachmentImage(entryID: String, index: Int) {
        val currentClient = client ?: return
        if (entryID.startsWith("local:")) return
        val agent = selectedAgentID
        val gen = generation
        val message = messages.firstOrNull { it.entryId == entryID }
        val file = message?.attachments?.getOrNull(index)
        if (file?.deleted == true) return
        val fileID = file?.id?.nilIfEmpty
        val key = fileID?.let { "$gen/bot/$agent/$it" } ?: "$entryID/$index"
        if (attachmentBytes.containsKey(key)) return
        try {
            val bytes = if (fileID != null) currentClient.file(agent, fileID)
                else currentClient.attachment(agent, entryID = entryID, index = index)
            val latest = messages.firstOrNull { it.entryId == entryID }?.attachments?.getOrNull(index)
            val stillVisible = selectedAgentID == agent &&
                (fileID == null || latest?.let { it.id == fileID && !it.deleted } == true)
            if (bytes.isNotEmpty() && generation == gen && stillVisible) {
                attachmentBytes = attachmentBytes + (key to bytes)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    fun resetPendingMessages() {
        pendingMessages.clear()
        pendingSends.clear()
        pendingPreviews.clear()
        messages = emptyList()
        parkedComposers.clear()
        clearComposer()
    }

    fun abortChat() {
        val id = selectedAgentID
        optimisticMutation(
            key = "abort:$id",
            update = { showNotice("Stopping…") },
            rollback = {},
            onBusy = {},
            work = { api ->
                api.abortChat(id)
                null
            },
        )
    }

    // MARK: Agent profile

    fun createAgent() {
        val draft = AgentDraft(
            isNew = true,
            agentID = "",
            avatar = placeholderAvatar(newRequestID()),
            provider = firstConfiguredProvider(),
            toolsDelegate = true,
            otherTools = setOf("web"),
        )
        agentDraft = draft
        loadEditorData(draft.provider)
    }

    fun openEditor(agentID: String? = null) {
        val targetId = agentID ?: selectedAgentID
        val agent = agents.firstOrNull { it.id == targetId } ?: return
        val tools = agent.tools ?: emptyList()
        val draft = AgentDraft(
            isNew = false,
            agentID = agent.id,
            profileRevision = agent.profileRevision,
            memory = agent.memory,
            name = agent.name,
            description = agent.description ?: "",
            instructions = agent.instructions ?: "",
            model = agent.model ?: "",
            provider = agent.provider ?: "",
            enabled = agent.enabled,
            avatar = agent.avatar,
            thinking = agent.inference?.thinkingLevel ?: "off",
            temperature = agent.inference?.temperature?.toString() ?: "",
            maxOutput = agent.inference?.maxOutputTokens?.toString() ?: "",
            toolsMemory = tools.contains("memory"),
            toolsDelegate = tools.contains("delegate"),
            skills = agent.skills ?: emptyList(),
            sharedSkills = (agent.sharedSkills ?: emptyList()).toSet(),
            mcpServers = (agent.mcpServers ?: emptyList()).toSet(),
            otherTools = tools.toSet() - DRAFT_TOOLS,
            webSearchProvider = agent.webSearchProvider,
            desktopProvider = agent.desktopModel?.provider.orEmpty(),
            desktopModel = agent.desktopModel?.model.orEmpty(),
            initialTools = tools.toSet(),
        )
        agentDraft = draft
        loadEditorData(draft.provider)
    }

    private fun firstConfiguredProvider() = providers.firstOrNull { it.configured }?.provider.orEmpty()

    private fun loadEditorData(provider: String) {
        models = emptyList()
        desktopModels = emptyList()
        loadEditorLists()
        loadProviders()
        loadCapabilities()
        loadModels(provider)
        agentDraft?.desktopProvider?.nilIfEmpty?.let(::loadDesktopModels)
    }

    private fun loadEditorLists() {
        request { api ->
            val loadedServers = api.mcpServers()
            return@request { mcpServers = loadedServers }
        }
    }

    fun loadProviders() {
        request { api ->
            val loaded = api.providerAccounts()
            return@request {
                providers = loaded.map { it.domain() }
                val chosen = firstConfiguredProvider()
                if (agentDraft?.provider?.isEmpty() == true && chosen.isNotEmpty()) {
                    agentDraft = agentDraft?.copy(provider = chosen)
                    loadModels(chosen)
                }
            }
        }
    }

    fun loadModels(providerName: String) {
        if (providerName.isEmpty()) return
        request { api ->
            val loaded = api.models(provider = providerName)
            return@request {
                if (agentDraft?.provider == providerName) {
                    models = loaded
                    if (agentDraft?.model?.isEmpty() == true && loaded.isNotEmpty()) {
                        agentDraft = agentDraft?.copy(model = loaded.first().id)
                    }
                }
            }
        }
    }

    fun changeEditorProvider(newProvider: String) {
        agentDraft = agentDraft?.copy(provider = newProvider, model = "")
        models = emptyList()
        loadModels(newProvider)
    }

    private fun loadDesktopModels(provider: String) {
        confirmed(
            start = {},
            work = { api -> api.models(provider = provider) },
            finish = { result ->
                result.onSuccess { if (agentDraft?.desktopProvider == provider) desktopModels = it }
            },
        )
    }

    fun changeEditorDesktopProvider(provider: String) {
        agentDraft = agentDraft?.copy(desktopProvider = provider, desktopModel = "")
        desktopModels = emptyList()
        if (provider.isNotEmpty()) loadDesktopModels(provider)
    }

    private var reasoningPreviewState by mutableStateOf<Pair<APIClient, Pair<List<String>, ReasoningPreview>>?>(null)

    private fun reasoningKey(draft: AgentDraft) = listOf(draft.id.toString(), draft.botRequestID.orEmpty(), draft.provider, draft.model.trim(), draft.thinking)

    val editorReasoning: ReasoningPreview?
        get() = agentDraft?.let { draft -> reasoningPreviewState?.takeIf { it.first === client && it.second.first == reasoningKey(draft) }?.second?.second }

    val editorLevel: String
        get() = editorReasoning?.effectiveLevel ?: agentDraft?.thinking.orEmpty()

    suspend fun refreshEditorReasoning(api: APIClient, draft: AgentDraft) {
        val key = reasoningKey(draft)
        val result = api.previewReasoning(draft.provider, draft.model.trim(), draft.thinking)
        currentCoroutineContext().ensureActive()
        if (client === api && agentDraft?.let(::reasoningKey) == key) reasoningPreviewState = api to (key to result)
    }

    val modelHint: String
        get() {
            if (providers.none { it.configured }) return "No provider is set up yet. Add one in the web app."
            val p = providers.firstOrNull { it.provider == agentDraft?.provider }
            if (p != null && !p.configured) {
                return "Add an API key for this provider in the web app to load its models."
            }
            return if (models.isEmpty()) "Type a model ID." else "${models.size} models available."
        }

    fun saveAgentEditor() {
        val draft = agentDraft ?: return
        val name = draft.name.trim()
        if (name.isEmpty()) {
            errorText = "Give your agent a name."
            return
        }
        val chosenModel = draft.model.trim()
        if (draft.provider.isEmpty() || chosenModel.isEmpty()) {
            errorText = "Choose a provider and model."
            return
        }
        val tools = mutableListOf<String>()
        if (draft.toolsMemory) tools.add("memory")
        if (draft.toolsDelegate) tools.add("delegate")
        tools.addAll(draft.otherTools)
        if (draft.skills.any { it.name.trim().isEmpty() || it.instructions.trim().isEmpty() }) {
            errorText = "Each skill needs a name and instructions."
            return
        }
        var temperatureVal: Double? = null
        if (draft.temperature.isNotEmpty()) {
            val v = draft.temperature.toDoubleOrNull()
            if (v == null || v !in 0.0..2.0) {
                errorText = "Temperature must be between 0 and 2."
                return
            }
            temperatureVal = v
        }
        var maxOutputVal: Int? = null
        if (draft.maxOutput.isNotEmpty()) {
            val v = draft.maxOutput.toIntOrNull()
            if (v == null || v !in 1..1_000_000) {
                errorText = "Output limit must be between 1 and 1,000,000 tokens."
                return
            }
            maxOutputVal = v
        }
        val inference = Inference(
            thinkingLevel = editorLevel,
            temperature = temperatureVal,
            maxOutputTokens = maxOutputVal,
        )
        val servers = draft.mcpServers.sorted()
        val shared = draft.sharedSkills.filter { id ->
            sharedSkills.any { it.id == id && !it.isDefault }
        }.sorted()

        val input = Agent(
            memory = draft.memory,
            profileRevision = draft.profileRevision,
            name = name,
            description = draft.description.nilIfEmpty,
            instructions = draft.instructions.nilIfEmpty,
            avatar = draft.avatar,
            enabled = draft.enabled,
            provider = draft.provider,
            model = chosenModel,
            tools = tools,
            skills = draft.skills,
            sharedSkills = shared,
            mcpServers = servers,
            inference = inference,
            webSearchProvider = draft.webSearchProvider,
            desktopModel = draft.chosenDesktopModel,
        )
        draft.botRequestID?.let { requestID ->
            errorText = ""
            approveEditedBotRequest(requestID, draft, input.copy(sharedSkills = draft.sharedSkills.sorted()))
            return
        }
        val isNew = draft.isNew
        val id = if (isNew) "pending:${newRequestID()}" else draft.agentID
        val old = agents.firstOrNull { it.id == id }
        // The editor only shows skills, and the server treats a submitted list as a full replacement.
        val provisional = input.copy(
            id = id,
            lastMessage = old?.lastMessage,
            status = old?.status,
            skills = old?.skills ?: input.skills,
            sharedSkills = old?.sharedSkills ?: input.sharedSkills,
            // The server derives these and ignores what clients send.
            delegates = old?.delegates,
            sharedMemory = old?.sharedMemory,
        )
        val originalRoute = route

        optimisticMutation(
            key = "agent:$id",
            update = {
                val idx = agents.indexOfFirst { it.id == id }
                agents = if (idx >= 0) {
                    agents.toMutableList().also { it[idx] = provisional }
                } else {
                    agents + provisional
                }
                agentDraft = null
            },
            rollback = {
                val idx = agents.indexOfFirst { it.id == id }
                agents = if (old != null && idx >= 0) {
                    agents.toMutableList().also { it[idx] = it[idx].undoingEdit(provisional, old) }
                } else {
                    agents.filterNot { it.id == id }
                }
                if (agentDraft == null && route == originalRoute) {
                    agentDraft = draft
                }
            },
            work = { api ->
                val saved: Agent = if (isNew) {
                    api.createAgent(input)
                } else {
                    val patch = mapOf<String, JsonElement>(
                        "expectedProfileRevision" to JsonPrimitive(draft.profileRevision),
                        "memory" to JsonPrimitive(draft.memory),
                        "name" to JsonPrimitive(name),
                        "description" to JsonPrimitive(draft.description),
                        "instructions" to JsonPrimitive(draft.instructions),
                        "provider" to JsonPrimitive(draft.provider),
                        "model" to JsonPrimitive(chosenModel),
                        "avatar" to CrumbleJson.encodeToJsonElement(draft.avatar ?: placeholderAvatar(id)),
                        "tools" to JsonArray(tools.map { JsonPrimitive(it) }),
                        "mcpServers" to JsonArray(servers.map { JsonPrimitive(it) }),
                        "inference" to CrumbleJson.encodeToJsonElement(Inference.serializer(), inference),
                        "webSearchProvider" to JsonPrimitive(input.webSearchProvider),
                        // Null clears it; an absent key would keep the old model.
                        "desktopModel" to CrumblePatchJson.encodeToJsonElement(input.desktopModel),
                    )
                    api.updateAgent(id, patch = patch)
                }
                return@optimisticMutation {
                    val idx = agents.indexOfFirst { it.id == id }
                    if (idx >= 0) {
                        val lastMsg = agents[idx].lastMessage
                        agents = upserted(agents, id, saved.copy(lastMessage = saved.lastMessage ?: lastMsg, status = agents[idx].status ?: saved.status)) { it.id }
                    }
                    if (isNew && route == originalRoute && agentDraft == null) {
                        selectAgent(saved.id)
                    }
                }
            },
        )
    }

    fun duplicateSelected() {
        val id = agentDraft?.agentID ?: selectedAgentID
        val orig = agents.firstOrNull { it.id == id } ?: return
        if (id.startsWith("pending:")) return
        val temporaryID = "pending:${newRequestID()}"
        val copy = orig.copy(id = temporaryID, name = "${orig.name} copy", lastMessage = null, status = null)
        val originalRoute = route
        val originalDraft = agentDraft
        optimisticMutation(
            key = "agent:$temporaryID",
            update = {
                agents = agents + copy
                agentDraft = null
            },
            rollback = {
                agents = agents.filterNot { it.id == temporaryID }
                if (agentDraft == null && route == originalRoute) {
                    agentDraft = originalDraft
                }
            },
            work = { api ->
                val created = api.duplicateAgent(id)
                return@optimisticMutation {
                    val idx = agents.indexOfFirst { it.id == temporaryID }
                    if (idx >= 0) {
                        agents = upserted(agents, temporaryID, created) { it.id }
                    }
                    if (route == originalRoute && agentDraft == null) {
                        selectAgent(created.id)
                        openEditor()
                    }
                }
            },
        )
    }

    fun deleteSelected() {
        val id = agentDraft?.agentID ?: selectedAgentID
        if (id.startsWith("pending:")) return
        val index = agents.indexOfFirst { it.id == id }
        if (index < 0) return
        val removed = agents[index]
        val memories = agentMemories[id]
        val wasSelected = selectedAgentID == id
        val originalDraft = agentDraft
        val originalRoute = route
        var routeAfterDeletion = route
        optimisticMutation(
            key = "agent:$id",
            update = {
                agents = agents.filterNot { it.id == id }
                agentMemories = agentMemories - id
                agentDraft = null
                if (wasSelected) {
                    cancelStream()
                    selectionVersion += 1
                    switchComposer("")
                    selectedAgentID = ""
                    snapshot = null
                    messages = emptyList()
                    if (route is Route.AgentChat) {
                        val next = agents.firstOrNull()
                        if (next != null) selectAgent(next.id) else route = null
                    }
                }
                routeAfterDeletion = route
            },
            rollback = {
                val list = agents.toMutableList()
                list.add(minOf(index, list.size), removed)
                agents = list
                if (memories != null) {
                    agentMemories = agentMemories + (id to memories)
                }
                if (wasSelected && route == routeAfterDeletion) {
                    selectAgent(id)
                }
                if (agentDraft == null && route == originalRoute) {
                    agentDraft = originalDraft
                }
            },
            work = { api ->
                api.deleteAgent(id)
                return@optimisticMutation {
                    forgetCachedChat(id)
                    parkedComposers.remove(id)
                    saveDraft(botDraft(id), "")
                }
            },
        )
    }

    // MARK: Workspace panels

    private fun openHome() {
        leaveRoute()
        route = null
    }

    private fun leaveRoute() {
        if (route == Route.General) closeSettings()
        clearSecretDrafts()
        memoryDraft = null
        skillDraft = null
    }

    fun openPanel(panel: Route) {
        leaveRoute()
        if (panel == Route.Activity && route != panel) activityFeed = ActivityFeedState()
        route = panel
        when (panel) {
            Route.Memory -> loadMemories()
            Route.Skills -> loadSkills()
            Route.Tasks -> {
                loadSchedules()
                loadCapabilities()
                loadEventSources()
            }
            Route.Activity -> loadActivity()
            Route.Avatars -> loadAgentsForPanel()
            Route.Settings, Route.General, Route.Account, Route.NewChat -> Unit
            is Route.AgentChat -> Unit
        }
    }

    private suspend fun <T> attempt(work: suspend () -> T): Result<T> = try {
        Result.success(work())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }

    private fun loadSchedules() {
        val revision = mutationRevision
        request { api ->
            val items = try {
                api.schedules()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                schedulesError = friendlyError(e)
                throw e
            }
            return@request {
                if (settledSince(revision, SCHEDULE_RECORD)) {
                    loadSchedules()
                } else {
                    applySchedules(items)
                }
            }
        }
    }

    private fun applySchedules(items: List<Schedule>) {
        schedules = withLocalChanges(items, schedules, SCHEDULE_RECORD, Schedule::id)
        schedulesLoaded = true
        schedulesError = ""
        if (taskTab == TaskTab.Runs) loadTaskRuns()
    }

    suspend fun followTaskSchedules(api: APIClient) {
        val gen = generation
        while (currentCoroutineContext().isActive) {
            delay(60_000)
            if (!appActive) continue
            if (client !== api || generation != gen || route != Route.Tasks || taskTab != TaskTab.Tasks) return
            val revision = mutationRevision
            try {
                val items = api.schedules()
                currentCoroutineContext().ensureActive()
                if (client !== api || generation != gen || route != Route.Tasks || taskTab != TaskTab.Tasks) return
                if (!settledSince(revision, SCHEDULE_RECORD)) applySchedules(items)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                if (client !== api || generation != gen || route != Route.Tasks || taskTab != TaskTab.Tasks) return
                schedulesError = friendlyError(e)
            }
        }
    }

    fun filterActivity(kind: String? = activityFeed.kind, botID: String? = activityFeed.botID) {
        if (kind == activityFeed.kind && botID == activityFeed.botID) return
        activityFeed = ActivityFeedState(kind = kind, botID = botID)
        loadActivity()
    }

    private fun loadActivity(keepOlder: Boolean = false) {
        val api = client
        if (api == null) {
            errorText = "Connect to your server in Settings."
            return
        }
        activityLoadVersion += 1
        val version = activityLoadVersion
        val gen = generation
        val asked = activityFeed
        activityFeed = asked.copy(loading = true, loadingOlder = false, error = "", olderError = "")
        fun current() = version == activityLoadVersion && generation == gen
        scope.launch {
            try {
                val page = api.activityFeed(asked.kind, asked.botID, limit = ACTIVITY_PAGE_SIZE)
                if (current()) activityFeed = activityFeed.withFirstPage(page, keepOlder)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (current()) activityFeed = activityFeed.copy(loading = false, error = friendlyError(e))
            }
        }
    }

    /** Fetches the next page; a failure keeps what is loaded and lets the owner try again. */
    fun loadOlderActivity() {
        val api = client ?: return
        val feed = activityFeed
        val cursor = feed.nextCursor ?: return
        if (feed.loading || feed.loadingOlder) return
        activityLoadVersion += 1
        val version = activityLoadVersion
        val gen = generation
        activityFeed = feed.copy(loadingOlder = true, olderError = "")
        fun current() = version == activityLoadVersion && generation == gen
        scope.launch {
            try {
                val page = api.activityFeed(feed.kind, feed.botID, cursor, ACTIVITY_PAGE_SIZE)
                if (current()) activityFeed = activityFeed.withOlderPage(page)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (current()) activityFeed = activityFeed.copy(loadingOlder = false, olderError = friendlyError(e))
            }
        }
    }

    private fun loadMemories() {
        val version = ++memoryLoadVersion
        val revision = mutationRevision
        request { api ->
            val bots = api.agents()
            val profiles = bots.map { bot -> bot.id to attempt { api.agent(bot.id) } }
            return@request {
                if (version == memoryLoadVersion && settledSince(revision, BOT_RECORD, MEMORY_RECORD)) {
                    loadMemories()
                } else if (version == memoryLoadVersion) {
                    val loaded = profiles.toMap()
                    applyBots(bots.map { loaded[it.id]?.getOrNull() ?: it })
                    sharedMemories = emptyList()
                    agentMemories = bots.associate { bot ->
                        val note = loaded[bot.id]?.getOrNull()?.let {
                            listOf(Memory(id = bot.id, content = it.memory, agentId = bot.id))
                        } ?: agentMemories[bot.id].orEmpty()
                        bot.id to withLocalChanges(note, agentMemories[bot.id].orEmpty(), MEMORY_RECORD, Memory::id)
                    }
                    memoryErrors = profiles.mapNotNull { (id, result) ->
                        result.exceptionOrNull()?.let { id to friendlyError(it) }
                    }.toMap()
                }
            }
        }
    }

    private fun loadSkills() {
        val mutationVersion = mutationRevision
        request { api ->
            coroutineScope {
                val skillsDeferred = async { api.sharedSkills() }
                val loadedBots = api.agents()
                val personal = loadedBots.map { bot -> async { bot.id to attempt { api.botSkills(bot.id) } } }.awaitAll()
                val loadedSkills = skillsDeferred.await()
                return@coroutineScope {
                    if (settledSince(mutationVersion, BOT_RECORD, SKILL_RECORD, BOT_SKILL_RECORD)) {
                        loadSkills()
                    } else {
                        applyBots(loadedBots)
                        sharedSkills = withLocalChanges(loadedSkills, sharedSkills, SKILL_RECORD, SharedSkill::id)
                        agentSkills = personal.mapNotNull { (id, result) ->
                            val local = agentSkills[id]
                            val merged = result.getOrNull()?.let { withLocalChanges(it, local.orEmpty(), BOT_SKILL_RECORD, SkillPackage::id) }
                            (merged ?: local)?.let { id to it }
                        }.toMap()
                        agentSkillErrors = personal
                            .mapNotNull { (id, result) -> result.exceptionOrNull()?.let { id to friendlyError(it) } }
                            .toMap()
                    }
                }
            }
        }
    }

    /** Refetches what the current page shows, keeping open forms. */
    private fun reloadPage() {
        when (route) {
            Route.Memory -> loadMemories()
            Route.Skills -> loadSkills()
            Route.Activity -> loadActivity(keepOlder = true)
            else -> Unit
        }
    }

    /** For work another system decides: `finish` gets the answer, and nothing reads as done before it. */
    private fun <T> confirmed(start: () -> Unit, work: suspend (APIClient) -> T, finish: (Result<T>) -> Unit) {
        val api = client
        if (api == null) {
            errorText = "Connect to your server in Settings."
            return
        }
        val gen = generation
        start()
        scope.launch {
            val result = attempt { work(api) }
            if (generation == gen) finish(result)
        }
    }

    /** Carries the entry's owner into the form so edits never depend on the active chat. */
    fun openMemoryForm(id: String, agentID: String? = null) {
        val bot = agents.firstOrNull { it.id == agentID } ?: return
        memoryDraft = MemoryDraft(memoryID = bot.id, content = bot.memory, agentID = bot.id, profileRevision = bot.profileRevision)
    }

    fun saveMemory() {
        val form = memoryDraft ?: return
        val id = form.agentID ?: return
        val old = agents.firstOrNull { it.id == id } ?: return
        optimisticMutation(
            key = "agent:$id",
            touches = setOf("$MEMORY_RECORD$id"),
            update = {
                memoryDraft = null
                agents = agents.map { if (it.id == id) it.copy(memory = form.content) else it }
                setMemories(id, listOf(Memory(id = id, content = form.content, agentId = id)))
            },
            rollback = {
                agents = agents.map { if (it.id == id) it.copy(memory = old.memory) else it }
                setMemories(id, listOf(Memory(id = id, content = old.memory, agentId = id)))
                if (memoryDraft == null) memoryDraft = form
            },
            work = { api ->
                val saved = api.updateAgent(id, mapOf(
                    "memory" to JsonPrimitive(form.content),
                    "expectedProfileRevision" to JsonPrimitive(form.profileRevision),
                ))
                return@optimisticMutation {
                    agents = agents.map { if (it.id == id) it.copy(memory = saved.memory, profileRevision = saved.profileRevision) else it }
                    setMemories(id, listOf(Memory(id = id, content = saved.memory, agentId = id)))
                }
            },
        )
    }

    private fun memoriesOf(owner: String?) = if (owner == null) sharedMemories else agentMemories[owner].orEmpty()

    private fun setMemories(owner: String?, items: List<Memory>) {
        if (owner == null) sharedMemories = items else agentMemories = agentMemories + (owner to items)
    }

    fun toggleSchedule(id: String) {
        val old = schedules.firstOrNull { it.id == id } ?: return
        fun replace(schedule: Schedule) {
            schedules = schedules.map { if (it.id == id) schedule else it }
        }
        val enabled = !old.enabled
        optimisticMutation(
            key = "schedule:$id",
            update = { replace(old.copy(enabled = enabled, timing = if (enabled) old.description else "Paused · ${old.description}", nextRunLabel = if (enabled) "Saving…" else "—")) },
            rollback = { replace(old) },
            work = { api ->
                val saved = api.updateSchedule(id, enabled = enabled)
                return@optimisticMutation { replace(saved) }
            },
        )
    }

    fun schedulePending(id: String): Boolean = id.startsWith("pending-") || pendingMutations.contains("schedule:$id")

    fun selectTaskTab(tab: TaskTab) {
        taskTab = tab
        when (tab) {
            TaskTab.Tasks -> Unit
            TaskTab.Runs -> loadTaskRuns()
            TaskTab.EventSources -> loadEventSources()
        }
    }

    private fun loadCapabilities() {
        confirmed(
            start = {},
            work = { api -> api.capabilities() },
            finish = { result -> result.onSuccess { capabilities = it } },
        )
    }

    private fun loadTaskRuns() {
        taskRunsVersion += 1
        val version = taskRunsVersion
        val scripts = schedules.filter { it.kind == "script" && !it.id.startsWith("pending-") }
        confirmed(
            start = { taskRunsLoading = true },
            work = { api ->
                coroutineScope {
                    val history = async { attempt { api.executions() } }
                    val runs = scripts.map { script -> async { script.id to attempt { api.scriptRuns(script.id) } } }.awaitAll()
                    history.await() to runs
                }
            },
            finish = { result ->
                if (version == taskRunsVersion) {
                    taskRunsLoading = false
                    result
                        .onSuccess { (history, runs) ->
                            history.onSuccess { executions = it }
                            scriptRuns = runs.mapNotNull { (id, loaded) ->
                                (loaded.getOrNull() ?: scriptRuns[id])?.let { id to it }
                            }.toMap()
                            taskRunsError = history.exceptionOrNull()?.let { friendlyError(it) }
                                ?: if (runs.any { it.second.isFailure }) "Some script runs could not be loaded." else ""
                        }
                        .onFailure { taskRunsError = friendlyError(it) }
                }
            },
        )
    }

    private fun loadEventSources() {
        eventSourcesVersion += 1
        val version = eventSourcesVersion
        confirmed(
            start = {},
            work = { api -> api.eventSources() },
            finish = { result ->
                if (version == eventSourcesVersion) {
                    result
                        .onSuccess {
                            eventSources = it
                            eventSourcesLoaded = true
                            eventSourcesError = ""
                        }
                        .onFailure { eventSourcesError = friendlyError(it) }
                }
            },
        )
    }

    fun openEventSourceForm() {
        eventSourceDraft = EventSourceDraft()
    }

    /** The relay decides, and its address is shown once, so a pending sheet can't be dismissed. */
    fun closeEventSourceForm() {
        if (eventSourceDraft?.saving != true) eventSourceDraft = null
    }

    /** The relay creates the source, so it joins the list only once the server confirms. */
    fun saveEventSource() {
        val form = eventSourceDraft ?: return
        val name = form.name.trim()
        if (name.isEmpty() || form.saving) return
        confirmed(
            start = { eventSourceDraft = form.copy(saving = true, error = "") },
            work = { api -> api.createEventSource(name) },
            finish = { result ->
                result
                    .onSuccess { created ->
                        eventSourceDraft = eventSourceDraft?.copy(saving = false, created = created)
                        eventSources = eventSources.filterNot { it.id == created.id } +
                            EventSource(created.id, created.name, created.createdAt, created.usedBy)
                        loadEventSources()
                    }
                    .onFailure { eventSourceDraft = eventSourceDraft?.copy(saving = false, error = friendlyError(it)) }
            },
        )
    }

    /** The relay removes the address, so the row stays pending until the server confirms. */
    fun deleteEventSource(id: String) {
        if (deletingEventSources.contains(id)) return
        confirmed(
            start = {
                deletingEventSources = deletingEventSources + id
                eventSourceErrors = eventSourceErrors - id
            },
            work = { api -> api.deleteEventSource(id) },
            finish = { result ->
                deletingEventSources = deletingEventSources - id
                result
                    .onSuccess {
                        eventSources = eventSources.filterNot { it.id == id }
                        loadEventSources()
                    }
                    .onFailure { eventSourceErrors = eventSourceErrors + (id to friendlyError(it)) }
            },
        )
    }

    fun runSchedule(id: String) {
        val routeAtStart = route
        val owner = schedules.firstOrNull { it.id == id }?.agentId
        showNotice("Starting task…")
        optimisticMutation(
            key = "schedule-run:$id",
            onBusy = {},
            update = {},
            rollback = { showNotice("Task could not be started") },
            work = { api ->
                val execution = api.runSchedule(id)
                return@optimisticMutation {
                    showNotice("Task started")
                    // A script run's admission names only the run, not the bot.
                    val agent = execution.agentId ?: owner
                    if (route == routeAtStart && routeAtStart == Route.Tasks && !agent.isNullOrEmpty()) {
                        selectAgent(agent)
                    }
                }
            },
        )
    }

    fun deleteSchedule(id: String) {
        val index = schedules.indexOfFirst { it.id == id }
        if (index < 0) return
        val old = schedules[index]
        optimisticMutation(
            key = "schedule:$id",
            update = { schedules = schedules.filterNot { it.id == id } },
            rollback = {
                val list = schedules.toMutableList()
                list.add(minOf(index, list.size), old)
                schedules = list
            },
            work = { api ->
                api.deleteSchedule(id)
                null
            },
        )
    }

    /** Servers a bot may use: the shared ones and its own. */
    fun usableServers(forAgentID: String): List<MCPServer> =
        mcpServers.filter { it.agentId == null || it.agentId == forAgentID }

    private fun setAgentSkills(agentID: String, skills: List<SkillPackage>) {
        agentSkills = agentSkills + (agentID to skills)
    }

    fun deleteAgentSkill(agentID: String, skillID: String) {
        val original = agentSkills[agentID].orEmpty()
        if (original.none { it.id == skillID }) return
        optimisticMutation(
            key = "agent-skill:$skillID",
            touches = setOf("$BOT_RECORD$agentID"),
            update = { setAgentSkills(agentID, agentSkills[agentID].orEmpty().filterNot { it.id == skillID }) },
            rollback = { setAgentSkills(agentID, recordRestored(agentSkills[agentID].orEmpty(), original, skillID) { it.id }) },
            work = { api ->
                api.deleteBotSkill(agentID, skillID)
                null
            },
        )
    }

    fun toggleSkillPin(agentID: String, skillID: String) {
        val original = agentSkills[agentID].orEmpty()
        val skill = original.firstOrNull { it.id == skillID } ?: return
        val pinned = !skill.pinned
        optimisticMutation(
            key = "agent-skill:$skillID",
            touches = setOf("$BOT_RECORD$agentID"),
            update = { setAgentSkills(agentID, upserted(agentSkills[agentID].orEmpty(), skillID, skill.copy(pinned = pinned)) { it.id }) },
            rollback = { setAgentSkills(agentID, recordRestored(agentSkills[agentID].orEmpty(), original, skillID) { it.id }) },
            work = { api ->
                val saved = api.pinBotSkill(agentID, skillID, pinned)
                return@optimisticMutation {
                    setAgentSkills(agentID, upserted(agentSkills[agentID].orEmpty(), skillID, saved) { it.id })
                }
            },
        )
    }

    // MARK: Change history

    fun openChanges() {
        showingChanges = true
        loadChanges(before = null)
    }

    fun closeChanges() {
        changesVersion += 1
        changesLoading = false
        showingChanges = false
    }

    fun loadMoreChanges() {
        if (!changesLoading) changes.lastOrNull()?.let { loadChanges(before = it.id) }
    }

    private fun loadChanges(before: String?) {
        changesVersion += 1
        val version = changesVersion
        confirmed(
            start = {
                changesLoading = true
                changesError = ""
            },
            work = { api -> api.changes(before) },
            finish = { result ->
                if (changesVersion == version) {
                    changesLoading = false
                    result
                        .onSuccess { page ->
                            changes = if (before == null) page else (changes + page).distinctBy { it.id }
                            changesHasMore = page.size == CHANGES_PAGE
                        }
                        .onFailure { changesError = friendlyError(it) }
                }
            },
        )
    }

    /** Applies the previous bot skill package and returns how to restore the current record. */
    private fun revertRecord(change: LearnedChange): () -> Unit {
        val owner = change.agentId ?: return {}
        val id = change.targetId
        val original = agentSkills[owner].orEmpty()
        setAgentSkills(owner, upserted(original, id, change.before) { it.id })
        return { setAgentSkills(owner, recordRestored(agentSkills[owner].orEmpty(), original, id) { it.id }) }
    }

    fun revertChange(change: LearnedChange) {
        if (change.target != "skill" || change.agentId == null) return
        var undo: () -> Unit = {}
        optimisticMutation(
            key = "change:${change.id}",
            touches = setOf("$BOT_SKILL_RECORD${change.targetId}"),
            update = { undo = revertRecord(change) },
            rollback = { undo() },
            work = { api ->
                val reverted = api.revertChange(change.id)
                return@optimisticMutation {
                    changes = listOf(reverted) + changes
                    reloadPage()
                }
            },
        )
    }

    // MARK: Avatars

    fun pickAvatarBot(id: String) {
        val page = avatarPage
        if (page.saving) return
        val bot = agents.firstOrNull { it.id == id }
        avatarPage = page.copy(botID = id, profileRevision = bot?.profileRevision, value = bot?.let { it.avatar ?: placeholderAvatar(it.id) } ?: page.value, saved = false)
    }

    fun changeAvatar(value: BotAvatarDefinition) {
        if (!avatarPage.saving) avatarPage = avatarPage.copy(value = value, saved = false)
    }

    /** The page locks while saving: a PATCH can't be cancelled, and edits could save out of order. */
    fun saveAvatar() {
        val page = avatarPage
        val id = page.botID
        if (page.saving) return
        val old = agents.firstOrNull { it.id == id } ?: return
        fun setAvatar(avatar: BotAvatarDefinition?) {
            agents = agents.map { if (it.id == id) it.copy(avatar = avatar) else it }
        }
        optimisticMutation(
            key = "agent-avatar:$id",
            touches = setOf("$BOT_RECORD$id"),
            update = {
                setAvatar(page.value)
                avatarPage = page.copy(saving = true, saved = false)
            },
            rollback = {
                setAvatar(old.avatar)
                avatarPage = avatarPage.copy(saving = false)
            },
            work = { api ->
                val saved = api.updateAgent(id, mapOf(
                    "avatar" to CrumbleJson.encodeToJsonElement(page.value),
                    "expectedProfileRevision" to JsonPrimitive(page.profileRevision),
                ))
                return@optimisticMutation {
                    agents = agents.map { if (it.id == id) it.copy(avatar = saved.avatar, profileRevision = saved.profileRevision) else it }
                    avatarPage = avatarPage.copy(saving = false, saved = true, profileRevision = saved.profileRevision)
                }
            },
        )
    }

    // MARK: Settings

    /** Applies at once. One save runs at a time, so the account ends on the newest choice. */
    fun chooseTheme(next: ThemeChoice) {
        if (next == theme) return
        themeChanges += 1
        adoptTheme(next)
        if (client?.token.isNullOrEmpty()) accountTheme = next
        else if (!themeSaving) saveTheme()
    }

    private fun adoptTheme(next: ThemeChoice) {
        theme = next
        credentials.write(THEME_KEY, next.value)
    }

    private fun saveTheme() {
        val sending = theme
        confirmed(
            start = { themeSaving = true },
            work = { api -> api.updateTheme(sending.value) },
            finish = { result ->
                themeSaving = false
                result.onSuccess { accountTheme = sending }
                if (theme != sending) saveTheme()
                else result.onFailure {
                    adoptTheme(accountTheme)
                    errorText = friendlyError(it)
                }
            },
        )
    }

    fun changeReplyNotifications(on: Boolean) {
        replyNotifications = on
        notificationSettings.replies = on
        onNotificationsChanged()
    }

    fun changeNotificationSound(on: Boolean) {
        notificationSound = on
        notificationSettings.sound = on
    }

    fun runPalette(action: PaletteAction) {
        showingPalette = false
        when (action) {
            is PaletteAction.OpenBot -> navigate(Route.AgentChat(action.id))
            PaletteAction.NewBot -> createAgent()
            is PaletteAction.OpenPage -> navigate(action.route)
            is PaletteAction.SetTheme -> chooseTheme(action.theme)
        }
    }

    private var pendingSignIn: NativeSignIn? = null
    private var signInJob: Job? = null

    fun closeSettings() {
        errorText = ""
        cancelSignIn()
    }

    fun cancelSignIn() {
        pendingSignIn = null
        signInJob?.cancel()
        signInJob = null
        savingConnection = false
    }

    /** The caller opens this URL using the system browser; no activity is retained by the model. */
    fun beginSignIn(): String? {
        if (signingOut) return null
        cancelSignIn()
        val rawURL = serverURL.trim().trimmingTrailingSlashes
        val valid = runCatching {
            val uri = java.net.URI(rawURL)
            !uri.host.isNullOrEmpty() && uri.scheme in listOf("http", "https") &&
                uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null
        }.getOrDefault(false)
        if (!valid) {
            errorText = "Enter a valid server URL."
            return null
        }
        val transaction = NativeSignIn(rawURL)
        pendingSignIn = transaction
        savingConnection = true
        errorText = ""
        return transaction.browserURL
    }

    fun handleSignInCallback(url: String) {
        val transaction = pendingSignIn ?: return
        if (transaction.exchanging) return
        val code = transaction.callbackCode(url) ?: return
        transaction.exchanging = true
        val gen = generation
        fun current() = pendingSignIn === transaction && generation == gen
        signInJob = scope.launch {
            try {
                val session = APIClient(transaction.serverURL, "", transport).exchangeNativeCode(code, transaction.codeVerifier)
                if (!current()) return@launch
                val candidate = APIClient(transaction.serverURL, session, transport)
                candidate.agents()
                if (!current()) return@launch
                val replaced = client?.takeIf { it.token.isNotEmpty() && (it.token != session || it.baseURL != candidate.baseURL) }
                // Unregister the old device before the new session registers this installation.
                replaced?.let { old ->
                    chatAttention.disconnect(old)
                    if (!current()) return@launch
                    quietly { onSignOut(old) }
                }
                if (!current()) return@launch
                credentials.write("server-token", session)
                credentials.delete("account-email")
                credentials.write("server-url", transaction.serverURL)
                email = ""
                serverURL = transaction.serverURL
                token = session
                pendingSignIn = null
                signInJob = null
                resetConnectionState()
                client = candidate
                if (route == Route.General) route = null
                showNotice("Connected")
                refresh()
                followActivity()
                replaced?.let { old -> scope.launch { quietly { old.signOut() } } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (current()) errorText = friendlyError(e)
            } finally {
                if (pendingSignIn === transaction) {
                    pendingSignIn = null
                    savingConnection = false
                }
            }
        }
    }

    /** Ending a replaced session is best effort: it expires on its own, and the new one must still connect. */
    private suspend fun quietly(work: suspend () -> Unit) {
        try {
            work()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    /** Drops everything that belonged to the old session, so nothing carries over to the next one. */
    private fun resetConnectionState() {
        cancelSignIn()
        chatAttention.update(null, false, null)
        attentionRefresh?.cancel()
        cancelStream()
        generation += 1
        pendingMutations = emptySet()
        mutationRevision += 1
        activeRecords.clear()
        settledRecords.clear()
        resetPendingMessages()
        resetSecrets()
        recentChats.clear()
        attachmentBytes = emptyMap()
        deletedFileKeys.clear()
        credentials.deletePrefixed(RECENT_CHAT_PREFIX)
        forgetDrafts()
        awaitingInitialSnapshot = false
        activityFeed = ActivityFeedState()
        agents = emptyList()
        agentMemories = emptyMap()
        memoryErrors = emptyMap()
        memoryScope = null
        sharedMemories = emptyList()
        sharedSkills = emptyList()
        agentSkills = emptyMap()
        agentSkillErrors = emptyMap()
        changes = emptyList()
        showingChanges = false
        changesLoading = false
        changesHasMore = false
        changesError = ""
        avatarPage = AvatarPage()
        schedules = emptyList()
        schedulesLoaded = false
        schedulesError = ""
        showingBotDetails = false
        showingPalette = false
        themeSaving = false
        accountTheme = theme
        workingBots = emptySet()
        desktopModels = emptyList()
        executions = emptyList()
        scriptRuns = emptyMap()
        taskRunsLoading = false
        taskRunsError = ""
        taskTab = TaskTab.Tasks
        capabilities = null
        eventSources = emptyList()
        eventSourcesLoaded = false
        eventSourcesError = ""
        deletingEventSources = emptySet()
        eventSourceErrors = emptyMap()
        eventSourceDraft = null
        mcpServers = emptyList()
        providers = emptyList()
        models = emptyList()
        agentDraft = null
        memoryDraft = null
        skillDraft = null
        snapshot = null
        messages = emptyList()
        activeRequests = 0
        loading = false
        errorText = ""
        selectedAgentID = ""
        onSessionReset()
    }

    /** Ends the session here and on the server. The device forgets it even if the server can't be reached. */
    fun signOut() {
        val api = client ?: return
        if (signingOut) return
        cancelSignIn()
        signingOut = true
        errorText = ""
        scope.launch {
            try {
                val revoked = try {
                    chatAttention.disconnect(api)
                    onSignOut(api)
                    api.signOut()
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: APIError) {
                    e.statusCode == 401
                } catch (_: Exception) {
                    false
                }
                credentials.delete("server-token")
                credentials.delete("account-email")
                resetConnectionState()
                token = ""
                email = ""
                client = APIClient(api.baseURL, "", transport)
                if (revoked) showNotice("Signed out")
                else errorText = "Signed out of this device. The server couldn't be reached, so the session may stay active there."
            } finally {
                signingOut = false
            }
        }
    }

    // MARK: Credentials and logins

    private fun secretMark(kind: String, botID: String) = secretRevisions["$kind:$botID"] ?: 0

    private fun touchSecrets(kind: String, botID: String) {
        secretRevisions["$kind:$botID"] = secretMark(kind, botID) + 1
    }

    /** Whether a read started at `mark` may replace local state: nothing changed since, and nothing is on its way. */
    private fun secretSettled(kind: String, botID: String, mark: Int): Boolean {
        val prefix = if (botID.isEmpty()) "$kind:" else "$kind:$botID:"
        return secretMark(kind, botID) == mark && pendingMutations.none { it.startsWith(prefix) }
    }

    /** Typed secrets last only as long as the screen they were typed on. */
    private fun clearSecretDrafts() {
        credentialForm = null
        loginForm = null
    }

    private fun resetSecrets() {
        clearSecretDrafts()
        botCredentials = emptyMap()
        botLogins = emptyMap()
        freshSecretRequests = emptySet()
        passwordManagers = emptyList()
    }

    private fun <D> editSecrets(ops: SecretOps<D>, botID: String, change: (D) -> D) {
        val current = ops.lists()[botID] ?: return
        ops.store(ops.lists() + (botID to change(current)))
    }

    private fun <D> reloadSecrets(ops: SecretOps<D>, botID: String) {
        val api = client ?: return
        val gen = generation
        val mark = secretMark(ops.kind, botID)
        scope.launch {
            attempt { ops.read(api, botID) }.onSuccess { list ->
                if (generation == gen && secretSettled(ops.kind, botID, mark)) ops.store(ops.lists() + (botID to list))
            }
        }
    }

    // Restored requests must be followed again: the loop stops once none waits.
    private fun resumeDecisions() {
        if (route !is Route.AgentChat) return
        decisionsKey = ""
        followDecisions()
    }

    private fun canSubmit(key: String): Boolean {
        if (client == null) {
            errorText = "Connect to your server in Settings."
            return false
        }
        return key !in pendingMutations
    }

    private fun <D, I> submitSecret(
        ops: SecretOps<D>,
        botID: String,
        name: String,
        /** The local change to show now, or null when the outcome must wait for a password manager. */
        provisional: ((D) -> D)?,
        save: suspend (APIClient) -> I,
        saved: (D, I) -> D,
        confirmed: () -> Unit,
        recover: (String) -> Unit,
    ) {
        val before = ops.lists()[botID]
        optimisticMutation(
            key = secretKey(ops.kind, botID, name),
            update = {
                touchSecrets(ops.kind, botID)
                if (provisional != null) editSecrets(ops, botID, provisional)
            },
            rollback = {
                touchSecrets(ops.kind, botID)
                if (provisional != null && before != null) editSecrets(ops, botID) { ops.restored(it, before, name) }
            },
            fail = {
                recover(it)
                resumeDecisions()
            },
            work = { api ->
                val item = save(api)
                return@optimisticMutation {
                    touchSecrets(ops.kind, botID)
                    editSecrets(ops, botID) { saved(it, item) }
                    confirmed()
                    reloadSecrets(ops, botID)
                }
            },
        )
    }

    private fun submitCredential(form: CredentialForm, confirmed: () -> Unit, recover: (String) -> Unit) {
        val fields = credentialFields(form)
        submitSecret(
            ops = credentialOps,
            botID = form.owner,
            name = form.name,
            provisional = if (form.readsPasswordManager) null else { list -> list.withCredential(provisionalCredential(form)) },
            save = { api -> api.saveCredential(form.owner, form.name, fields) },
            saved = { list, item -> list.withCredential(item) },
            confirmed = confirmed,
            recover = recover,
        )
    }

    fun openCredentialForm(botID: String, request: CredentialRequest) {
        credentialForm = credentialForm(botID, request)
        loadPasswordManagers()
    }

    fun closeCredentialForm() {
        credentialForm = null
    }

    /** A plain value applies at once; a new password manager reference stays pending until Crumble has read it. */
    fun saveCredential() {
        val form = credentialForm ?: return
        if (!form.ready || !canSubmit(secretKey("credential", form.owner, form.name))) return
        val waits = form.readsPasswordManager
        val from = route
        credentialForm = if (waits) form.copy(saving = true, error = "") else null
        val open = { credentialForm?.let { it.saving && it.owner == form.owner && it.name == form.name } == true }
        submitCredential(
            form,
            confirmed = { if (open()) credentialForm = null },
            recover = { message ->
                val reopen = !waits && credentialForm == null && loginForm == null && route == from
                if (open() || reopen) credentialForm = form.copy(error = message) else errorText = message
            },
        )
    }

    fun openLoginForm(botID: String, request: LoginRequest) {
        loginForm = loginForm(botID, request)
        loadPasswordManagers()
    }

    fun closeLoginForm() {
        loginForm = null
    }

    fun saveLogin() {
        val form = loginForm ?: return
        if (!form.ready || !canSubmit(secretKey("login", form.owner, form.name))) return
        val waits = form.readsPasswordManager
        val from = route
        val fields = loginFields(form)
        loginForm = if (waits) form.copy(saving = true, error = "") else null
        val open = { loginForm?.let { it.saving && it.owner == form.owner && it.name == form.name } == true }
        submitSecret(
            ops = loginOps,
            botID = form.owner,
            name = form.name,
            provisional = if (waits) null else { list -> list.withLogin(provisionalLogin(form)) },
            save = { api -> api.saveLogin(form.owner, form.name, fields) },
            saved = { list, item -> list.withLogin(item) },
            confirmed = { if (open()) loginForm = null },
            recover = { message ->
                val reopen = !waits && credentialForm == null && loginForm == null && route == from
                if (open() || reopen) loginForm = form.copy(error = message) else errorText = message
            },
        )
    }

    private fun <D> declineSecretRequest(ops: SecretOps<D>, botID: String, name: String) {
        val key = secretKey(ops.kind, botID, name)
        val before = ops.lists()[botID]
        optimisticMutation(
            key = key,
            update = {
                touchSecrets(ops.kind, botID)
                decisionErrors = decisionErrors - key
                editSecrets(ops, botID) { ops.withoutRequest(it, name) }
            },
            rollback = {
                touchSecrets(ops.kind, botID)
                if (before != null) editSecrets(ops, botID) { ops.restored(it, before, name) }
            },
            fail = { message ->
                if (route == Route.AgentChat(botID)) decisionErrors = decisionErrors + (key to message) else errorText = message
                resumeDecisions()
            },
            work = { api ->
                ops.decline(api, botID, name)
                return@optimisticMutation {
                    touchSecrets(ops.kind, botID)
                    reloadSecrets(ops, botID)
                }
            },
        )
    }

    // Never a delete: a saved item and a request for more under its name can coexist.
    fun declineCredentialRequest(botID: String, name: String) = declineSecretRequest(credentialOps, botID, name)

    fun declineLoginRequest(botID: String, name: String) = declineSecretRequest(loginOps, botID, name)

    // MARK: Password managers

    val connectedManagers: List<PasswordManager> get() = passwordManagers.filter { it.connected }

    fun loadPasswordManagers() {
        val api = client ?: return
        val gen = generation
        scope.launch {
            attempt { api.passwordManagers() }.onSuccess { if (generation == gen) passwordManagers = it }
        }
    }

    private fun loadAgentsForPanel() {
        val revision = mutationRevision
        request { api ->
            val loaded = api.agents()
            return@request {
                if (settledSince(revision, BOT_RECORD)) loadAgentsForPanel() else applyBots(loaded)
            }
        }
    }

    // MARK: Account

    private fun loadAccount() {
        if (client == null) return
        val changes = themeChanges
        confirmed(
            start = {},
            work = { api -> api.accountSession() },
            finish = { result ->
                result.onSuccess {
                    // The account's theme wins unless the owner chose one since this read began.
                    ThemeChoice.of(it.theme)?.takeIf { changes == themeChanges && !themeSaving }?.let { saved ->
                        accountTheme = saved
                        if (saved != theme) adoptTheme(saved)
                    }
                }
            },
        )
    }
}
