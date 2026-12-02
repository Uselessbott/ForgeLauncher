package dev.forge.launcher.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.forge.launcher.core.AppEntry
import dev.forge.launcher.core.ForgeRepo
import dev.forge.launcher.core.Settings
import dev.forge.launcher.core.Snapshot

/** Human label for one of the three usage categories. */
fun usageCategoryLabel(category: String): String = when (category) {
    "productive" -> "Productive"
    "distracting" -> "Distracting"
    else -> "None"
}

@Composable
private fun categoryColor(category: String): Color {
    val palette = LocalForgePalette.current
    return when (category) {
        "productive" -> palette.accent
        "distracting" -> palette.danger
        else -> palette.textMuted
    }
}

/**
 * The "App usage & reminders" settings group.
 *
 * Productive and Distracting carry configurable reminder profiles; None has
 * none. No application is ever categorised automatically — the manager below
 * only ever changes a category because the user asked it to, and every app can
 * be returned to None. Daily limits are independent of this and keep working
 * for uncategorised apps.
 */
@Composable
fun UsageSettingsSection(snapshot: Snapshot) {
    val palette = LocalForgePalette.current
    val settings = snapshot.settings

    var showManager by remember { mutableStateOf(false) }
    var editPackage by remember { mutableStateOf<String?>(null) }
    var configuring by remember { mutableStateOf<String?>(null) }

    SettingsGroup("App usage & reminders") {
        SettingRow(
            title = "Category reminders",
            subtitle = "Quiet heads-up reminders while a categorised app is in use. Daily limits keep working either way.",
        ) {
            Switch(
                checked = settings.usageRemindersEnabled,
                onCheckedChange = { ForgeRepo.updateSetting("usage_reminders_enabled", it) },
            )
        }
        CategoryReminderRow(
            title = "Productive",
            summary = "${settings.productiveFirstMinutes}m first, then every ${settings.productiveRepeatMinutes}m",
            enabled = settings.productiveRemindersEnabled,
            onToggle = { ForgeRepo.updateSetting("productive_reminders_enabled", it) },
            onConfigure = { configuring = "productive" },
        )
        CategoryReminderRow(
            title = "Distracting",
            summary = "${settings.distractingFirstMinutes}m first, then every ${settings.distractingRepeatMinutes}m",
            enabled = settings.distractingRemindersEnabled,
            onToggle = { ForgeRepo.updateSetting("distracting_reminders_enabled", it) },
            onConfigure = { configuring = "distracting" },
        )
        SettingsSlider(
            title = "Reminder cooldown",
            value = settings.reminderCooldownMinutes.toFloat(),
            range = 0f..60f,
            steps = 11,
            display = if (settings.reminderCooldownMinutes <= 0) "Off" else "${settings.reminderCooldownMinutes}m",
            onChange = { ForgeRepo.updateSetting("reminder_cooldown_minutes", it.toInt()) },
        )
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Categories", color = palette.text, style = MaterialTheme.typography.bodyLarge)
                Text(
                    "${snapshot.productiveApps.size} productive · " +
                        "${snapshot.distractingApps.size} distracting · " +
                        "${snapshot.uncategorizedApps.size} none",
                    color = palette.textMuted,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
            TextButton(onClick = { showManager = true }) {
                Icon(Icons.Default.Add, contentDescription = null, tint = palette.accent)
                Text("Manage", color = palette.accent)
            }
        }
        Text(
            "Every app starts as None. Assign a category only when you want reminders for it.",
            color = palette.textMuted,
            style = MaterialTheme.typography.bodySmall,
        )
    }

    if (showManager && editPackage == null) {
        CategoryManagerDialog(
            apps = snapshot.apps,
            onPick = { editPackage = it },
            onDismiss = { showManager = false },
        )
    }
    editPackage?.let { packageName ->
        AppUsageDialog(
            packageName = packageName,
            apps = snapshot.apps,
            onDismiss = { editPackage = null },
        )
    }
    configuring?.let { category ->
        CategoryReminderDialog(
            category = category,
            settings = settings,
            onDismiss = { configuring = null },
        )
    }
}

@Composable
private fun CategoryReminderRow(
    title: String,
    summary: String,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    onConfigure: () -> Unit,
) {
    val palette = LocalForgePalette.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).clickable(onClick = onConfigure)) {
            Text(title, color = palette.text, style = MaterialTheme.typography.bodyLarge)
            Text(summary, color = palette.textMuted, style = MaterialTheme.typography.labelSmall)
        }
        TextButton(onClick = onConfigure) { Text("Edit", color = palette.accent) }
        Switch(checked = enabled, onCheckedChange = onToggle)
    }
}

/** Configure the first threshold, repeat interval and text for one category. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CategoryReminderDialog(
    category: String,
    settings: Settings,
    onDismiss: () -> Unit,
) {
    val palette = LocalForgePalette.current
    val productive = category == "productive"
    val label = usageCategoryLabel(category)

    var enabled by remember {
        mutableStateOf(
            if (productive) settings.productiveRemindersEnabled else settings.distractingRemindersEnabled,
        )
    }
    var firstText by remember {
        mutableStateOf(
            (if (productive) settings.productiveFirstMinutes else settings.distractingFirstMinutes).toString(),
        )
    }
    var repeatText by remember {
        mutableStateOf(
            (if (productive) settings.productiveRepeatMinutes else settings.distractingRepeatMinutes).toString(),
        )
    }
    var title by remember {
        mutableStateOf(if (productive) settings.productiveTitle else settings.distractingTitle)
    }
    var message by remember {
        mutableStateOf(if (productive) settings.productiveMessage else settings.distractingMessage)
    }

    val first = firstText.toIntOrNull()
    val repeat = repeatText.toIntOrNull()
    val valid = first != null && first > 0 && repeat != null && repeat > 0 && title.isNotBlank()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("$label reminders") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Enabled", color = palette.text)
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }
                OutlinedTextField(
                    value = firstText,
                    onValueChange = { firstText = it.filter { ch -> ch.isDigit() } },
                    label = { Text("First reminder after (minutes)") },
                    singleLine = true,
                    isError = first == null || first <= 0,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(15, 20, 30, 45, 60, 90).forEach { preset ->
                        FilterChip(
                            selected = first == preset,
                            onClick = { firstText = preset.toString() },
                            label = { Text("${preset}m") },
                        )
                    }
                }
                OutlinedTextField(
                    value = repeatText,
                    onValueChange = { repeatText = it.filter { ch -> ch.isDigit() } },
                    label = { Text("Repeat every (minutes)") },
                    singleLine = true,
                    isError = repeat == null || repeat <= 0,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Notification title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = message,
                    onValueChange = { message = it },
                    label = { Text("Message") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "Use {minutes} and {app} in the message.",
                    color = palette.textMuted,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = {
                    if (valid) {
                        val prefix = if (productive) "productive" else "distracting"
                        ForgeRepo.updateSetting("${prefix}_reminders_enabled", enabled)
                        ForgeRepo.updateSetting("${prefix}_first_minutes", first)
                        ForgeRepo.updateSetting("${prefix}_repeat_minutes", repeat)
                        ForgeRepo.updateSetting("${prefix}_title", title.trim())
                        ForgeRepo.updateSetting("${prefix}_message", message.trim())
                        onDismiss()
                    }
                },
            ) {
                Text("Save", color = palette.accent)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = palette.textMuted) }
        },
        containerColor = palette.surfaceHigh,
        titleContentColor = palette.text,
        textContentColor = palette.textMuted,
    )
}

/** Browse every installed app and open its category/reminder editor. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CategoryManagerDialog(
    apps: List<AppEntry>,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalForgePalette.current
    var query by remember { mutableStateOf("") }
    val filtered = remember(query, apps) {
        val sorted = apps.sortedBy { it.label.lowercase() }
        if (query.isBlank()) sorted else sorted.filter { it.label.contains(query, ignoreCase = true) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("App categories") },
        text = {
            Column {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Search apps") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                LazyColumn(modifier = Modifier.height(360.dp)) {
                    items(filtered, key = { it.packageName }) { entry ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onPick(entry.packageName) }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CategoryGlyph(entry.category, palette.iconStroke, 22.dp)
                            Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
                                Text(
                                    entry.label,
                                    color = palette.text,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    usageCategoryLabel(entry.usageCategory),
                                    color = categoryColor(entry.usageCategory),
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                            Text("Edit", color = palette.accent, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close", color = palette.accent) }
        },
        containerColor = palette.surfaceHigh,
        titleContentColor = palette.text,
        textContentColor = palette.textMuted,
    )
}

/**
 * Category + reminder editor for a single application, with a read-only look
 * at the live continuous session and daily limit. Category and reminder
 * changes apply immediately; the dialog only reports.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppUsageDialog(
    packageName: String,
    apps: List<AppEntry>,
    onDismiss: () -> Unit,
) {
    val palette = LocalForgePalette.current
    val entry = apps.firstOrNull { it.packageName == packageName }
    val preview = remember(packageName) { ForgeRepo.usagePreview(packageName) }
    val category = entry?.usageCategory ?: preview.usageCategory
    val remind = entry?.remindEnabled ?: preview.remindEnabled

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(entry?.label ?: packageName) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Category", color = palette.textMuted, style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("none", "productive", "distracting").forEach { key ->
                        FilterChip(
                            selected = category == key,
                            onClick = { ForgeRepo.setUsageCategory(packageName, key) },
                            label = { Text(usageCategoryLabel(key)) },
                        )
                    }
                }
                Text(
                    when (category) {
                        "productive" ->
                            "Break reminders after long stretches. The app is never closed or hidden."
                        "distracting" ->
                            "Time-check reminders. Any daily limit still applies and can hide it."
                        else ->
                            "No category reminders. A daily limit, if set, still works normally."
                    },
                    color = palette.textMuted,
                    style = MaterialTheme.typography.bodySmall,
                )
                if (category != "none") {
                    SettingRow("Reminders for this app") {
                        Switch(
                            checked = remind,
                            onCheckedChange = { ForgeRepo.setAppReminders(packageName, it) },
                        )
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text("Right now", color = palette.textMuted, style = MaterialTheme.typography.labelMedium)
                PreviewLine("Current session", formatDuration(preview.continuousSeconds))
                if (preview.hasTimer) {
                    PreviewLine(
                        "Used today",
                        "${formatDuration(preview.dailyUsedSeconds)} of ${formatDuration(preview.limitSeconds)}",
                    )
                    if (preview.restricted) {
                        Text(
                            "Hidden from the grid and search until its next reset.",
                            color = palette.danger,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                } else {
                    Text(
                        "No daily limit set for this app.",
                        color = palette.textMuted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Done", color = palette.accent) }
        },
        containerColor = palette.surfaceHigh,
        titleContentColor = palette.text,
        textContentColor = palette.textMuted,
    )
}

@Composable
private fun PreviewLine(label: String, value: String) {
    val palette = LocalForgePalette.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, color = palette.textMuted, style = MaterialTheme.typography.bodySmall)
        Text(value, color = palette.text, style = MaterialTheme.typography.bodySmall)
    }
}
