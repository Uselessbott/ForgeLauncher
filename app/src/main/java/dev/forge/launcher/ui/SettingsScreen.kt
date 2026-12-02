package dev.forge.launcher.ui

import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import org.json.JSONObject
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.forge.launcher.core.AppEntry
import dev.forge.launcher.core.ForgeRepo
import dev.forge.launcher.core.Reminder
import dev.forge.launcher.core.Snapshot
import dev.forge.launcher.core.ThemePalette
import dev.forge.launcher.core.TimerInfo
import dev.forge.launcher.platform.MonitorService
import dev.forge.launcher.platform.Notifications
import dev.forge.launcher.platform.SystemAccess

/**
 * Settings, grouped by concern. Every toggle writes straight through to the
 * engine; nothing is stored in Compose state except the open dialog.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    snapshot: Snapshot,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val palette = LocalForgePalette.current
    val settings = snapshot.settings

    var confirmReset by remember { mutableStateOf(false) }
    var colorKey by remember { mutableStateOf<String?>(null) }
    var editingTimer by remember { mutableStateOf<TimerInfo?>(null) }
    var editingReminder by remember { mutableStateOf<Reminder?>(null) }
    var addingReminder by remember { mutableStateOf(false) }
    var deletingReminder by remember { mutableStateOf<Reminder?>(null) }
    var pickingApp by remember { mutableStateOf(false) }
    var pickedApp by remember { mutableStateOf<AppEntry?>(null) }
    var confirmOverlayReset by remember { mutableStateOf(false) }
    var showClockEditor by remember { mutableStateOf(false) }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) {
            val document = ForgeRepo.exportBackup()
            val ok = SystemAccess.writeText(context, uri, document)
            toast(context, if (ok) "Backup exported" else "Export failed")
        }
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            val text = SystemAccess.readText(context, uri)
            if (text == null) {
                toast(context, "Could not read that file")
            } else {
                ForgeRepo.importBackup(text) { success ->
                    toast(context, if (success) "Backup restored" else "Import failed")
                }
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 40.dp),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 4.dp, top = 8.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = palette.text)
                }
                Text(
                    "Forge controls",
                    color = palette.text,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        // ---- Appearance ---------------------------------------------------
        item {
            SettingsGroup("Appearance") {
                Text("Theme", color = palette.text, style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    snapshot.themes.forEach { theme ->
                        ThemeSwatch(
                            theme = theme,
                            selected = theme.id == snapshot.theme.id,
                            onClick = { ForgeRepo.selectTheme(theme.id) },
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                ColorOverrideRow(
                    label = "Custom background",
                    value = settings.customBg,
                    onEdit = { colorKey = "custom_bg" },
                )
                ColorOverrideRow(
                    label = "Custom accent",
                    value = settings.customAccent,
                    onEdit = { colorKey = "custom_accent" },
                )
                ColorOverrideRow(
                    label = "Custom icon colour",
                    value = settings.customStroke,
                    onEdit = { colorKey = "custom_stroke" },
                )
                if (settings.customBg.isNotEmpty() || settings.customAccent.isNotEmpty() || settings.customStroke.isNotEmpty()) {
                    TextButton(onClick = { ForgeRepo.resetTheme() }) {
                        Text("Reset colours to theme", color = palette.accent)
                    }
                }
                SettingsSlider(
                    title = "Icon size",
                    value = settings.iconSize.toFloat(),
                    range = 32f..72f,
                    steps = 39,
                    display = "${settings.iconSize}dp",
                    onChange = { ForgeRepo.updateSetting("icon_size", it.toInt()) },
                )
                SettingsSlider(
                    title = "Panel opacity",
                    value = settings.cardOpacity,
                    range = 0.2f..1f,
                    steps = 7,
                    display = "${(settings.cardOpacity * 100).toInt()}%",
                    onChange = { ForgeRepo.updateSetting("card_opacity", it) },
                )
                SettingsSlider(
                    title = "Font scale",
                    value = settings.fontScale,
                    range = 0.8f..1.4f,
                    steps = 5,
                    display = "${(settings.fontScale * 100).toInt()}%",
                    onChange = { ForgeRepo.updateSetting("font_scale", it) },
                )
                Column(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    Text("Global icon style", color = palette.text, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        IconStyles.forEach { (mode, label) ->
                            FilterChip(
                                selected = settings.iconStyle == mode,
                                onClick = { ForgeRepo.updateSetting("icon_style", mode) },
                                label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                            )
                        }
                    }
                }
            }
        }

        // ---- Clock & Date -------------------------------------------------
        item {
            SettingsGroup("Clock & Date") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(palette.surface)
                        .border(1.dp, palette.border, RoundedCornerShape(14.dp))
                        .padding(14.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    ClockWidget(config = snapshot.clock)
                }

                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Clock style", color = palette.text, style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = { showClockEditor = true }) {
                        Text("Customise Clock", color = palette.accent, fontWeight = FontWeight.SemiBold)
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ClockStyles.forEach { (key, label) ->
                        FilterChip(
                            selected = snapshot.clock.style == key,
                            onClick = {
                                ForgeRepo.updateClock(JSONObject().put("style", key))
                            },
                            label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                        )
                    }
                }

                SettingRow("24-Hour time format") {
                    Switch(
                        checked = snapshot.clock.hour24,
                        onCheckedChange = {
                            ForgeRepo.updateClock(JSONObject().put("hour24", it))
                        },
                    )
                }

                SettingRow("Show date") {
                    Switch(
                        checked = snapshot.clock.showDate,
                        onCheckedChange = {
                            ForgeRepo.updateClock(JSONObject().put("show_date", it))
                        },
                    )
                }
            }
        }

        // ---- Workspace, Dock & Drawer -------------------------------------
        item {
            SettingsGroup("Workspace, Dock & Drawer") {
                SettingsSlider(
                    title = "Workspace columns",
                    value = settings.workspaceColumns.toFloat(),
                    range = 3f..6f,
                    steps = 2,
                    display = "${settings.workspaceColumns} columns",
                    onChange = { ForgeRepo.updateSetting("workspace_columns", it.toInt()) },
                )
                SettingRow("Show home shortcut labels") {
                    Switch(
                        checked = settings.showLabels,
                        onCheckedChange = { ForgeRepo.updateSetting("show_labels", it) },
                    )
                }
                SettingsSlider(
                    title = "Dock columns",
                    value = settings.dockColumns.toFloat(),
                    range = 3f..8f,
                    steps = 4,
                    display = "${settings.dockColumns} columns",
                    onChange = { ForgeRepo.updateSetting("dock_columns", it.toInt()) },
                )
                SettingRow("Show dock app labels") {
                    Switch(
                        checked = settings.dockLabels,
                        onCheckedChange = { ForgeRepo.updateSetting("dock_labels", it) },
                    )
                }
                SettingsSlider(
                    title = "Drawer grid columns",
                    value = settings.gridColumns.toFloat(),
                    range = 3f..7f,
                    steps = 3,
                    display = "${settings.gridColumns} columns",
                    onChange = { ForgeRepo.updateSetting("grid_columns", it.toInt()) },
                )
                SettingRow("Show drawer app labels") {
                    Switch(
                        checked = settings.drawerLabels,
                        onCheckedChange = { ForgeRepo.updateSetting("drawer_labels", it) },
                    )
                }
                SettingsSlider(
                    title = "Drawer drag zone",
                    value = settings.drawerEdgeZone.toFloat(),
                    range = 24f..200f,
                    steps = 0,
                    display = "${settings.drawerEdgeZone} dp",
                    onChange = { ForgeRepo.updateSetting("drawer_edge_zone", it.toInt()) },
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("App sort order", color = palette.text, modifier = Modifier.weight(1f))
                    listOf(
                        "manual" to "Manual",
                        "alphabetical" to "A–Z",
                        "recent" to "Recent",
                        "used" to "Most used",
                    ).forEach { (mode, label) ->
                        FilterChip(
                            selected = settings.sortMode == mode,
                            onClick = { ForgeRepo.updateSetting("sort_mode", mode) },
                            label = { Text(label) },
                        )
                    }
                }
            }
        }

        // ---- Panels -------------------------------------------------------
        item {
            SettingsGroup("Home panels") {
                SettingRow("Checklist") {
                    Switch(
                        checked = settings.checklistEnabled,
                        onCheckedChange = { ForgeRepo.updateSetting("checklist_enabled", it) },
                    )
                }
                SettingRow("Habits") {
                    Switch(
                        checked = settings.habitsEnabled,
                        onCheckedChange = { ForgeRepo.updateSetting("habits_enabled", it) },
                    )
                }
                SettingRow("Reminders") {
                    Switch(
                        checked = settings.remindersEnabled,
                        onCheckedChange = { ForgeRepo.updateSetting("reminders_enabled", it) },
                    )
                }
            }
        }

        // ---- Time limits --------------------------------------------------
        item {
            SettingsGroup("Time limits") {
                SettingRow(
                    title = "Enforce daily limits",
                    subtitle = "Apps hide from the grid and search once their time is used.",
                ) {
                    Switch(
                        checked = settings.timersEnabled,
                        onCheckedChange = { ForgeRepo.updateSetting("timers_enabled", it) },
                    )
                }
                SettingRow(
                    title = "Floating timer",
                    subtitle = "A draggable pill on every app: time used today, or the time left when a limit is set.",
                ) {
                    Switch(
                        checked = settings.overlayEnabled,
                        onCheckedChange = { ForgeRepo.updateSetting("overlay_enabled", it) },
                    )
                }
                if (settings.overlayEnabled) {
                    Text(
                        "The pill is a system overlay: it appears on the app you are using (never on the launcher itself). Apps with a daily limit show the time left; every other app shows the time used today.",
                        color = palette.textMuted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (!SystemAccess.canDrawOverlays(context)) {
                        Text(
                            "“Display over other apps” is off, so the pill cannot be shown. Grant it under System access below.",
                            color = palette.danger,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    TextButton(onClick = { confirmOverlayReset = true }) {
                        Text("Reset overlay position", color = palette.accent)
                    }
                }
                SettingRow(
                    title = "Daily reset",
                    subtitle = formatMinuteOfDay(settings.dailyResetMinutes),
                ) {
                    TextButton(onClick = { ForgeRepo.updateSetting("daily_reset_minutes", 0) }) {
                        Text("Midnight", color = palette.accent)
                    }
                }
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Limits",
                        color = palette.text,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { pickingApp = true }) {
                        Icon(Icons.Default.Add, contentDescription = null, tint = palette.accent)
                        Text("Add", color = palette.accent)
                    }
                }
                if (snapshot.timers.isEmpty()) {
                    Text(
                        "No limits yet. Add one here, or long-press an app in the grid.",
                        color = palette.textMuted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                snapshot.timers.forEach { timer ->
                    TimerRow(
                        timer = timer,
                        label = snapshot.labelFor(timer.packageName),
                        onEdit = { editingTimer = timer },
                        onDelete = { ForgeRepo.deleteTimer(timer.packageName) },
                        onRestore = { ForgeRepo.restoreTimer(timer.packageName) },
                    )
                }
            }
        }

        // ---- App usage & reminders ----------------------------------------
        item {
            UsageSettingsSection(snapshot)
        }

        // ---- Reminders ----------------------------------------------------
        item {
            SettingsGroup("Reminders") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "All reminders",
                        color = palette.text,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { addingReminder = true }) {
                        Icon(Icons.Default.Add, contentDescription = null, tint = palette.accent)
                        Text("Add", color = palette.accent)
                    }
                }
                if (snapshot.reminders.isEmpty()) {
                    Text(
                        "No reminders yet.",
                        color = palette.textMuted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                snapshot.reminders.forEach { reminder ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f).clickable { editingReminder = reminder },
                        ) {
                            Text(reminder.title, color = palette.text, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "every ${reminder.intervalMinutes}m · " +
                                    "${formatMinuteOfDay(reminder.startMinutes)}–${formatMinuteOfDay(reminder.endMinutes)}",
                                color = palette.textMuted,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                        Switch(
                            checked = reminder.enabled,
                            onCheckedChange = { ForgeRepo.toggleReminder(reminder.id, it) },
                        )
                        IconButton(onClick = { deletingReminder = reminder }) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete reminder", tint = palette.danger)
                        }
                    }
                }
            }
        }

        // ---- System -------------------------------------------------------
        item {
            SettingsGroup("System access") {
                AccessRow(
                    title = "Usage access",
                    subtitle = "Required to measure app time and enforce limits.",
                    granted = SystemAccess.hasUsageAccess(context),
                    onOpen = { context.startActivity(SystemAccess.usageAccessIntent()) },
                )
                AccessRow(
                    title = "Display over other apps",
                    subtitle = "Required for the floating timer.",
                    granted = SystemAccess.canDrawOverlays(context),
                    onOpen = { context.startActivity(SystemAccess.overlayIntent(context)) },
                )
                AccessRow(
                    title = "Exact alarms",
                    subtitle = "Reminders fire on time when granted.",
                    granted = SystemAccess.canScheduleExactAlarms(context),
                    onOpen = { context.startActivity(SystemAccess.exactAlarmIntent(context)) },
                )
                AccessRow(
                    title = "Notifications",
                    subtitle = "Warnings, limits and reminders.",
                    granted = SystemAccess.notificationsEnabled(context),
                    onOpen = { context.startActivity(SystemAccess.notificationSettingsIntent(context)) },
                )
                AccessRow(
                    title = "Unrestricted battery",
                    subtitle = "Keeps the monitor reliable in the background.",
                    granted = SystemAccess.ignoringBatteryOptimizations(context),
                    onOpen = { context.startActivity(SystemAccess.batteryIntent(context)) },
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = {
                        ForgeRepo.refreshAsync()
                        // Re-arm the monitor so a permission granted a moment ago
                        // takes effect without restarting the launcher.
                        ForgeRepo.syncMonitor()
                    }) {
                        Icon(Icons.Default.Refresh, contentDescription = null, tint = palette.accent)
                        Text("Recheck", color = palette.accent)
                    }
                    TextButton(onClick = {
                        Notifications.ensureChannels(context)
                        Notifications.notifyTest(context)
                    }) {
                        Text("Test notification", color = palette.accent)
                    }
                }
            }
        }

        // ---- Data ---------------------------------------------------------
        item {
            SettingsGroup("Your data") {
                Text(
                    "Everything lives on this device. There is no account, no cloud and no network access.",
                    color = palette.textMuted,
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { exportLauncher.launch("forge-backup.json") }) {
                        Text("Export backup", color = palette.accent)
                    }
                    TextButton(onClick = { importLauncher.launch(arrayOf("application/json")) }) {
                        Text("Import backup", color = palette.accent)
                    }
                }
                TextButton(onClick = { confirmReset = true }) {
                    Text("Reset all data", color = palette.danger)
                }
            }
        }

        // ---- About --------------------------------------------------------
        item {
            SettingsGroup("About") {
                AboutLine("Engine", snapshot.about.engineVersion)
                AboutLine("Schema", snapshot.about.schemaVersion.toString())
                AboutLine("Applications", snapshot.about.apps.toString())
                AboutLine("Tasks", snapshot.about.tasks.toString())
                AboutLine("Habits", snapshot.about.habits.toString())
                AboutLine("Reminders", snapshot.about.reminders.toString())
                AboutLine("Limits", snapshot.about.timers.toString())
                AboutLine("Categorised apps", snapshot.about.categorized.toString())
                AboutLine("Currently hidden", snapshot.about.restricted.toString())
                AboutLine("Network", "None")
            }
        }
    }

    // ---- dialogs ----------------------------------------------------------

    colorKey?.let { key ->
        TextInputDialog(
            title = "Custom colour",
            initial = when (key) {
                "custom_bg" -> settings.customBg
                "custom_accent" -> settings.customAccent
                else -> settings.customStroke
            },
            label = "#RRGGBB (blank to clear)",
            onConfirm = { ForgeRepo.setCustomColor(key, it) },
            onDismiss = { colorKey = null },
        )
    }

    editingTimer?.let { timer ->
        TimerDialog(
            appLabel = snapshot.labelFor(timer.packageName),
            existing = timer,
            onConfirm = { limit, warn, reset, enabled ->
                ForgeRepo.setTimer(timer.packageName, limit, enabled, warn, reset)
            },
            onDelete = { ForgeRepo.deleteTimer(timer.packageName) },
            onRestore = { ForgeRepo.restoreTimer(timer.packageName) },
            onDismiss = { editingTimer = null },
        )
    }

    if (pickingApp) {
        AppPickerDialog(
            apps = snapshot.visibleApps,
            onPick = { pickedApp = it; pickingApp = false },
            onDismiss = { pickingApp = false },
        )
    }

    pickedApp?.let { entry ->
        TimerDialog(
            appLabel = entry.label,
            existing = snapshot.timerFor(entry.packageName),
            onConfirm = { limit, warn, reset, enabled ->
                ForgeRepo.setTimer(entry.packageName, limit, enabled, warn, reset)
            },
            onDelete = { ForgeRepo.deleteTimer(entry.packageName) },
            onRestore = { ForgeRepo.restoreTimer(entry.packageName) },
            onDismiss = { pickedApp = null },
        )
    }

    if (addingReminder) {
        ReminderDialog(
            existing = null,
            onConfirm = { title, description, interval, start, end, enabled ->
                ForgeRepo.addReminder(title, description, interval, start, end, enabled)
            },
            onDismiss = { addingReminder = false },
        )
    }

    editingReminder?.let { reminder ->
        ReminderDialog(
            existing = reminder,
            onConfirm = { title, description, interval, start, end, enabled ->
                ForgeRepo.updateReminder(reminder.id, title, description, interval, start, end, enabled)
            },
            onDelete = { deletingReminder = reminder },
            onDismiss = { editingReminder = null },
        )
    }

    deletingReminder?.let { reminder ->
        ConfirmDialog(
            title = "Delete reminder",
            message = "Delete \"${reminder.title.ifBlank { "Reminder" }}\"? Scheduled notifications for it will stop.",
            confirmLabel = "Delete",
            danger = true,
            onConfirm = { ForgeRepo.deleteReminder(reminder.id) },
            onDismiss = { deletingReminder = null },
        )
    }

    if (confirmReset) {
        ConfirmDialog(
            title = "Reset all data",
            message = "Delete every task, habit, reminder, limit and usage record? Appearance settings are kept.",
            confirmLabel = "Delete",
            danger = true,
            onConfirm = { ForgeRepo.resetUserData() },
            onDismiss = { confirmReset = false },
        )
    }

    if (confirmOverlayReset) {
        ConfirmDialog(
            title = "Reset overlay position",
            message = "The floating timer returns to its default corner.",
            confirmLabel = "Reset",
            onConfirm = {
                // Forget the locally remembered placement as well, otherwise the
                // service would keep the pill where it was dragged to.
                MonitorService.forgetOverlayPlacement(context)
                ForgeRepo.resetOverlayPosition()
            },
            onDismiss = { confirmOverlayReset = false },
        )
    }

    if (showClockEditor) {
        ClockCustomizerDialog(
            initial = snapshot.clock,
            onDismiss = { showClockEditor = false },
        )
    }
}

@Composable
internal fun SettingsGroup(title: String, content: @Composable () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp)) {
        SectionTitle(title, modifier = Modifier.padding(start = 4.dp, bottom = 6.dp))
        ForgeCard(modifier = Modifier.fillMaxWidth()) { content() }
    }
}

@Composable
private fun ThemeSwatch(theme: ThemePalette, selected: Boolean, onClick: () -> Unit) {
    val palette = LocalForgePalette.current
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .size(46.dp)
                .background(theme.bg, CircleShape)
                .border(if (selected) 3.dp else 1.dp, if (selected) palette.accent else theme.border, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(18.dp)
                    .background(theme.accent, CircleShape),
            )
        }
        Text(
            theme.name,
            color = if (selected) palette.accent else palette.textMuted,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

@Composable
private fun ColorOverrideRow(label: String, value: String, onEdit: () -> Unit) {
    val palette = LocalForgePalette.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, color = palette.text, style = MaterialTheme.typography.bodyMedium)
            Text(
                value.ifBlank { "Theme default" },
                color = palette.textMuted,
                style = MaterialTheme.typography.labelSmall,
            )
        }
        if (value.isNotBlank()) {
            Box(
                modifier = Modifier
                    .padding(end = 8.dp)
                    .size(20.dp)
                    .background(
                        runCatching { android.graphics.Color.parseColor(value) }
                            .getOrNull()
                            ?.let { androidx.compose.ui.graphics.Color(it) }
                            ?: palette.textMuted,
                        CircleShape,
                    ),
            )
        }
        TextButton(onClick = onEdit) { Text("Edit", color = palette.accent) }
    }
}

@Composable
internal fun SettingsSlider(
    title: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    display: String,
    onChange: (Float) -> Unit,
) {
    val palette = LocalForgePalette.current
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(title, color = palette.text, style = MaterialTheme.typography.bodyMedium)
            Text(display, color = palette.textMuted, style = MaterialTheme.typography.labelMedium)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range,
            steps = steps,
        )
    }
}

@Composable
private fun TimerRow(
    timer: TimerInfo,
    label: String,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onRestore: () -> Unit,
) {
    val palette = LocalForgePalette.current
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f).clickable(onClick = onEdit)) {
                Text(label, color = palette.text, style = MaterialTheme.typography.bodyMedium)
                Text(
                    "${formatDuration(timer.usedSeconds)} of ${formatDuration(timer.limitSeconds)} used" +
                        if (timer.restricted) " · hidden" else "",
                    color = if (timer.restricted) palette.danger else palette.textMuted,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
            TextButton(onClick = onRestore) { Text("Reset", color = palette.accent) }
            IconButton(onClick = onDelete) {
                Icon(Icons.Default.Delete, contentDescription = "Delete", tint = palette.danger)
            }
        }
        LinearProgressIndicator(
            progress = { timer.progress },
            color = if (timer.restricted) palette.danger else palette.accent,
            trackColor = palette.border.copy(alpha = 0.4f),
            modifier = Modifier.fillMaxWidth().height(3.dp),
        )
    }
}

@Composable
private fun AccessRow(title: String, subtitle: String, granted: Boolean, onOpen: () -> Unit) {
    val palette = LocalForgePalette.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = palette.text, style = MaterialTheme.typography.bodyMedium)
            Text(subtitle, color = palette.textMuted, style = MaterialTheme.typography.labelSmall)
        }
        Text(
            if (granted) "Granted" else "Open",
            color = if (granted) palette.accent else palette.danger,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.clickable(onClick = onOpen).padding(6.dp),
        )
    }
}

@Composable
private fun AboutLine(label: String, value: String) {
    val palette = LocalForgePalette.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, color = palette.textMuted, style = MaterialTheme.typography.bodySmall)
        Text(value, color = palette.text, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun AppPickerDialog(
    apps: List<AppEntry>,
    onPick: (AppEntry) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalForgePalette.current
    var query by remember { mutableStateOf("") }
    val filtered = remember(query, apps) {
        if (query.isBlank()) apps else apps.filter { it.label.contains(query, ignoreCase = true) }
    }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choose an app") },
        text = {
            Column {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Search") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                LazyColumn(modifier = Modifier.height(320.dp)) {
                    items(filtered, key = { it.packageName }) { entry ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onPick(entry) }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CategoryGlyph(entry.category, palette.iconStroke, 22.dp)
                            Text(
                                entry.label,
                                color = palette.text,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(start = 12.dp),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = palette.textMuted) }
        },
        containerColor = palette.surfaceHigh,
        titleContentColor = palette.text,
        textContentColor = palette.textMuted,
    )
}

private fun toast(context: android.content.Context, message: String) {
    Handler(Looper.getMainLooper()).post {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }
}

@Suppress("unused")
private val roundedShape = RoundedCornerShape(12.dp)
