package dev.crumble.android.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.crumble.android.generated.SkillPackage
import dev.crumble.android.model.Agent
import dev.crumble.android.model.AppModel
import dev.crumble.android.model.SharedSkill
import dev.crumble.android.model.skillGlimpse
import dev.crumble.android.model.skillSummary

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
@Composable
fun ConfirmDialog(title: String, text: String, confirmLabel: String, onConfirm: () -> Unit, onDismiss: () -> Unit, destructive: Boolean = true) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton(
                onClick = {
                    onDismiss()
                    onConfirm()
                },
                colors = if (destructive) ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error) else ButtonDefaults.textButtonColors(),
            ) { Text(confirmLabel) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun SkillRow(name: String, line: String, onOpen: () -> Unit, shape: Shape,
    badge: String? = null, actions: @Composable () -> Unit = {},
    below: (@Composable ColumnScope.() -> Unit)? = null) {
    GroupedItem(shape = shape, onClick = onOpen, trailing = { actions() }, below = below) {
        RowTitle(name)
        RowSubtitle(line)
        if (badge != null) Text(badge)
    }
}

@Composable
private fun RowMenu(content: @Composable (close: () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) { Text("Actions") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) { content { open = false } }
    }
}

@Composable
private fun PersonalSkillRow(model: AppModel, agent: Agent, skill: SkillPackage, busy: Boolean, shape: Shape) {
    var deleting by remember(skill.id) { mutableStateOf(false) }
    var expanded by remember(skill.id) { mutableStateOf(false) }
    val pending = skill.id.startsWith("pending-") || "agent-skill:${skill.id}" in model.pendingMutations
    SkillRow(
        name = skill.name,
        line = skillGlimpse(skill.instructions),
        shape = shape,

        badge = if (skill.pinned) "Pinned" else null,
        onOpen = { expanded = !expanded },
        below = if (!expanded) null else { {
            Text(skill.instructions)
            for (document in skill.documents) {
                Text(document.path, style = MaterialTheme.typography.labelMedium)
                Text(document.content)
            }
        } },
        actions = {
            RowMenu { close ->
                DropdownMenuItem(text = { Text(if (skill.pinned) "Unpin" else "Pin") }, enabled = !pending, onClick = { close(); model.toggleSkillPin(agent.id, skill.id) })
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                    enabled = !pending,
                    onClick = { close(); deleting = true },
                )
            }
        },
    )
    if (deleting) {
        ConfirmDialog(
            title = "Delete ${skill.name}?",
            text = "${agent.name} loses this skill. This cannot be undone.",
            confirmLabel = "Delete",
            onConfirm = { model.deleteAgentSkill(agent.id, skill.id) },
            onDismiss = { deleting = false },
        )
    }
}

@Composable
private fun BundledRow(skill: SharedSkill, shape: Shape) {
    var expanded by remember(skill.id) { mutableStateOf(false) }
    GroupedItem(
        shape = shape,
        onClick = { expanded = !expanded },
        leading = { LetterTile(skill.name) },
        trailing = { Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = null) },
        below = if (!expanded) null else {
            {
                Text(skill.instructions.ifEmpty { "No instructions." }, style = MaterialTheme.typography.bodyMedium)
                skill.path?.let { Text(it, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        },
    ) {
        RowTitle(skill.name, maxLines = 1)
        RowSubtitle(skillSummary(skill.description, skill.instructions), maxLines = 1)
    }
}

@Composable
fun SkillsPanel(model: AppModel) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            Text("Ask your bot to add or change a skill. You can inspect, pin, or delete its own skills here.")
            RowsSection(title = "Default") {
                for (skill in model.sharedSkills) row { shape -> BundledRow(skill, shape) }
            }
        }
        items(model.agents, key = { it.id }) { bot ->
            RowsSection(title = bot.name) {
                model.agentSkillErrors[bot.id]?.let { note(it, isError = true) }
                for (skill in model.agentSkills[bot.id].orEmpty()) row { shape ->
                    PersonalSkillRow(model, bot, skill, false, shape)
                }
            }
        }
    }
}