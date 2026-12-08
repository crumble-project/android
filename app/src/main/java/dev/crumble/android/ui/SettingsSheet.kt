package dev.crumble.android.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.foundation.layout.padding
import dev.crumble.android.model.SETTINGS_GROUPS
import dev.crumble.android.model.Route
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.fillMaxSize
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.crumble.android.model.AppModel
import dev.crumble.android.model.ThemeChoice
import dev.crumble.android.model.isExposedHttp
import dev.crumble.android.model.replyNotificationsDescription

@Composable
private fun SwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    description: String? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            description?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

@Composable
private fun NotificationSettingsSection(model: AppModel) {
    val context = LocalContext.current
    val on = model.replyNotifications && model.notificationsAllowed

    GroupLabel("Notifications")
    GroupCard {
        SwitchRow(
            title = "Bot replies",
            description = replyNotificationsDescription(model.replyNotifications, model.notificationsAllowed),
            checked = on,
            onCheckedChange = model::changeReplyNotifications,
        )
        if (!model.notificationsAllowed) {
            TextButton(
                onClick = {
                    context.startActivity(
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                    )
                },
            ) {
                Text("Open Android settings")
            }
        }
        SwitchRow(
            title = "Sound",
            checked = model.notificationSound,
            onCheckedChange = model::changeNotificationSound,
            enabled = on,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ThemeSection(model: AppModel) {
    GroupLabel("Theme")
    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
        ThemeChoice.entries.forEachIndexed { index, choice ->
            SegmentedButton(
                selected = model.theme == choice,
                onClick = { model.chooseTheme(choice) },
                shape = SegmentedButtonDefaults.itemShape(index, ThemeChoice.entries.size),
                label = { Text(choice.label) },
            )
        }
    }
}

private fun settingsSubtitle(page: Route): String? = when (page) {
    Route.General -> "Notifications, theme, and account"
    Route.Skills -> "Skills your bots follow"
    Route.Avatars -> "Gallery and previews"
    else -> null
}

/** Everything the website keeps under Settings, laid out like the system Settings app. */
@Composable
fun SettingsPanel(model: AppModel) {
    val context = LocalContext.current
    val tones = Tone.entries
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        SearchPill(hint = "Search settings", onClick = { model.showingPalette = true }) {
            Icon(
                Icons.Default.Search,
                contentDescription = null,
                modifier = Modifier.padding(start = 8.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        SETTINGS_GROUPS.forEachIndexed { groupIndex, pages ->
            Column(verticalArrangement = Arrangement.spacedBy(ROW_GAP)) {
                pages.forEachIndexed { index, page ->
                    GroupedRow(
                        title = page.title,
                        subtitle = settingsSubtitle(page),
                        shape = groupedShape(index, pages.size),
                        onClick = { model.navigate(page) },
                        leading = { IconTile(routeIcon(page), tones[groupIndex % tones.size]) },
                    )
                }
            }
        }
        if (model.token.isNotEmpty()) {
            GroupedRow(
                title = "Server settings",
                subtitle = "Opens in the browser",
                shape = groupedShape(0, 1),
                onClick = { openWebSettings(context, model) },
                leading = { IconTile(Icons.AutoMirrored.Filled.OpenInNew, tones[SETTINGS_GROUPS.size % tones.size]) },
            )
        }
    }
}

@Composable
fun GeneralPanel(model: AppModel) {
    val context = LocalContext.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SheetErrorBanner(model.errorText)

        if (model.token.isNotEmpty()) {
            NotificationSettingsSection(model)
            ThemeSection(model)
        }

        GroupLabel("Server")
        GroupCard {
            model.client?.baseURL?.takeIf { model.token.isNotEmpty() }?.let { CopyField("Address", it) }
            OutlinedTextField(
                value = model.serverURL,
                onValueChange = { model.cancelSignIn(); model.serverURL = it },
                label = { Text("Server URL") },
                placeholder = { Text("http://10.0.2.2:7337") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (isExposedHttp(model.serverURL)) {
                Text(
                    text = "This server uses http, so your session and messages can be read on the network.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = {
                        model.beginSignIn()?.let { url ->
                            try {
                                context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)))
                            } catch (_: android.content.ActivityNotFoundException) {
                                model.cancelSignIn()
                                model.errorText = "No browser is available."
                            }
                        }
                    },
                    enabled = !model.savingConnection && !model.signingOut,
                ) {
                    Text("Sign in with Authentik")
                }
                if (model.savingConnection) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(
                        text = "Signing in…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (model.savingConnection) {
                TextButton(onClick = model::cancelSignIn) { Text("Cancel sign-in") }
            }
            Text(
                text = "Sign-in opens in your browser. Only your Crumble session is stored, encrypted in the Android Keystore. On the Android emulator, use http://10.0.2.2:7337 to reach a server running on your computer.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (model.token.isNotEmpty()) {
            GroupLabel("Account")
            GroupedRow(
                title = if (model.signingOut) "Signing out…" else "Sign out",
                subtitle = model.email.ifEmpty { null },
                titleColor = MaterialTheme.colorScheme.error,
                shape = groupedShape(0, 1),
                enabled = !model.signingOut && !model.savingConnection,
                onClick = { model.signOut() },
            )
        }
    }
}
