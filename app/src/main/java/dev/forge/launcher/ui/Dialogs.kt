package dev.forge.launcher.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.unit.dp
import dev.forge.launcher.core.Reminder
import dev.forge.launcher.core.TimerInfo
import dev.forge.launcher.platform.IconCategories

/** Create or edit a recurring reminder with an arbitrary interval and window. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReminderDialog(
    existing: Reminder?,
    onConfirm: (
        title: String,
        description: String,
        intervalMinutes: Int,
        startMinutes: Int,
        endMinutes: Int,
        enabled: Boolean,
    ) -> Unit,
    onDelete: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val palette = LocalForgePalette.current
    var title by remember { mutableStateOf(existing?.title ?: "") }
    var description by remember { mutableStateOf(existing?.description ?: "") }
    var intervalText by remember { mutableStateOf((existing?.intervalMinutes ?: 60).toString()) }
    var startText by remember { mutableStateOf(formatMinuteOfDay(existing?.startMinutes ?: 0)) }
    var endText by remember { mutableStateOf(formatMinuteOfDay(existing?.endMinutes ?: 1439)) }
    var enabled by remember { mutableStateOf(existing?.enabled ?: true) }

    val interval = intervalText.toIntOrNull()
    val start = parseMinuteOfDay(startText)
    val end = parseMinuteOfDay(endText)
    val valid = title.isNotBlank() && interval != null && interval > 0 && start != null && end != null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "New reminder" else "Edit reminder") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Details (optional)") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = intervalText,
                    onValueChange = { intervalText = it.filter { ch -> ch.isDigit() } },
                    label = { Text("Every N minutes") },
                    singleLine = true,
                    isError = intervalText.isNotEmpty() && (interval == null || interval <= 0),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(15, 30, 45, 60, 120, 180).forEach { preset ->
                        FilterChip(
                            selected = interval == preset,
                            onClick = { intervalText = preset.toString() },
                            label = { Text("${preset}m") },
                        )
                    }
                }
                Text("Active window", color = palette.textMuted, style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = startText,
                        onValueChange = { startText = it },
                        label = { Text("From") },
                        singleLine = true,
                        isError = start == null,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = endText,
                        onValueChange = { endText = it },
                        label = { Text("To") },
                        singleLine = true,
                        isError = end == null,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Enabled", color = palette.text)
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (valid) {
                        onConfirm(title.trim(), description.trim(), interval!!, start!!, end!!, enabled)
                        onDismiss()
                    }
                },
                enabled = valid,
            ) {
                Text("Save", color = palette.accent)
            }
        },
        dismissButton = {
            Row {
                if (existing != null && onDelete != null) {
                    TextButton(onClick = {
                        onDismiss()
                        onDelete()
                    }) {
                        Text("Delete", color = palette.danger)
                    }
                }
                TextButton(onClick = onDismiss) { Text("Cancel", color = palette.textMuted) }
            }
        },
        containerColor = palette.surfaceHigh,
        titleContentColor = palette.text,
        textContentColor = palette.textMuted,
    )
}

/** Create or edit a daily time limit for one application. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimerDialog(
    appLabel: String,
    existing: TimerInfo?,
    onConfirm: (limitSeconds: Long, warnSeconds: Long, resetMinutes: Int, enabled: Boolean) -> Unit,
    onDelete: () -> Unit,
    onRestore: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalForgePalette.current
    var limitText by remember {
        mutableStateOf((((existing?.limitSeconds ?: 1800) / 60)).toString())
    }
    var warnText by remember {
        mutableStateOf(if ((existing?.warnSeconds ?: 0) > 0) ((existing?.warnSeconds ?: 0) / 60).toString() else "")
    }
    var resetText by remember { mutableStateOf(formatMinuteOfDay(existing?.resetMinutes ?: 0)) }
    var enabled by remember { mutableStateOf(existing?.enabled ?: true) }

    val limit = limitText.toIntOrNull()
    val warn = warnText.toIntOrNull() ?: 0
    val reset = parseMinuteOfDay(resetText)
    val valid = limit != null && limit > 0 && reset != null && warn >= 0 && warn < (limit ?: 0)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(appLabel) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (existing != null) {
                    Text(
                        "Used ${formatDuration(existing.usedSeconds)} of ${formatDuration(existing.limitSeconds)} today" +
                            if (existing.restricted) " — currently hidden" else "",
                        color = if (existing.restricted) palette.danger else palette.textMuted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                OutlinedTextField(
                    value = limitText,
                    onValueChange = { limitText = it.filter { ch -> ch.isDigit() } },
                    label = { Text("Daily limit (minutes)") },
                    singleLine = true,
                    isError = limit == null || limit <= 0,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(15, 30, 45, 60, 120).forEach { preset ->
                        FilterChip(
                            selected = limit == preset,
                            onClick = { limitText = preset.toString() },
                            label = { Text("${preset}m") },
                        )
                    }
                }
                OutlinedTextField(
                    value = warnText,
                    onValueChange = { warnText = it.filter { ch -> ch.isDigit() } },
                    label = { Text("Warn before end (minutes, optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = resetText,
                    onValueChange = { resetText = it },
                    label = { Text("Reset at (HH:MM)") },
                    singleLine = true,
                    isError = reset == null,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Enforce limit", color = palette.text)
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }
                if (existing != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { onRestore(); onDismiss() }) {
                            Text("Reset usage", color = palette.accent)
                        }
                        TextButton(onClick = { onDelete(); onDismiss() }) {
                            Text("Remove limit", color = palette.danger)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (valid) {
                        onConfirm(limit!! * 60L, warn * 60L, reset!!, enabled)
                        onDismiss()
                    }
                },
                enabled = valid,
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

/** Pick the linear icon category used for an application. */
@Composable
fun IconPickerDialog(
    current: String,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalForgePalette.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Icon") },
        text = {
            LazyVerticalGrid(
                columns = GridCells.Fixed(4),
                modifier = Modifier.height(320.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(IconCategories.ALL, key = { it.first }) { (key, label) ->
                    val selected = key == current
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onPick(key) }
                            .padding(vertical = 6.dp),
                    ) {
                        CategoryGlyph(
                            category = key,
                            tint = if (selected) palette.accent else palette.iconStroke,
                            size = 30.dp,
                        )
                        Text(
                            label,
                            color = if (selected) palette.accent else palette.textMuted,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            modifier = Modifier.padding(top = 4.dp),
                        )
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
