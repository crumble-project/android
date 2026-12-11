package dev.crumble.android.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.height
import androidx.compose.ui.text.input.PasswordVisualTransformation
import dev.crumble.android.model.activityTime
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CardDefaults
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.crumble.android.model.AppModel
import dev.crumble.android.model.Memory
import dev.crumble.android.model.MemoryDraft
import dev.crumble.android.model.Route
import dev.crumble.android.model.SkillDraft
import dev.crumble.android.model.SKILLS_SHARED
import dev.crumble.android.model.memoryLine
import java.time.Instant

@Composable
fun PanelView(
    model: AppModel,
    panel: Route,
    modifier: Modifier = Modifier,
) {
    BackHandler { model.navigate(panel.parent) }
    Box(modifier = modifier.fillMaxSize()) {
        when (panel) {
            Route.Memory -> MemoryPanel(model)
            Route.Skills -> SkillsPanel(model)
            Route.Tasks -> TasksPanel(model)
            Route.Activity -> ActivityPanel(model)
            Route.Avatars -> AvatarsPanel(model)
            Route.Settings -> SettingsPanel(model)
            Route.General -> GeneralPanel(model)
            Route.Account -> AccountPanel(model)
            Route.NewChat -> NewChatPanel(model)
            is Route.AgentChat -> Unit
        }
    }
}

/** The text with every occurrence of `needle`, already lowercased, marked. */
internal fun highlighted(text: String, needle: String, mark: Color): AnnotatedString = buildAnnotatedString {
    append(text)
    if (needle.isEmpty()) return@buildAnnotatedString
    val lower = text.lowercase()
    if (lower.length != text.length) return@buildAnnotatedString
    var at = lower.indexOf(needle)
    while (at >= 0) {
        addStyle(SpanStyle(background = mark), at, at + needle.length)
        at = lower.indexOf(needle, at + needle.length)
    }
}

@Composable
private fun MemoryPanel(model: AppModel) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        items(model.agents, key = { it.id }) { bot ->
            RowsSection(title = bot.name) {
                model.memoryErrors[bot.id]?.let { note(it, isError = true) }
                row { shape ->
                    GroupedItem(shape = shape, onClick = { model.openMemoryForm(bot.id, bot.id) }) {
                        Text(bot.memory.ifEmpty { "No memory yet. Tap to edit." })
                    }
                }
            }
        }
    }
}

@Composable
fun SectionCard(
    title: String,
    footer: String? = null,
    expandable: Boolean = false,
    content: @Composable () -> Unit,
) {
    SectionFrame(title, footer, expandable) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = cardColor),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                content()
            }
        }
    }
}

/** A SectionCard for a list: each row is its own surface in a group. */
@Composable
fun RowsSection(
    title: String,
    footer: String? = null,
    expandable: Boolean = false,
    build: GroupScope.() -> Unit,
) {
    SectionFrame(title, footer, expandable) { GroupedRows(build) }
}

/** A section's heading and footer around its content, which an expandable heading hides. */
@Composable
internal fun SectionFrame(
    title: String,
    footer: String? = null,
    expandable: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    var expanded by remember(title) { mutableStateOf(true) }
    Column(verticalArrangement = Arrangement.spacedBy(ROW_GAP)) {
        if (expandable) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "Collapse $title" else "Expand $title",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            GroupLabel(title)
        }
        if (!expandable || expanded) content()
        if (!footer.isNullOrEmpty()) {
            Text(
                text = footer,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp),
            )
        }
    }
}

@Composable
internal fun EmptyWorkspacePlaceholder(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    description: String,
) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier.padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(48.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

// MARK: Workspace Form Dialogs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemoryFormDialog(
    model: AppModel,
    draft: MemoryDraft,
) {
    AlertDialog(
        onDismissRequest = {
            model.errorText = ""
            model.memoryDraft = null
        },
        title = { Text("Edit memory") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SheetErrorBanner(model.errorText)
                OutlinedTextField(
                    value = draft.content,
                    onValueChange = { model.memoryDraft = draft.copy(content = it.take(32_000)) },
                    label = { Text("Memory note") },
                    minLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { model.saveMemory() },
                enabled = !model.loading,
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    model.errorText = ""
                    model.memoryDraft = null
                },
            ) {
                Text("Cancel")
            }
        },
    )
}

@Composable
fun SheetErrorBanner(errorText: String) {
    if (errorText.isNotEmpty()) {
        Surface(
            color = MaterialTheme.colorScheme.errorContainer,
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = errorText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.padding(10.dp),
            )
        }
    }
}

