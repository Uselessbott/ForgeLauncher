package dev.forge.launcher.core

import androidx.compose.ui.graphics.Color
import android.graphics.Color as AndroidColor
import org.json.JSONArray
import org.json.JSONObject

/** Parses an engine colour string (`#RRGGBB`) into a Compose [Color]. */
internal fun parseColor(value: String?, fallback: Color = Color.Unspecified): Color {
    if (value.isNullOrBlank()) return fallback
    return try {
        Color(AndroidColor.parseColor(value))
    } catch (e: IllegalArgumentException) {
        fallback
    }
}

/** A fully resolved palette coming from the Rust theme engine. */
data class ThemePalette(
    val id: String,
    val name: String,
    val bg: Color,
    val surface: Color,
    val surfaceHigh: Color,
    val accent: Color,
    val accentDim: Color,
    val text: Color,
    val textMuted: Color,
    val border: Color,
    val danger: Color,
    val iconStroke: Color,
) {
    companion object {
        val Fallback = ThemePalette(
            id = "graphite",
            name = "Graphite",
            bg = Color(0xFF171717),
            surface = Color(0xFF232323),
            surfaceHigh = Color(0xFF2C2C2C),
            accent = Color(0xFFA6A6A6),
            accentDim = Color(0xFF5F5F5F),
            text = Color(0xFFEDEDED),
            textMuted = Color(0xFF8A8A8A),
            border = Color(0xFF3A3A3A),
            danger = Color(0xFFC97A7A),
            iconStroke = Color(0xFFA6A6A6),
        )

        fun from(json: JSONObject): ThemePalette = ThemePalette(
            id = json.optString("id", "graphite"),
            name = json.optString("name", "Graphite"),
            bg = parseColor(json.optString("bg"), Fallback.bg),
            surface = parseColor(json.optString("surface"), Fallback.surface),
            surfaceHigh = parseColor(json.optString("surface_high"), Fallback.surfaceHigh),
            accent = parseColor(json.optString("accent"), Fallback.accent),
            accentDim = parseColor(json.optString("accent_dim"), Fallback.accentDim),
            text = parseColor(json.optString("text"), Fallback.text),
            textMuted = parseColor(json.optString("text_muted"), Fallback.textMuted),
            border = parseColor(json.optString("border"), Fallback.border),
            danger = parseColor(json.optString("danger"), Fallback.danger),
            iconStroke = parseColor(json.optString("icon_stroke"), Fallback.iconStroke),
        )
    }
}

/** User configuration for the clock widget. Mirrors the engine's ClockConfig. */
data class ClockConfig(
    val style: String = "minimal",
    val font: String = "default",
    val weight: Int = 300,
    val size: Int = 40,
    val align: String = "start",
    val color: String = "",
    val alpha: Float = 1f,
    val showDate: Boolean = true,
    val dateFormat: String = "full",
    val hour24: Boolean = true,
    val spacing: Int = 4,
) {
    companion object {
        fun from(json: JSONObject): ClockConfig = ClockConfig(
            style = json.optString("style", "minimal"),
            font = json.optString("font", "default"),
            weight = json.optInt("weight", 300).coerceIn(100, 900),
            size = json.optInt("size", 40).coerceIn(20, 72),
            align = json.optString("align", "start"),
            color = json.optString("color", ""),
            alpha = json.optDouble("alpha", 1.0).toFloat().coerceIn(0.2f, 1f),
            showDate = json.optBoolean("show_date", true),
            dateFormat = json.optString("date_format", "full"),
            hour24 = json.optBoolean("hour24", true),
            spacing = json.optInt("spacing", 4).coerceIn(0, 24),
        )
    }
}

data class Settings(
    val themeId: String,
    val gridColumns: Int,
    val iconSize: Int,
    val showLabels: Boolean,
    val cardOpacity: Float,
    val fontScale: Float,
    val overlayEnabled: Boolean,
    val timersEnabled: Boolean,
    val checklistEnabled: Boolean,
    val habitsEnabled: Boolean,
    val remindersEnabled: Boolean,
    val sortMode: String,
    val iconStyle: String,
    val customBg: String,
    val customAccent: String,
    val customStroke: String,
    val dailyResetMinutes: Int,
    val usageRemindersEnabled: Boolean,
    val productiveRemindersEnabled: Boolean,
    val productiveFirstMinutes: Int,
    val productiveRepeatMinutes: Int,
    val productiveTitle: String,
    val productiveMessage: String,
    val distractingRemindersEnabled: Boolean,
    val distractingFirstMinutes: Int,
    val distractingRepeatMinutes: Int,
    val distractingTitle: String,
    val distractingMessage: String,
    val reminderCooldownMinutes: Int,
    val workspaceColumns: Int,
    val dockColumns: Int,
    val dockLabels: Boolean,
    val drawerLabels: Boolean,
    val drawerCategory: String,
    val homeDefaultPage: Long,
    val drawerEdgeZone: Int,
) {
    companion object {
        val Default = Settings(
            themeId = "graphite",
            gridColumns = 4,
            iconSize = 44,
            showLabels = true,
            cardOpacity = 0.6f,
            fontScale = 1f,
            overlayEnabled = true,
            timersEnabled = true,
            checklistEnabled = true,
            habitsEnabled = true,
            remindersEnabled = true,
            sortMode = "manual",
            iconStyle = "linear",
            customBg = "",
            customAccent = "",
            customStroke = "",
            dailyResetMinutes = 0,
            usageRemindersEnabled = true,
            productiveRemindersEnabled = true,
            productiveFirstMinutes = 45,
            productiveRepeatMinutes = 45,
            productiveTitle = "Take a break",
            productiveMessage = "You've been focused on {app} for {minutes} minutes. Step away for a moment.",
            distractingRemindersEnabled = true,
            distractingFirstMinutes = 20,
            distractingRepeatMinutes = 15,
            distractingTitle = "Time check",
            distractingMessage = "You've spent {minutes} minutes on {app}.",
            reminderCooldownMinutes = 5,
            workspaceColumns = 4,
            dockColumns = 5,
            dockLabels = true,
            drawerLabels = true,
            drawerCategory = "all",
            homeDefaultPage = 0,
            drawerEdgeZone = 72,
        )

        fun from(json: JSONObject): Settings = Settings(
            themeId = json.optString("theme_id", "graphite"),
            gridColumns = json.optInt("grid_columns", 4).coerceIn(3, 7),
            iconSize = json.optInt("icon_size", 44).coerceIn(32, 72),
            showLabels = json.optBoolean("show_labels", true),
            cardOpacity = json.optDouble("card_opacity", 0.6).toFloat().coerceIn(0f, 1f),
            fontScale = json.optDouble("font_scale", 1.0).toFloat().coerceIn(0.8f, 1.4f),
            overlayEnabled = json.optBoolean("overlay_enabled", true),
            timersEnabled = json.optBoolean("timers_enabled", true),
            checklistEnabled = json.optBoolean("checklist_enabled", true),
            habitsEnabled = json.optBoolean("habits_enabled", true),
            remindersEnabled = json.optBoolean("reminders_enabled", true),
            sortMode = json.optString("sort_mode", "manual"),
            iconStyle = json.optString("icon_style", "linear"),
            customBg = json.optString("custom_bg", ""),
            customAccent = json.optString("custom_accent", ""),
            customStroke = json.optString("custom_stroke", ""),
            dailyResetMinutes = json.optInt("daily_reset_minutes", 0),
            usageRemindersEnabled = json.optBoolean("usage_reminders_enabled", true),
            productiveRemindersEnabled = json.optBoolean("productive_reminders_enabled", true),
            productiveFirstMinutes = json.optInt("productive_first_minutes", 45).coerceIn(1, 1440),
            productiveRepeatMinutes = json.optInt("productive_repeat_minutes", 45).coerceIn(1, 1440),
            productiveTitle = json.optString("productive_title", "Take a break"),
            productiveMessage = json.optString(
                "productive_message",
                "You've been focused on {app} for {minutes} minutes. Step away for a moment.",
            ),
            distractingRemindersEnabled = json.optBoolean("distracting_reminders_enabled", true),
            distractingFirstMinutes = json.optInt("distracting_first_minutes", 20).coerceIn(1, 1440),
            distractingRepeatMinutes = json.optInt("distracting_repeat_minutes", 15).coerceIn(1, 1440),
            distractingTitle = json.optString("distracting_title", "Time check"),
            distractingMessage = json.optString("distracting_message", "You've spent {minutes} minutes on {app}."),
            reminderCooldownMinutes = json.optInt("reminder_cooldown_minutes", 5).coerceIn(0, 720),
            workspaceColumns = json.optInt("workspace_columns", 4).coerceIn(3, 6),
            dockColumns = json.optInt("dock_columns", 5).coerceIn(3, 8),
            dockLabels = json.optBoolean("dock_labels", true),
            drawerLabels = json.optBoolean("drawer_labels", true),
            drawerCategory = json.optString("drawer_category", "all"),
            homeDefaultPage = json.optLong("home_default_page", 0L),
            drawerEdgeZone = json.optInt("drawer_edge_zone", 72).coerceIn(24, 200),
        )
    }
}

data class ChecklistItem(
    val id: Long,
    val title: String,
    val completed: Boolean,
    val position: Int,
)

data class ChecklistState(
    val items: List<ChecklistItem> = emptyList(),
    val done: Int = 0,
    val total: Int = 0,
) {
    companion object {
        fun from(json: JSONObject): ChecklistState {
            val array = json.optJSONArray("items") ?: JSONArray()
            val items = (0 until array.length()).map { index ->
                val item = array.getJSONObject(index)
                ChecklistItem(
                    id = item.optLong("id"),
                    title = item.optString("title"),
                    completed = item.optBoolean("completed"),
                    position = item.optInt("position"),
                )
            }
            return ChecklistState(
                items = items,
                done = json.optInt("done", items.count { it.completed }),
                total = json.optInt("total", items.size),
            )
        }
    }
}

data class Habit(
    val id: Long,
    val name: String,
    val done: Boolean,
    val streak: Int,
    val best: Int,
    val total: Int,
    val hidden: Boolean,
    val position: Int,
)

fun JSONArray.toHabits(): List<Habit> = (0 until length()).map { index ->
    val json = getJSONObject(index)
    Habit(
        id = json.optLong("id"),
        name = json.optString("name"),
        done = json.optBoolean("done"),
        streak = json.optInt("streak"),
        best = json.optInt("best"),
        total = json.optInt("total"),
        hidden = json.optBoolean("hidden"),
        position = json.optInt("position"),
    )
}

data class Reminder(
    val id: Long,
    val title: String,
    val description: String,
    val intervalMinutes: Int,
    val startMinutes: Int,
    val endMinutes: Int,
    val enabled: Boolean,
    val nextFireAt: Long,
)

fun JSONArray.toReminders(): List<Reminder> = (0 until length()).map { index ->
    val json = getJSONObject(index)
    Reminder(
        id = json.optLong("id"),
        title = json.optString("title"),
        description = json.optString("description"),
        intervalMinutes = json.optInt("interval_minutes", 60),
        startMinutes = json.optInt("start_minutes", 0),
        endMinutes = json.optInt("end_minutes", 1439),
        enabled = json.optBoolean("enabled", true),
        nextFireAt = json.optLong("next_fire_at", 0L),
    )
}

data class TimerInfo(
    val packageName: String,
    val limitSeconds: Long,
    val usedSeconds: Long,
    val remainingSeconds: Long,
    val enabled: Boolean,
    val warnSeconds: Long,
    val resetMinutes: Int,
    val restricted: Boolean,
    val warned: Boolean,
) {
    val progress: Float
        get() = if (limitSeconds <= 0) 0f else (usedSeconds.toFloat() / limitSeconds).coerceIn(0f, 1f)

    companion object {
        fun from(json: JSONObject): TimerInfo = TimerInfo(
            packageName = json.optString("package"),
            limitSeconds = json.optLong("limit_seconds"),
            usedSeconds = json.optLong("used_seconds"),
            remainingSeconds = json.optLong("remaining_seconds"),
            enabled = json.optBoolean("enabled", true),
            warnSeconds = json.optLong("warn_seconds"),
            resetMinutes = json.optInt("reset_minutes", 0),
            restricted = json.optBoolean("restricted"),
            warned = json.optBoolean("warned"),
        )
    }
}

fun JSONArray.toTimers(): List<TimerInfo> =
    (0 until length()).map { index -> TimerInfo.from(getJSONObject(index)) }

data class AppEntry(
    val packageName: String,
    val label: String,
    val category: String,
    val hidden: Boolean,
    val restricted: Boolean,
    val visible: Boolean,
    val sortOrder: Int,
    val lastOpened: Long,
    val launchCount: Int,
    val hasTimer: Boolean,
    val usageCategory: String,
    val remindEnabled: Boolean,
) {
    companion object {
        fun from(json: JSONObject): AppEntry = AppEntry(
            packageName = json.optString("package"),
            label = json.optString("label"),
            category = json.optString("category", "app"),
            hidden = json.optBoolean("hidden"),
            restricted = json.optBoolean("restricted"),
            visible = json.optBoolean("visible", true),
            sortOrder = json.optInt("sort_order"),
            lastOpened = json.optLong("last_opened"),
            launchCount = json.optInt("launch_count"),
            hasTimer = json.optBoolean("has_timer"),
            usageCategory = json.optString("usage_category", "none"),
            remindEnabled = json.optBoolean("remind_enabled", true),
        )
    }
}

/** Live per-application usage/reminder state, fetched on demand. */
data class UsagePreview(
    val packageName: String = "",
    val usageCategory: String = "none",
    val remindEnabled: Boolean = true,
    val continuousSeconds: Long = 0,
    val nextReminderSeconds: Long = 0,
    val dailyUsedSeconds: Long = 0,
    val limitSeconds: Long = 0,
    val restricted: Boolean = false,
    val hasTimer: Boolean = false,
) {
    companion object {
        fun from(json: JSONObject): UsagePreview = UsagePreview(
            packageName = json.optString("package"),
            usageCategory = json.optString("usage_category", "none"),
            remindEnabled = json.optBoolean("remind_enabled", true),
            continuousSeconds = json.optLong("continuous_seconds"),
            nextReminderSeconds = json.optLong("next_reminder_seconds"),
            dailyUsedSeconds = json.optLong("daily_used_seconds"),
            limitSeconds = json.optLong("limit_seconds"),
            restricted = json.optBoolean("restricted"),
            hasTimer = json.optBoolean("has_timer"),
        )
    }
}

fun JSONArray.toApps(): List<AppEntry> = (0 until length()).map { AppEntry.from(getJSONObject(it)) }

/** One swipeable home-screen page. */
data class HomePage(val id: Long, val position: Int)

/** A widget, folder or application shortcut placed on a home page. */
data class HomeItem(
    val id: Long,
    val pageId: Long,
    val kind: String,
    val packageName: String?,
    val widget: String?,
    val cellX: Int,
    val cellY: Int,
    val spanX: Int,
    val spanY: Int,
    val parentId: Long? = null,
) {
    val isWidget: Boolean get() = kind == "widget"
    val isFolder: Boolean get() = kind == "folder"
}

/** One slot in the persistent bottom dock. */
data class DockItem(val id: Long, val position: Int, val packageName: String)

/** A per-application custom icon. Mirrors the engine's `app_icons` row. */
data class AppIconConfig(
    val packageName: String,
    val source: String,
    val iconKey: String,
    val style: String,
    val imagePath: String,
    val cropScale: Float,
    val cropOffsetX: Float,
    val cropOffsetY: Float,
    val padding: Int,
    val bgColor: String,
    val fgColor: String,
    val outlineColor: String,
    val stroke: Float,
) {
    companion object {
        fun from(json: JSONObject): AppIconConfig = AppIconConfig(
            packageName = json.optString("package"),
            source = json.optString("source", "library"),
            iconKey = json.optString("icon_key", "app"),
            style = json.optString("style", "linear"),
            imagePath = json.optString("image_path", ""),
            cropScale = json.optDouble("crop_scale", 1.0).toFloat(),
            cropOffsetX = json.optDouble("crop_offset_x", 0.0).toFloat(),
            cropOffsetY = json.optDouble("crop_offset_y", 0.0).toFloat(),
            padding = json.optInt("padding", 0),
            bgColor = json.optString("bg_color", ""),
            fgColor = json.optString("fg_color", ""),
            outlineColor = json.optString("outline_color", ""),
            stroke = json.optDouble("stroke", 2.0).toFloat(),
        )
    }
}

fun JSONArray.toHomePages(): List<HomePage> = (0 until length()).map {
    val json = getJSONObject(it)
    HomePage(id = json.optLong("id"), position = json.optInt("position"))
}

fun JSONArray.toHomeItems(): List<HomeItem> = (0 until length()).map {
    val json = getJSONObject(it)
    HomeItem(
        id = json.optLong("id"),
        pageId = json.optLong("page_id"),
        kind = json.optString("kind", "shortcut"),
        packageName = json.optString("package").takeIf { s -> s.isNotEmpty() },
        widget = json.optString("widget").takeIf { s -> s.isNotEmpty() },
        cellX = json.optInt("cell_x"),
        cellY = json.optInt("cell_y"),
        spanX = json.optInt("span_x", 1),
        spanY = json.optInt("span_y", 1),
        parentId = if (json.isNull("parent_id")) null else json.optLong("parent_id"),
    )
}

fun JSONArray.toDockItems(): List<DockItem> = (0 until length()).map {
    val json = getJSONObject(it)
    DockItem(
        id = json.optLong("id"),
        position = json.optInt("position"),
        packageName = json.optString("package"),
    )
}

fun JSONArray.toAppIcons(): List<AppIconConfig> =
    (0 until length()).map { AppIconConfig.from(getJSONObject(it)) }

data class AboutInfo(
    val engineVersion: String = "",
    val schemaVersion: Int = 1,
    val apps: Int = 0,
    val tasks: Int = 0,
    val habits: Int = 0,
    val reminders: Int = 0,
    val timers: Int = 0,
    val restricted: Int = 0,
    val categorized: Int = 0,
    val pages: Int = 0,
    val shortcuts: Int = 0,
    val widgets: Int = 0,
    val dock: Int = 0,
    val customIcons: Int = 0,
) {
    companion object {
        fun from(json: JSONObject): AboutInfo = AboutInfo(
            engineVersion = json.optString("engine_version"),
            schemaVersion = json.optInt("schema_version", 1),
            apps = json.optInt("apps"),
            tasks = json.optInt("tasks"),
            habits = json.optInt("habits"),
            reminders = json.optInt("reminders"),
            timers = json.optInt("timers"),
            restricted = json.optInt("restricted"),
            categorized = json.optInt("categorized"),
            pages = json.optInt("pages"),
            shortcuts = json.optInt("shortcuts"),
            widgets = json.optInt("widgets"),
            dock = json.optInt("dock"),
            customIcons = json.optInt("custom_icons"),
        )
    }
}

/** The complete launcher state, rebuilt from a single `bootstrap` call. */
data class Snapshot(
    val loaded: Boolean = false,
    val theme: ThemePalette = ThemePalette.Fallback,
    val themes: List<ThemePalette> = emptyList(),
    val settings: Settings = Settings.Default,
    val clock: ClockConfig = ClockConfig(),
    val checklist: ChecklistState = ChecklistState(),
    val habits: List<Habit> = emptyList(),
    val reminders: List<Reminder> = emptyList(),
    val timers: List<TimerInfo> = emptyList(),
    val apps: List<AppEntry> = emptyList(),
    val pages: List<HomePage> = emptyList(),
    val homeItems: List<HomeItem> = emptyList(),
    val dock: List<DockItem> = emptyList(),
    val defaultPage: Long = 0L,
    val appIcons: List<AppIconConfig> = emptyList(),
    val recentSearches: List<String> = emptyList(),
    val overlayX: Int = -1,
    val overlayY: Int = -1,
    val about: AboutInfo = AboutInfo(),
) {
    val visibleApps: List<AppEntry> get() = apps.filter { it.visible }
    val hiddenApps: List<AppEntry> get() = apps.filter { it.hidden }
    val restrictedApps: List<AppEntry> get() = apps.filter { it.restricted }
    val activeHabits: List<Habit> get() = habits.filter { !it.hidden }
    val productiveApps: List<AppEntry> get() = apps.filter { it.usageCategory == "productive" }
    val distractingApps: List<AppEntry> get() = apps.filter { it.usageCategory == "distracting" }
    val uncategorizedApps: List<AppEntry> get() = apps.filter { it.usageCategory == "none" }

    fun timerFor(packageName: String): TimerInfo? = timers.firstOrNull { it.packageName == packageName }
    fun labelFor(packageName: String): String = appFor(packageName)?.label ?: packageName

    // Snapshot-level indexes, built once per snapshot. The previous getters
    // filtered the whole catalogue for every page/folder/app lookup, which meant
    // a grid recomposition performed one scan per icon.
    private val appIndex: Map<String, AppEntry> by lazy { apps.associateBy { it.packageName } }
    private val itemsByPage: Map<Long, List<HomeItem>> by lazy {
        homeItems.filter { it.parentId == null }.groupBy { it.pageId }
    }
    private val childrenByFolder: Map<Long, List<HomeItem>> by lazy {
        homeItems.filter { it.parentId != null }.groupBy { it.parentId!! }
    }

    /** Top-level items on a page (folder children live inside their folder). */
    fun itemsForPage(pageId: Long): List<HomeItem> = itemsByPage[pageId].orEmpty()

    /** Shortcuts contained by a home-screen folder. */
    fun childrenOf(folderId: Long): List<HomeItem> = childrenByFolder[folderId].orEmpty()

    /** True when the package is already placed somewhere on the workspace. */
    fun isOnHome(packageName: String): Boolean =
        homeItems.any { it.kind == "shortcut" && it.packageName == packageName }

    fun appFor(packageName: String): AppEntry? = appIndex[packageName]

    /**
     * True when the application's daily allowance is exhausted, i.e. it is
     * hidden from the drawer, search and every home surface until its reset.
     */
    fun isRestricted(packageName: String?): Boolean =
        packageName != null && appIndex[packageName]?.restricted == true

    /**
     * Custom icon lookup, indexed once per snapshot so drawing a grid never
     * scans the whole icon list for every cell.
     */
    private val iconIndex: Map<String, AppIconConfig> by lazy {
        appIcons.associateBy { it.packageName }
    }

    fun iconFor(packageName: String): AppIconConfig? = iconIndex[packageName]
    fun pageIndex(pageId: Long): Int = pages.indexOfFirst { it.id == pageId }.coerceAtLeast(0)
    val defaultPageIndex: Int get() = pageIndex(defaultPage)

    companion object {
        fun from(json: JSONObject): Snapshot = Snapshot(
            loaded = true,
            theme = json.optJSONObject("theme")?.let { ThemePalette.from(it) } ?: ThemePalette.Fallback,
            themes = json.optJSONArray("themes")?.let { array ->
                (0 until array.length()).map { ThemePalette.from(array.getJSONObject(it)) }
            } ?: emptyList(),
            settings = json.optJSONObject("settings")?.let { Settings.from(it) } ?: Settings.Default,
            clock = json.optJSONObject("clock")?.let { ClockConfig.from(it) } ?: ClockConfig(),
            checklist = json.optJSONObject("checklist")?.let { ChecklistState.from(it) } ?: ChecklistState(),
            habits = json.optJSONArray("habits")?.toHabits() ?: emptyList(),
            reminders = json.optJSONArray("reminders")?.toReminders() ?: emptyList(),
            timers = json.optJSONArray("timers")?.toTimers() ?: emptyList(),
            apps = json.optJSONArray("apps")?.toApps() ?: emptyList(),
            pages = json.optJSONObject("workspace")?.optJSONArray("pages")?.toHomePages() ?: emptyList(),
            homeItems = json.optJSONObject("workspace")?.optJSONArray("items")?.toHomeItems() ?: emptyList(),
            dock = json.optJSONObject("workspace")?.optJSONArray("dock")?.toDockItems() ?: emptyList(),
            defaultPage = json.optJSONObject("workspace")?.optLong("default_page", 0L) ?: 0L,
            appIcons = json.optJSONArray("icons")?.toAppIcons() ?: emptyList(),
            recentSearches = json.optJSONArray("recent_searches")?.let { array ->
                (0 until array.length()).map { array.optString(it) }
            } ?: emptyList(),
            overlayX = json.optJSONObject("overlay")?.optInt("x", -1) ?: -1,
            overlayY = json.optJSONObject("overlay")?.optInt("y", -1) ?: -1,
            about = json.optJSONObject("about")?.let { AboutInfo.from(it) } ?: AboutInfo(),
        )
    }
}
