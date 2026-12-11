package dev.crumble.android.ui

import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Message
import androidx.compose.material3.Checkbox
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import dev.crumble.android.model.Agent
import dev.crumble.android.model.AppModel
import dev.crumble.android.model.Route
import dev.crumble.android.model.botStatusLine

/** A conversation list, like Messages: a flat list on a rounded sheet, with New chat in reach. */
@Composable
fun HomeView(model: AppModel) {
    LaunchedEffect(model.agents.map { it.id }) { model.followBotStatuses() }
    if (model.agents.isEmpty()) {
        WelcomeView(model = model)
        return
    }

    Box(modifier = Modifier.fillMaxSize()) {
        ConversationSheet {
            items(model.agents, key = { it.id }) { bot -> BotConversation(model, bot) }
        }
        ExtendedFloatingActionButton(
            onClick = { model.navigate(Route.NewChat) },
            icon = { Icon(Icons.AutoMirrored.Filled.Message, contentDescription = null) },
            text = { Text("New chat") },
            modifier = Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(16.dp),
        )
    }
}

/** Starts a chat with a new bot or one that already exists. */
@Composable
fun NewChatPanel(model: AppModel) {
    val bots = model.agents.filterNot { it.id.startsWith("pending:") }
    ConversationSheet {
        item {
            ConversationRow(
                title = "New bot",
                onClick = { model.createAgent() },
                leading = { IconTile(Icons.Default.Add, Tone.Blue) },
            )
        }
        if (bots.isNotEmpty()) item { GroupLabel("Bots") }
        items(bots, key = { it.id }) { bot -> BotConversation(model, bot) }
    }
}

@Composable
private fun BotConversation(model: AppModel, agent: Agent) {
    val working = model.isWorking(agent.id)
    ConversationRow(
        title = agent.name,
        preview = agent.lastMessage?.takeIf { !working && agent.status in listOf(null, "idle") && it.isNotBlank() } ?: botStatusLine(agent, working),
        enabled = !model.pendingMutations.contains("agent:${agent.id}"),
        onClick = { model.navigate(Route.AgentChat(agent.id)) },
        leading = {
            Box(contentAlignment = Alignment.BottomEnd) {
                BotAvatarView(agent = agent, size = 52.dp, state = model.botState(agent), live = false)
                if (working) WorkingDot()
            }
        },
    )
}

@Composable
private fun WorkingDot() {
    val pulse by rememberInfiniteTransition(label = "working").animateFloat(
        initialValue = 1f,
        targetValue = 0.35f,
        animationSpec = infiniteRepeatable(tween(800), RepeatMode.Reverse),
        label = "working dot",
    )
    Box(
        modifier = Modifier
            .size(10.dp)
            .alpha(pulse)
            .background(MaterialTheme.colorScheme.primary, CircleShape),
    )
}
