package dev.forge.launcher.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import dev.forge.launcher.core.ChecklistItem
import dev.forge.launcher.core.ChecklistState
import dev.forge.launcher.core.Habit
import dev.forge.launcher.core.Reminder
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController

private val CardWidth = 286.dp
private val CardHeight = 208.dp

/**
 * The card's outer size. In the horizontal card strip the cards are fixed;
 * placed as a workspace widget they stretch to the grid cell they occupy.
 */
private fun cardModifier(fill: Boolean, modifier: Modifier): Modifier =
    if (fill) modifier.fillMaxSize() else modifier.width(CardWidth).height(CardHeight)

/** A compact, inline-editable daily checklist. */
@Composable
fun ChecklistCard(
    state: ChecklistState,
    alpha: Float,
    onToggle: (Long) -> Unit,
    onAdd: (String) -> Unit,
    onRename: (ChecklistItem) -> Unit,
    onDelete: (Long) -> Unit,
    onClearCompleted: () -> Unit,
    modifier: Modifier = Modifier,
    fill: Boolean = false,
) {
    val palette = LocalForgePalette.current
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    ForgeCard(modifier = cardModifier(fill, modifier), alpha = alpha) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {
                    focusManager.clearFocus()
                    keyboard?.hide()
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            SectionTitle("Checklist")
            if (state.total > 0) {
                Text(
                    "${state.done}/${state.total}",
                    color = palette.textMuted,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
        Spacer(
            Modifier
                .height(6.dp)
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {
                    focusManager.clearFocus()
                    keyboard?.hide()
                },
        )
        if (state.total > 0) {
            LinearProgressIndicator(
                progress = { if (state.total == 0) 0f else state.done.toFloat() / state.total },
                color = palette.accent,
                trackColor = palette.border.copy(alpha = 0.4f),
                modifier = Modifier.fillMaxWidth().height(3.dp),
            )
            Spacer(
                Modifier
                    .height(6.dp)
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) {
                        focusManager.clearFocus()
                        keyboard?.hide()
                    },
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
        ) {
            state.items.forEach { item ->
                ChecklistRow(
                    item = item,
                    onToggle = { onToggle(item.id) },
                    onRename = { onRename(item) },
                    onDelete = { onDelete(item.id) },
                )
            }
            if (state.items.isEmpty()) {
                Text(
                    "Nothing yet today.",
                    color = palette.textMuted,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            focusManager.clearFocus()
                            keyboard?.hide()
                        },
                )
            } else {
                Spacer(
                    Modifier
                        .fillMaxWidth()
                        .height(12.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            focusManager.clearFocus()
                            keyboard?.hide()
                        },
                )
            }
        }
        InlineAddField(hint = "Add a task", onAdd = onAdd)
        if (state.done > 0) {
            Text(
                "Clear completed",
                color = palette.accent,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier
                    .padding(top = 6.dp)
                    .clickableText(onClearCompleted),
            )
        }
    }
}

@Composable
private fun ChecklistRow(
    item: ChecklistItem,
    onToggle: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    val palette = LocalForgePalette.current
    var menu by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(
            checked = item.completed,
            onCheckedChange = { onToggle() },
            colors = CheckboxDefaults.colors(
                checkedColor = palette.accent,
                uncheckedColor = palette.textMuted,
                checkmarkColor = palette.bg,
            ),
        )
        Text(
            text = item.title,
            color = if (item.completed) palette.textMuted else palette.text,
            style = MaterialTheme.typography.bodyMedium,
            textDecoration = if (item.completed) TextDecoration.LineThrough else null,
            maxLines = 2,
            modifier = Modifier.weight(1f),
        )
        Box {
            IconButton(onClick = { menu = true }) {
                Icon(Icons.Default.MoreVert, contentDescription = "Task actions", tint = palette.textMuted)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(
                    text = { Text("Rename") },
                    onClick = { menu = false; onRename() },
                )
                DropdownMenuItem(
                    text = { Text("Delete", color = palette.danger) },
                    onClick = { menu = false; onDelete() },
                )
            }
        }
    }
}

/** A compact habit tracker with a per-habit streak counter. */
@Composable
fun HabitsCard(
    habits: List<Habit>,
    alpha: Float,
    onToggle: (Long) -> Unit,
    onAdd: (String) -> Unit,
    onRename: (Habit) -> Unit,
    onDelete: (Long) -> Unit,
    modifier: Modifier = Modifier,
    fill: Boolean = false,
) {
    val palette = LocalForgePalette.current
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    ForgeCard(modifier = cardModifier(fill, modifier), alpha = alpha) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {
                    focusManager.clearFocus()
                    keyboard?.hide()
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            SectionTitle("Habits")
            val kept = habits.count { it.done }
            if (habits.isNotEmpty()) {
                Text(
                    "$kept/${habits.size}",
                    color = palette.textMuted,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
        Spacer(
            Modifier
                .height(6.dp)
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {
                    focusManager.clearFocus()
                    keyboard?.hide()
                },
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
        ) {
            habits.forEach { habit ->
                HabitRow(
                    habit = habit,
                    onToggle = { onToggle(habit.id) },
                    onRename = { onRename(habit) },
                    onDelete = { onDelete(habit.id) },
                )
            }
            if (habits.isEmpty()) {
                Text(
                    "Build a streak.",
                    color = palette.textMuted,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            focusManager.clearFocus()
                            keyboard?.hide()
                        },
                )
            } else {
                Spacer(
                    Modifier
                        .fillMaxWidth()
                        .height(12.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            focusManager.clearFocus()
                            keyboard?.hide()
                        },
                )
            }
        }
        InlineAddField(hint = "Add a habit", onAdd = onAdd)
    }
}

@Composable
private fun HabitRow(
    habit: Habit,
    onToggle: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    val palette = LocalForgePalette.current
    var menu by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(
            checked = habit.done,
            onCheckedChange = { onToggle() },
            colors = CheckboxDefaults.colors(
                checkedColor = palette.accent,
                uncheckedColor = palette.textMuted,
                checkmarkColor = palette.bg,
            ),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                habit.name,
                color = palette.text,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
            )
            Text(
                if (habit.streak > 0) "${habit.streak} day streak · best ${habit.best}" else "No streak yet",
                color = if (habit.streak > 0) palette.accent else palette.textMuted,
                style = MaterialTheme.typography.labelSmall,
            )
        }
        Box {
            IconButton(onClick = { menu = true }) {
                Icon(Icons.Default.MoreVert, contentDescription = "Habit actions", tint = palette.textMuted)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(
                    text = { Text("Rename") },
                    onClick = { menu = false; onRename() },
                )
                DropdownMenuItem(
                    text = { Text("Delete", color = palette.danger) },
                    onClick = { menu = false; onDelete() },
                )
            }
        }
    }
}

/** Recurring reminders with their next fire time. */
@Composable
fun RemindersCard(
    reminders: List<Reminder>,
    alpha: Float,
    onToggle: (Long, Boolean) -> Unit,
    onEdit: (Reminder) -> Unit,
    onAdd: () -> Unit,
    modifier: Modifier = Modifier,
    fill: Boolean = false,
) {
    val palette = LocalForgePalette.current
    ForgeCard(modifier = cardModifier(fill, modifier), alpha = alpha) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            SectionTitle("Reminders")
            IconButton(onClick = onAdd) {
                Icon(Icons.Default.Add, contentDescription = "New reminder", tint = palette.accent)
            }
        }
        Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            reminders.forEach { reminder ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clickableText { onEdit(reminder) },
                    ) {
                        Text(
                            reminder.title,
                            color = palette.text,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                        )
                        Text(
                            reminderSubtitle(reminder),
                            color = palette.textMuted,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                        )
                    }
                    Switch(
                        checked = reminder.enabled,
                        onCheckedChange = { onToggle(reminder.id, it) },
                    )
                }
            }
            if (reminders.isEmpty()) {
                Text(
                    "No reminders yet.",
                    color = palette.textMuted,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            }
        }
    }
}

private fun reminderSubtitle(reminder: Reminder): String {
    val window = "${formatMinuteOfDay(reminder.startMinutes)}–${formatMinuteOfDay(reminder.endMinutes)}"
    return "every ${reminder.intervalMinutes}m · $window"
}

/**
 * A one-line text field with a trailing add button, used inside the cards.
 *
 * The field is inert until the card itself is tapped: nothing is focused, no
 * keyboard opens and no hint "asks" for input on its own. Adding one entry closes
 * the editor again, and tapping anywhere outside the card closes it too.
 */
@Composable
private fun InlineAddField(hint: String, onAdd: (String) -> Unit) {
    val palette = LocalForgePalette.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }
    var adding by remember { mutableStateOf(false) }
    var wasFocused by remember { mutableStateOf(false) }
    var value by remember { mutableStateOf("") }

    fun close() {
        value = ""
        wasFocused = false
        adding = false
        focusManager.clearFocus()
        keyboard?.hide()
    }

    fun submit() {
        val trimmed = value.trim()
        if (trimmed.isNotEmpty()) onAdd(trimmed)
        close()
    }

    LaunchedEffect(adding) {
        if (adding) {
            focusRequester.requestFocus()
            keyboard?.show()
        }
    }

    if (!adding) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable {
                    value = ""
                    wasFocused = false
                    adding = true
                }
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Default.Add,
                contentDescription = null,
                tint = palette.accent,
                modifier = Modifier.size(16.dp),
            )
            Text(
                hint,
                color = palette.textMuted,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(start = 6.dp),
            )
        }
        return
    }

    TextField(
        value = value,
        onValueChange = { value = it },
        placeholder = { Text(hint, color = palette.textMuted, style = MaterialTheme.typography.bodySmall) },
        singleLine = true,
        trailingIcon = {
            IconButton(onClick = { submit() }) {
                Icon(Icons.Default.Add, contentDescription = "Add", tint = palette.accent)
            }
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { submit() }),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Color.Transparent,
            unfocusedContainerColor = Color.Transparent,
            focusedIndicatorColor = palette.border,
            unfocusedIndicatorColor = palette.border.copy(alpha = 0.4f),
            focusedTextColor = palette.text,
            unfocusedTextColor = palette.text,
            cursorColor = palette.accent,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(focusRequester)
            .onFocusChanged { state ->
                if (state.isFocused) {
                    wasFocused = true
                } else if (wasFocused) {
                    // Focus left the card: stop editing instead of staying open.
                    close()
                }
            },
    )
}

@Composable
private fun Modifier.clickableText(onClick: () -> Unit): Modifier = clickable(onClick = onClick)
