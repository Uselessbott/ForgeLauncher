package dev.forge.launcher.core

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.forge.launcher.platform.AppCatalog
import dev.forge.launcher.platform.AppMeta
import dev.forge.launcher.platform.MonitorService
import dev.forge.launcher.platform.ReminderScheduler
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * Single source of truth for the UI.
 *
 * Every mutation goes through the Rust engine; the resulting state is read
 * back with one `bootstrap` call and published as an immutable [Snapshot] that
 * Compose observes. Engine calls run on one background thread so the UI thread
 * never blocks on SQLite, and because services share this process they can
 * publish state updates directly.
 */
object ForgeRepo {

    private val engine = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "forge-engine").apply { isDaemon = true }
    }

    var snapshot by mutableStateOf(Snapshot())
        private set

    var lastError by mutableStateOf<String?>(null)
        private set

    private lateinit var appContext: Context

    @Volatile
    private var metaByPackage: Map<String, AppMeta> = emptyMap()

    fun meta(packageName: String): AppMeta? = metaByPackage[packageName]

    fun allMeta(): Collection<AppMeta> = metaByPackage.values

    /** Called once from [dev.forge.launcher.ForgeApp]. */
    fun attach(context: Context) {
        appContext = context.applicationContext
        engine.execute {
            syncAppsNow()
            refreshNow()
        }
    }

    fun clearError() {
        lastError = null
    }

    // -----------------------------------------------------------------------
    // Engine plumbing
    // -----------------------------------------------------------------------

    /** Runs a mutation on the engine thread, then republishes the state. */
    private fun mutate(action: String, payload: JSONObject, after: (() -> Unit)? = null) {
        engine.execute {
            val response = ForgeCore.call(action, payload)
            if (!ForgeCore.ok(response)) {
                lastError = ForgeCore.error(response)
            } else {
                val data = ForgeCore.dataObject(response)
                if (data.has("ok") && !data.optBoolean("ok")) {
                    lastError = data.optString("error", "rejected")
                }
            }
            after?.invoke()
            refreshNow()
        }
    }

    /** Republishes state from the engine. Safe to call from any thread. */
    fun refreshNow() {
        try {
            val response = ForgeCore.call("bootstrap", TimeCtx.payload())
            if (ForgeCore.ok(response)) {
                snapshot = Snapshot.from(ForgeCore.dataObject(response))
            } else {
                lastError = ForgeCore.error(response)
            }
        } catch (t: Throwable) {
            lastError = t.message ?: "engine failure"
        }
    }

    fun refreshAsync() {
        engine.execute { refreshNow() }
    }

    /** Synchronous engine call, used by services and receivers. */
    fun callNow(action: String, payload: JSONObject): JSONObject = ForgeCore.call(action, payload)

    // -----------------------------------------------------------------------
    // Application catalogue
    // -----------------------------------------------------------------------

    /** Re-enumerates launchable apps and pushes them to the engine. */
    fun syncAppsNow() {
        try {
            val apps = AppCatalog.enumerate(appContext)
            metaByPackage = apps.associateBy { it.packageName }
            val array = JSONArray()
            apps.forEach { app ->
                array.put(
                    JSONObject()
                        .put("package", app.packageName)
                        .put("label", app.label)
                        .put("category", app.category),
                )
            }
            ForgeCore.call(
                "apps.sync",
                TimeCtx.payload("apps" to array),
            )
        } catch (t: Throwable) {
            lastError = t.message ?: "could not read installed applications"
        }
    }

    fun syncAppsAsync() {
        engine.execute {
            syncAppsNow()
            refreshNow()
        }
    }

    /** Re-evaluates whether the usage monitor should run, off the UI thread. */
    fun syncMonitor() {
        engine.execute { MonitorService.sync(appContext) }
    }

    fun launch(packageName: String) {
        engine.execute { ForgeCore.call("apps.launch", TimeCtx.payload("package" to packageName)) }
        metaByPackage[packageName]?.let { AppCatalog.launch(appContext, it) }
    }

    fun hideApp(packageName: String, hidden: Boolean) = mutate(
        "apps.hide",
        TimeCtx.payload("package" to packageName, "hidden" to hidden),
    )

    fun setAppCategory(packageName: String, category: String) = mutate(
        "apps.category",
        TimeCtx.payload("package" to packageName, "category" to category),
    )

    fun setAppLabel(packageName: String, label: String) = mutate(
        "apps.label",
        TimeCtx.payload("package" to packageName, "label" to label),
    )

    fun reorderApps(packages: List<String>) = mutate(
        "apps.reorder",
        TimeCtx.payload("packages" to JSONArray(packages)),
    )

    /**
     * Instant search. Runs synchronously on the caller's thread: the engine
     * query is a single indexed SQLite scan over a few hundred rows.
     */
    fun search(query: String): List<AppEntry> {
        val response = ForgeCore.call("apps.search", TimeCtx.payload("q" to query, "limit" to 60))
        if (!ForgeCore.ok(response)) return emptyList()
        return ForgeCore.dataArray(response).toApps()
    }

    // -----------------------------------------------------------------------
    // Checklist
    // -----------------------------------------------------------------------

    fun addTask(title: String) =
        mutate("checklist.add", TimeCtx.payload("title" to title.trim()))

    fun toggleTask(id: Long) = mutate("checklist.toggle", TimeCtx.payload("id" to id))

    fun renameTask(id: Long, title: String) =
        mutate("checklist.rename", TimeCtx.payload("id" to id, "title" to title.trim()))

    fun removeTask(id: Long) = mutate("checklist.remove", TimeCtx.payload("id" to id))

    fun moveTask(id: Long, delta: Int) =
        mutate("checklist.move", TimeCtx.payload("id" to id, "delta" to delta))

    fun clearCompletedTasks() = mutate("checklist.clear_completed", TimeCtx.payload())

    // -----------------------------------------------------------------------
    // Habits
    // -----------------------------------------------------------------------

    fun addHabit(name: String) = mutate("habits.add", TimeCtx.payload("name" to name.trim()))

    fun toggleHabit(id: Long) = mutate("habits.toggle", TimeCtx.payload("id" to id))

    fun renameHabit(id: Long, name: String) =
        mutate("habits.rename", TimeCtx.payload("id" to id, "name" to name.trim()))

    fun hideHabit(id: Long, hidden: Boolean) =
        mutate("habits.hide", TimeCtx.payload("id" to id, "hidden" to hidden))

    fun removeHabit(id: Long) = mutate("habits.remove", TimeCtx.payload("id" to id))

    fun moveHabit(id: Long, delta: Int) =
        mutate("habits.move", TimeCtx.payload("id" to id, "delta" to delta))

    // -----------------------------------------------------------------------
    // Reminders
    // -----------------------------------------------------------------------

    private val afterReminderChange: () -> Unit = { ReminderScheduler.reschedule(appContext) }

    fun addReminder(
        title: String,
        description: String,
        intervalMinutes: Int,
        startMinutes: Int,
        endMinutes: Int,
        enabled: Boolean,
    ) = mutate(
        "reminders.add",
        TimeCtx.payload(
            "title" to title.trim(),
            "description" to description.trim(),
            "interval_minutes" to intervalMinutes,
            "start_minutes" to startMinutes,
            "end_minutes" to endMinutes,
            "enabled" to enabled,
        ),
        afterReminderChange,
    )

    fun updateReminder(
        id: Long,
        title: String,
        description: String,
        intervalMinutes: Int,
        startMinutes: Int,
        endMinutes: Int,
        enabled: Boolean,
    ) = mutate(
        "reminders.update",
        TimeCtx.payload(
            "id" to id,
            "title" to title.trim(),
            "description" to description.trim(),
            "interval_minutes" to intervalMinutes,
            "start_minutes" to startMinutes,
            "end_minutes" to endMinutes,
            "enabled" to enabled,
        ),
        afterReminderChange,
    )

    fun toggleReminder(id: Long, enabled: Boolean) = mutate(
        "reminders.toggle",
        TimeCtx.payload("id" to id, "enabled" to enabled),
        afterReminderChange,
    )

    fun deleteReminder(id: Long) =
        mutate("reminders.delete", TimeCtx.payload("id" to id), afterReminderChange)

    // -----------------------------------------------------------------------
    // Application timers
    // -----------------------------------------------------------------------

    private val afterTimerChange: () -> Unit = { MonitorService.sync(appContext) }

    fun setTimer(
        packageName: String,
        limitSeconds: Long,
        enabled: Boolean,
        warnSeconds: Long,
        resetMinutes: Int,
    ) = mutate(
        "timers.set",
        TimeCtx.payload(
            "package" to packageName,
            "limit_seconds" to limitSeconds,
            "enabled" to enabled,
            "warn_seconds" to warnSeconds,
            "reset_minutes" to resetMinutes,
        ),
        afterTimerChange,
    )

    fun deleteTimer(packageName: String) =
        mutate("timers.delete", TimeCtx.payload("package" to packageName), afterTimerChange)

    fun restoreTimer(packageName: String) =
        mutate("timers.restore", TimeCtx.payload("package" to packageName), afterTimerChange)

    // -----------------------------------------------------------------------
    // Usage categories and category reminders
    // -----------------------------------------------------------------------

    private val afterCategoryChange: () -> Unit = { MonitorService.sync(appContext) }

    /** Assigns, changes or clears (with `"none"`) an application's category. */
    fun setUsageCategory(packageName: String, category: String) = mutate(
        "categories.set",
        TimeCtx.payload("package" to packageName, "category" to category),
        afterCategoryChange,
    )

    /** Enables or disables reminders for a single application. */
    fun setAppReminders(packageName: String, enabled: Boolean) = mutate(
        "categories.remind",
        TimeCtx.payload("package" to packageName, "enabled" to enabled),
        afterCategoryChange,
    )

    /**
     * Live per-application usage/reminder state. Synchronous: a single indexed
     * SQLite read, used to populate the per-app dialog.
     */
    fun usagePreview(packageName: String): UsagePreview {
        val response = ForgeCore.call("usage.preview", TimeCtx.payload("package" to packageName))
        if (!ForgeCore.ok(response)) return UsagePreview(packageName = packageName)
        return UsagePreview.from(ForgeCore.dataObject(response))
    }

    // -----------------------------------------------------------------------
    // Settings, theme and system
    // -----------------------------------------------------------------------

    private val afterSettingsChange: () -> Unit = { MonitorService.sync(appContext) }

    fun updateSetting(key: String, value: Any?) = mutate(
        "settings.update",
        TimeCtx.payload("key" to key, "value" to value),
        afterSettingsChange,
    )

    fun selectTheme(id: String) = mutate("theme.select", TimeCtx.payload("id" to id))

    fun setCustomColor(key: String, hex: String) =
        mutate("theme.custom", TimeCtx.payload("key" to key, "value" to hex))

    fun resetTheme() = mutate("theme.reset", TimeCtx.payload())

    fun saveOverlayPosition(x: Int, y: Int) =
        mutate("overlay.position", TimeCtx.payload("x" to x, "y" to y))

    /** Returns the floating timer to its default corner. */
    fun resetOverlayPosition() =
        mutate("overlay.reset", TimeCtx.payload(), afterTimerChange)

    /** Runs on the engine thread and returns the backup JSON document. */
    fun exportBackup(): String {
        val response = ForgeCore.call("backup.export", TimeCtx.payload())
        if (!ForgeCore.ok(response)) return ""
        return ForgeCore.dataObject(response).optString("data", "")
    }

    fun importBackup(document: String, onResult: (Boolean) -> Unit) {
        engine.execute {
            val response = ForgeCore.call("backup.import", TimeCtx.payload("data" to document))
            val data = ForgeCore.dataObject(response)
            val success = ForgeCore.ok(response) && data.optBoolean("ok", false)
            if (!success) lastError = data.optString("error", "import failed")
            syncAppsNow()
            refreshNow()
            ReminderScheduler.reschedule(appContext)
            MonitorService.sync(appContext)
            onResult(success)
        }
    }

    fun resetUserData() = mutate("data.reset", TimeCtx.payload(), afterReminderChange)

    // -----------------------------------------------------------------------
    // Home workspace (pages, widgets, shortcuts)
    // -----------------------------------------------------------------------

    fun addPage() = mutate("home.add_page", TimeCtx.payload())

    fun deletePage(id: Long) = mutate("home.delete_page", TimeCtx.payload("id" to id))

    fun reorderPages(ids: List<Long>) =
        mutate("home.reorder_pages", TimeCtx.payload("ids" to JSONArray(ids)))

    fun setDefaultPage(id: Long) = mutate("home.set_default", TimeCtx.payload("id" to id))

    /** Adds a shortcut or widget. Omitted placement lets the engine choose a slot. */
    fun addHomeItem(
        pageId: Long,
        packageName: String? = null,
        widget: String? = null,
        cellX: Int? = null,
        cellY: Int? = null,
        spanX: Int? = null,
        spanY: Int? = null,
    ) {
        val payload = TimeCtx.payload()
            .put("kind", if (widget != null) "widget" else "shortcut")
            .put("page_id", pageId)
        packageName?.let { payload.put("package", it) }
        widget?.let { payload.put("widget", it) }
        cellX?.let { payload.put("cell_x", it) }
        cellY?.let { payload.put("cell_y", it) }
        spanX?.let { payload.put("span_x", it) }
        spanY?.let { payload.put("span_y", it) }
        mutate("home.add_item", payload)
    }

    fun moveHomeItem(id: Long, pageId: Long, cellX: Int, cellY: Int) = mutate(
        "home.move_item",
        TimeCtx.payload("id" to id, "page_id" to pageId, "cell_x" to cellX, "cell_y" to cellY),
    )

    fun resizeHomeItem(id: Long, spanX: Int, spanY: Int, cellX: Int? = null, cellY: Int? = null) {
        val payload = TimeCtx.payload("id" to id, "span_x" to spanX, "span_y" to spanY)
        cellX?.let { payload.put("cell_x", it) }
        cellY?.let { payload.put("cell_y", it) }
        mutate("home.resize_item", payload)
    }

    fun removeHomeItem(id: Long) = mutate("home.remove_item", TimeCtx.payload("id" to id))

    /**
     * The single transactional entry point for every drag-and-drop move.
     *
     * The engine validates the destination, removes the shortcut from its
     * origin, inserts it into the destination (creating or merging a folder when
     * needed), collapses empty folders and commits once, so a move can never
     * duplicate or lose an item.
     *
     * @param source one of `drawer`, `workspace`, `folder`, `dock`.
     * @param target one of `cell`, `dock`, `dock_slot`.
     */
    fun dropHome(
        packageName: String,
        source: String,
        target: String,
        sourceItemId: Long? = null,
        sourceFolderId: Long? = null,
        targetItemId: Long? = null,
        pageId: Long? = null,
        cellX: Int? = null,
        cellY: Int? = null,
        dockIndex: Int? = null,
    ) {
        val payload = TimeCtx.payload()
            .put("package", packageName)
            .put("source", source)
            .put("target", target)
        sourceItemId?.let { payload.put("source_item_id", it) }
        sourceFolderId?.let { payload.put("source_folder_id", it) }
        targetItemId?.let { payload.put("target_item_id", it) }
        pageId?.let { payload.put("page_id", it) }
        cellX?.let { payload.put("cell_x", it) }
        cellY?.let { payload.put("cell_y", it) }
        dockIndex?.let { payload.put("dock_index", it) }
        mutate("home.drop", payload)
    }

    // -----------------------------------------------------------------------
    // Dock
    // -----------------------------------------------------------------------

    fun addToDock(packageName: String) = mutate("dock.add", TimeCtx.payload("package" to packageName))

    fun removeFromDock(packageName: String) =
        mutate("dock.remove", TimeCtx.payload("package" to packageName))

    fun reorderDock(packages: List<String>) =
        mutate("dock.reorder", TimeCtx.payload("packages" to JSONArray(packages)))

    // -----------------------------------------------------------------------
    // Per-application icons
    // -----------------------------------------------------------------------

    fun setAppIcon(
        packageName: String,
        source: String,
        iconKey: String,
        style: String,
        imagePath: String,
        cropScale: Float,
        cropOffsetX: Float,
        cropOffsetY: Float,
        padding: Int,
        bgColor: String,
        fgColor: String,
        outlineColor: String,
        stroke: Float,
    ) = mutate(
        "icons.set",
        TimeCtx.payload(
            "package" to packageName,
            "source" to source,
            "icon_key" to iconKey,
            "style" to style,
            "image_path" to imagePath,
            "crop_scale" to cropScale.toDouble(),
            "crop_offset_x" to cropOffsetX.toDouble(),
            "crop_offset_y" to cropOffsetY.toDouble(),
            "padding" to padding,
            "bg_color" to bgColor,
            "fg_color" to fgColor,
            "outline_color" to outlineColor,
            "stroke" to stroke.toDouble(),
        ),
    )

    fun resetAppIcon(packageName: String) =
        mutate("icons.reset", TimeCtx.payload("package" to packageName))

    // -----------------------------------------------------------------------
    // Clock
    // -----------------------------------------------------------------------

    fun updateClock(payload: JSONObject) = mutate("clock.update", payload.withTime())

    // -----------------------------------------------------------------------
    // Recent apps and searches
    // -----------------------------------------------------------------------

    fun recentApps(limit: Int = 12): List<AppEntry> {
        val response = ForgeCore.call("apps.recent", TimeCtx.payload("limit" to limit))
        if (!ForgeCore.ok(response)) return emptyList()
        return ForgeCore.dataArray(response).toApps()
    }

    fun recordSearch(query: String) = mutate("search.record", TimeCtx.payload("q" to query.trim()))

    fun clearSearches() = mutate("search.clear", TimeCtx.payload())

    /** Re-applies preferences after an import. */
    fun reloadEverything() {
        engine.execute {
            syncAppsNow()
            refreshNow()
            ReminderScheduler.reschedule(appContext)
            MonitorService.sync(appContext)
        }
    }
}

/** Merges the device time context into an arbitrary engine payload. */
private fun JSONObject.withTime(): JSONObject {
    val base = TimeCtx.payload()
    keys().forEach { key -> base.put(key, get(key)) }
    return base
}
