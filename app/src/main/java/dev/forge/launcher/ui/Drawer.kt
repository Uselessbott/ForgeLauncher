package dev.forge.launcher.ui

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.forge.launcher.core.AppEntry
import dev.forge.launcher.core.Snapshot
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import dev.forge.launcher.core.parseColor
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize

private object DrawerFolderStore {
    private const val PREFS = "forge_drawer_folders"
    private const val FOLDERS = "folders"
    private const val ORDER = "order"

    data class State(
        val folders: Map<String, Set<String>>,
        val order: List<String>,
    )

    fun load(context: Context): State = try {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val foldersRoot = JSONObject(prefs.getString(FOLDERS, "{}") ?: "{}")
        val folders = buildMap {
            val names = foldersRoot.keys()
            while (names.hasNext()) {
                val name = names.next()
                val values = foldersRoot.optJSONArray(name) ?: JSONArray()
                val members = (0 until values.length())
                    .mapNotNull { values.optString(it).takeIf(String::isNotBlank) }
                    .toSet()
                if (members.isNotEmpty()) put(name, members)
            }
        }
        val orderJson = JSONArray(prefs.getString(ORDER, "[]") ?: "[]")
        val order = (0 until orderJson.length())
            .mapNotNull { orderJson.optString(it).takeIf(String::isNotBlank) }
        repair(folders, order)
    } catch (_: Exception) {
        State(emptyMap(), emptyList())
    }

    fun save(context: Context, state: State) {
        val root = JSONObject()
        state.folders.forEach { (name, packages) -> root.put(name, JSONArray(packages.toList())) }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(FOLDERS, root.toString())
            .putString(ORDER, JSONArray(state.order).toString())
            .apply()
    }

    fun repair(folders: Map<String, Set<String>>, order: List<String>): State {
        val nextFolders = LinkedHashMap<String, Set<String>>()
        val nextOrder = order.toMutableList()
        val claimed = mutableSetOf<String>()

        folders.entries.sortedBy { it.key.lowercase() }.forEach { (name, members) ->
            val cleaned = members.filter { it.isNotBlank() && claimed.add(it) }.toSet()
            if (cleaned.isNotEmpty()) {
                nextFolders[name] = cleaned
                if ("f:$name" !in nextOrder) nextOrder.add("f:$name")
            }
        }

        nextFolders.entries.toList().forEach { (name, members) ->
            if (members.size == 1) {
                val packageName = members.first()
                val index = nextOrder.indexOf("f:$name")
                if (index >= 0) nextOrder[index] = "a:$packageName" else nextOrder.add("a:$packageName")
                nextFolders.remove(name)
            }
        }

        nextOrder.removeAll { token ->
            token.startsWith("f:") && token.removePrefix("f:") !in nextFolders
        }
        val seen = mutableSetOf<String>()
        return State(nextFolders, nextOrder.filter { it.isNotBlank() && seen.add(it) })
    }
}

/**
 * The drawer's list layout as observable state.
 *
 * It lives outside `AppDrawer` because the drawer is only composed while it is
 * on screen, and an application dragged out of a home folder has to be able to
 * update the drawer's order while the drop is still owned by the folder.
 */
object DrawerLayoutStore {
    private var loaded = false
    private var foldersState by mutableStateOf<Map<String, Set<String>>>(emptyMap())
    private var orderState by mutableStateOf<List<String>>(emptyList())
    private var visibleOrderState by mutableStateOf<List<String>>(emptyList())

    val folders: Map<String, Set<String>> get() = foldersState
    val order: List<String> get() = orderState

    fun ensure(context: Context) {
        if (loaded) return
        loaded = true
        val initial = DrawerFolderStore.load(context)
        foldersState = initial.folders
        orderState = initial.order
    }

    /**
     * The complete on-screen token order (`a:<package>` / `f:<name>`). The stored
     * order only lists the entries the user has moved, so insertion slots have to
     * be expressed against the complete list instead.
     */
    fun publishVisibleOrder(tokens: List<String>) {
        if (visibleOrderState != tokens) visibleOrderState = tokens
    }

    fun commit(context: Context, folders: Map<String, Set<String>>, order: List<String>) {
        val repaired = DrawerFolderStore.repair(folders, order)
        foldersState = repaired.folders
        orderState = repaired.order
        DrawerFolderStore.save(context, repaired)
    }

    /**
     * Puts [packageName] into a drawer folder, or at the position described by
     * [key]. Called when an app is dragged out of a folder and pasted onto the
     * drawer.
     */
    fun placeFromDrop(context: Context, packageName: String, key: String?) {
        ensure(context)
        val folderName = key?.takeIf { it.startsWith("drawer_folder:") }
            ?.removePrefix("drawer_folder:")
        val targetToken = key?.takeIf { it.startsWith("drawer_app:") }
            ?.removePrefix("drawer_app:")
        val tokens = visibleOrderState.ifEmpty { orderState }
        val index = when {
            key == null -> tokens.size
            key.startsWith("drawer_insert:") ->
                key.removePrefix("drawer_insert:").toIntOrNull() ?: tokens.size
            targetToken != null ->
                tokens.indexOf("a:$targetToken").takeIf { it >= 0 } ?: tokens.size
            else -> tokens.size
        }
        val cleared = withoutMember(foldersState, packageName)
        if (folderName != null && folderName in cleared) {
            commit(
                context,
                cleared + (folderName to (cleared[folderName].orEmpty() + packageName)),
                tokens.filterNot { it == "a:$packageName" },
            )
            return
        }
        val nextOrder = tokens.toMutableList()
        nextOrder.remove("a:$packageName")
        nextOrder.add(index.coerceIn(0, nextOrder.size), "a:$packageName")
        commit(context, cleared, nextOrder)
    }
}

private sealed interface DrawerItem {
    val token: String

    data class Folder(val name: String, val members: List<AppEntry>) : DrawerItem {
        override val token: String get() = "f:$name"
    }

    data class App(val entry: AppEntry) : DrawerItem {
        override val token: String get() = "a:${entry.packageName}"
    }
}

private fun buildEntries(
    folders: Map<String, Set<String>>,
    order: List<String>,
    visibleApps: List<AppEntry>,
    normalizedLabels: Map<String, String>,
    sortMode: String,
): List<DrawerItem> {
    val byPackage = visibleApps.associateBy { it.packageName }
    val folderMembers = folders.values.flatten().toSet()
    val standalone = visibleApps.filter { it.packageName !in folderMembers }
    val standaloneByPackage = standalone.associateBy { it.packageName }

    // A non-manual sort mode overrides the stored manual order entirely: folders
    // are listed alphabetically and apps appear in the engine's order. The user
    // cannot reorder them in these modes — only "manual" preserves user order.
    if (sortMode != "manual") {
        val result = mutableListOf<DrawerItem>()
        folders.keys.sortedBy { it.lowercase() }.forEach { name ->
            val members = folders[name]?.mapNotNull(byPackage::get).orEmpty()
            if (members.isNotEmpty()) result += DrawerItem.Folder(name, members)
        }
        // For "recent" and "used" the engine already emits `snapshot.apps` in
        // the requested order, so the filtered `standalone` list is kept as-is.
        // For "alphabetical" we sort ourselves to be independent of the engine.
        val sortedApps = if (sortMode == "alphabetical") {
            standalone.sortedBy { normalizedLabels[it.packageName] ?: it.label.lowercase() }
        } else {
            standalone
        }
        sortedApps.forEach { result += DrawerItem.App(it) }
        return result
    }

    // Manual mode: honour the stored token order exactly as before.
    val result = mutableListOf<DrawerItem>()
    val used = mutableSetOf<String>()

    order.forEach { token ->
        when {
            token.startsWith("f:") -> {
                val name = token.removePrefix("f:")
                val members = folders[name]?.mapNotNull(byPackage::get).orEmpty()
                if (name in folders && members.isNotEmpty() && used.add(token)) {
                    result += DrawerItem.Folder(name, members)
                }
            }
            token.startsWith("a:") -> {
                val packageName = token.removePrefix("a:")
                val entry = standaloneByPackage[packageName]
                if (entry != null && used.add(token)) {
                    result += DrawerItem.App(entry)
                }
            }
        }
    }

    folders.keys.sortedBy { it.lowercase() }.forEach { name ->
        val token = "f:$name"
        val members = folders[name]?.mapNotNull(byPackage::get).orEmpty()
        if (token !in used && members.isNotEmpty()) {
            used += token
            result += DrawerItem.Folder(name, members)
        }
    }

    standalone
        .sortedBy { normalizedLabels[it.packageName] ?: it.label.lowercase() }
        .forEach { entry ->
            val token = "a:${entry.packageName}"
            if (token !in used) {
                used += token
                result += DrawerItem.App(entry)
            }
        }

    return result
}

private fun withoutMember(
    folders: Map<String, Set<String>>,
    packageName: String,
): Map<String, Set<String>> =
    folders.mapValues { (_, members) -> members - packageName }
        .filterValues { it.isNotEmpty() }

/**
 * Rebuilds the list with the item whose [draggedToken] is `a:<package>` or
 * `f:<name>` moved to [insertIndex] (an index into the WITHOUT-dragged list).
 * Returns [entries] unchanged when that item is not currently a top-level entry
 * (e.g. it lives inside a folder).
 */
private fun reorderDisplay(
    entries: List<DrawerItem>,
    draggedToken: String?,
    insertIndex: Int,
): List<DrawerItem> {
    if (draggedToken == null || insertIndex < 0) return entries
    val dragged = entries.firstOrNull { it.token == draggedToken } ?: return entries
    val without = entries.filter { it !== dragged }.toMutableList()
    without.add(insertIndex.coerceIn(0, without.size), dragged)
    return without
}

@Composable
fun AppDrawer(
    snapshot: Snapshot,
    gridState: LazyGridState,
    onClose: () -> Unit,
    onLaunch: (AppEntry) -> Unit,
    onLongPress: (AppEntry) -> Unit,
    onDrop: (DragSession, String?) -> Unit,
    onSearchSubmit: (String) -> Unit,
    onClearSearches: () -> Unit,
    onOpenLauncherOptions: () -> Unit,
    pasteMode: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val controller = LocalDragController.current
    val palette = LocalForgePalette.current
    val keyboard = LocalSoftwareKeyboardController.current
    val context = LocalContext.current
    val settings = snapshot.settings
    // Sorting applies only in manual mode; other modes are driven by the engine.
    val sortMode = settings.sortMode
    val manualMode = sortMode == "manual"

    var query by remember { mutableStateOf("") }
    var expandedFolder by remember { mutableStateOf<String?>(null) }
    var dragInsertIndex by remember { mutableStateOf(-1) }
    var editingDrawerFolder by remember { mutableStateOf<String?>(null) }
    var renamingDrawerFolder by remember { mutableStateOf<String?>(null) }

    // The list layout is shared (see DrawerLayoutStore) so an application that is
    // carried out of a home folder can be pasted into a drawer slot even though
    // the gesture belongs to the folder, not to this composable.
    LaunchedEffect(context) { DrawerLayoutStore.ensure(context) }
    val folders = DrawerLayoutStore.folders
    val order = DrawerLayoutStore.order

    val visibleApps = remember(snapshot.apps) { snapshot.apps.filter { it.visible } }
    val normalizedLabels = remember(visibleApps) {
        visibleApps.associate { it.packageName to it.label.lowercase() }
    }
    val fullEntries = remember(folders, order, visibleApps, normalizedLabels, sortMode) {
        buildEntries(folders, order, visibleApps, normalizedLabels, sortMode)
    }
    val entries = remember(query, fullEntries, visibleApps, normalizedLabels) {
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) fullEntries
        else visibleApps
            .filter { (normalizedLabels[it.packageName] ?: it.label.lowercase()).contains(needle) }
            .sortedBy { normalizedLabels[it.packageName] ?: it.label.lowercase() }
            .map { DrawerItem.App(it) }
    }

    // Publish the complete on-screen order so a drop that arrives from outside
    // this composable (an app carried out of a folder) can address a slot.
    LaunchedEffect(fullEntries) {
        DrawerLayoutStore.publishVisibleOrder(fullEntries.map { it.token })
    }

    // Icon warm-up, Launcher3 style: rasterise every glyph this list can draw
    // (off the main thread) before the user scrolls it into view, so binding an
    // icon is a plain bitmap blit and never a rasterisation.
    val density = LocalDensity.current
    val glyphPx = with(density) { settings.iconSize.dp.roundToPx() }
    // Folder tiles draw their previews at half this size; warm that size too.
    val folderGlyphPx = with(density) {
        (((settings.iconSize.dp - 2.dp) / 2).coerceAtLeast(12.dp)).roundToPx()
    }
    LaunchedEffect(visibleApps, settings.iconStyle, glyphPx, folderGlyphPx, palette.iconStroke) {
        val categories = visibleApps.map { it.category }.distinct()
        val tint = palette.iconStroke.toArgb()
        GlyphCache.prewarm(context, categories, settings.iconStyle, glyphPx, tint)
        GlyphCache.prewarm(context, categories, settings.iconStyle, folderGlyphPx, tint)
    }

    // One measurer for the whole grid (large cache), and a cell height measured
    // once. Every label is laid out through this cache, so a fling re-uses text
    // layouts instead of re-measuring each label it scrolls past.
    val measurer = rememberTextMeasurer(cacheSize = 512)
    val layoutDirection = LocalLayoutDirection.current
    val labelStyle = MaterialTheme.typography.labelSmall
    val labelHeightSource = remember(measurer, labelStyle, density) {
        measurer.measure(AnnotatedString("Ag"), labelStyle, maxLines = 1)
    }
    val labelHeight = with(density) { labelHeightSource.size.height.toDp() }
    val wellDp = settings.iconSize.dp + 18.dp
    val cellHeight = 4.dp + wellDp + (if (settings.drawerLabels) 6.dp + labelHeight else 0.dp) + 4.dp

    // Plain holders, deliberately not Compose state: the drawer slides in, so its
    // bounds change on every animation frame and writing them into state would
    // recompose the whole drawer — grid included — on each of those frames.
    val gridAnchor = remember { PositionHolder() }
    val sheetRect = remember { RectHolder() }

    // A drawer drag (app or folder) and an application carried out of a home
    // folder all reorder the same list, so they share one live preview.
    val draggingInDrawer = controller.active &&
        controller.draggingFromDrawer &&
        controller.screen == DragScreen.DRAWER
    val pastingFromFolder = controller.active &&
        controller.session?.source == DragSource.FOLDER &&
        controller.folderEscaped

    val draggedFolder = (controller.session?.payload as? DragPayload.DrawerFolder)?.name

    // In sorted modes the drawer must not be reorderable; only "manual" lets the
    // user move entries. Forcing `draggedToken` to null disables the live
    // preview and the insert-slot tracking in one place.
    val draggedToken = if (!manualMode) null else when {
        draggingInDrawer -> when (val payload = controller.session?.payload) {
            is DragPayload.App -> "a:${payload.packageName}"
            is DragPayload.DrawerFolder -> "f:${payload.name}"
            else -> null
        }
        pastingFromFolder -> controller.session?.packageName?.let { "a:$it" }
        else -> null
    }

    fun reorderLoopActive(): Boolean {
        val session = controller.session ?: return false
        if (draggedToken == null) return false
        val token = when (val payload = session.payload) {
            is DragPayload.App -> "a:${payload.packageName}"
            is DragPayload.Item -> payload.packageName?.let { "a:$it" }
            is DragPayload.DockEntry -> "a:${payload.packageName}"
            is DragPayload.DrawerFolder -> "f:${payload.name}"
        }
        if (token != draggedToken) return false
        return controller.folderEscaped ||
            (controller.draggingFromDrawer && controller.screen == DragScreen.DRAWER)
    }

    // displayEntries reorders live while dragging. The dragged cell renders
    // nearly-transparent, so all other cells visibly slide one slot to make
    // room — which is exactly "apps shift right, the gap fills".
    val displayEntries = remember(entries, draggedToken, dragInsertIndex) {
        reorderDisplay(entries, draggedToken, dragInsertIndex)
    }

    fun commitState(nextFolders: Map<String, Set<String>>, nextOrder: List<String>) {
        DrawerLayoutStore.commit(context, nextFolders, nextOrder)
    }

    /** Renames a drawer folder, moving both the member set and its list token. */
    fun renameDrawerFolder(old: String, raw: String) {
        val new = raw.trim()
        if (new.isBlank() || new == old || new in folders) return
        val members = folders[old] ?: return
        val updated = (folders - old) + (new to members)
        val nextOrder = order.map { if (it == "f:$old") "f:$new" else it }
        commitState(updated, nextOrder)
        if (expandedFolder == old) expandedFolder = new
    }

    /** Puts every member of a drawer folder back into the list, at its position. */
    fun dissolveDrawerFolder(name: String) {
        val members = folders[name] ?: return
        val token = "f:$name"
        val nextOrder = order.toMutableList()
        val at = nextOrder.indexOf(token)
        if (at >= 0) {
            nextOrder.removeAt(at)
            members.sorted().forEachIndexed { offset, packageName ->
                val memberToken = "a:$packageName"
                if (memberToken !in nextOrder) nextOrder.add(at + offset, memberToken)
            }
        }
        commitState(folders - name, nextOrder)
        if (expandedFolder == name) expandedFolder = null
    }

    // Reset dragInsertIndex when a drag begins; clear it on end.
    LaunchedEffect(draggedToken) {
        if (draggedToken != null) {
            val initial = fullEntries.indexOfFirst { it.token == draggedToken }
            dragInsertIndex = if (initial >= 0) initial else -1
        } else {
            dragInsertIndex = -1
        }
    }

    // Continuously recompute the live insert slot from the pointer position.
    LaunchedEffect(draggedToken, pastingFromFolder) {
        if (draggedToken == null || dragInsertIndex < 0) return@LaunchedEffect
        while (isActive && reorderLoopActive()) {
            // In paste mode the pointer can leave the drawer for the home screen
            // behind it; the drawer preview is frozen while it is out there.
            val sheet = sheetRect.rect
            val overSheet = !pastingFromFolder ||
                sheet.height <= 0f ||
                sheet.contains(controller.position)
            if (!overSheet) {
                delay(16)
                continue
            }
            val pointerInGrid = controller.position - gridAnchor.topLeft
            val visible = gridState.layoutInfo.visibleItemsInfo
            if (visible.isNotEmpty()) {
                val currentDisplay = reorderDisplay(entries, draggedToken, dragInsertIndex)
                val nearest = visible
                    .filter { it.index in currentDisplay.indices }
                    .filter { currentDisplay[it.index].token != draggedToken }
                    .minByOrNull { item ->
                        val dx = pointerInGrid.x - (item.offset.x + item.size.width / 2f)
                        val dy = pointerInGrid.y - (item.offset.y + item.size.height / 2f)
                        dx * dx + dy * dy
                    }
                if (nearest != null) {
                    val centerX = nearest.offset.x + nearest.size.width / 2f
                    val P = nearest.index + if (pointerInGrid.x >= centerX) 1 else 0
                    val newIdx = (if (P > dragInsertIndex) P - 1 else P)
                        .coerceIn(0, entries.size - 1)
                    if (newIdx != dragInsertIndex) dragInsertIndex = newIdx
                }
            }
            delay(16)
        }
    }

    fun insertionIndexAt(point: Offset): Int {
        val visible = gridState.layoutInfo.visibleItemsInfo
        if (visible.isEmpty()) return fullEntries.size
        val relative = point - gridAnchor.topLeft
        val nearest = visible.minByOrNull { item ->
            val dx = relative.x - (item.offset.x + item.size.width / 2f)
            val dy = relative.y - (item.offset.y + item.size.height / 2f)
            dx * dx + dy * dy
        } ?: return fullEntries.size
        val centerX = nearest.offset.x + nearest.size.width / 2f
        return nearest.index + if (relative.x >= centerX) 1 else 0
    }

    val currentOnDrop by rememberUpdatedState(onDrop)
    val handleDrawerDrop: (DragSession, String?) -> Unit = { session, key ->
        val packageName = session.packageName
        val fromDrawer = session.source == DragSource.DRAWER
        val folderName = key?.takeIf { it.startsWith("drawer_folder:") }?.removePrefix("drawer_folder:")
        val targetApp = key?.takeIf { it.startsWith("drawer_app:") }?.removePrefix("drawer_app:")
        val insertKey = key?.takeIf { it.startsWith("drawer_insert:") }
            ?.removePrefix("drawer_insert:")?.toIntOrNull()
        val baseOrder = fullEntries.map { it.token }

        // A folder dragged inside the drawer only changes the list order, and
        // only in manual mode — sorted modes must not let the user override the
        // computed order.
        if (draggedFolder != null) {
            if (manualMode) {
                val token = "f:$draggedFolder"
                val from = baseOrder.indexOf(token)
                if (from >= 0) {
                    val nextOrder = baseOrder.toMutableList()
                    nextOrder.removeAt(from)
                    // dragInsertIndex already refers to the list *without* the
                    // dragged folder; the raw pointer index does not.
                    val target = if (dragInsertIndex >= 0) {
                        dragInsertIndex
                    } else {
                        val raw = insertionIndexAt(controller.position)
                        if (raw > from) raw - 1 else raw
                    }.coerceIn(0, nextOrder.size)
                    nextOrder.add(target, token)
                    commitState(folders, nextOrder)
                }
            }
        } else when {
            packageName == null || !fromDrawer -> currentOnDrop(session, key)

            targetApp == packageName -> Unit

            folderName != null && folderName in folders -> {
                if (packageName !in folders[folderName].orEmpty()) {
                    val cleared = withoutMember(folders, packageName)
                    val updated = cleared + (folderName to (cleared[folderName].orEmpty() + packageName))
                    commitState(updated, baseOrder.filterNot { it == "a:$packageName" })
                }
            }

            folderName != null -> Unit

            insertKey != null || key == "drawer_grid" -> {
                // Reordering is only meaningful when the order is manual. In a
                // sorted mode the engine decides the position, so the drop is a
                // no-op — the item simply stays where it appears.
                if (manualMode) {
                    val isTopLevel = baseOrder.any { it == "a:$packageName" }
                    val index = if (isTopLevel && dragInsertIndex >= 0) {
                        dragInsertIndex.coerceIn(0, baseOrder.size)
                    } else {
                        (insertKey ?: insertionIndexAt(controller.position))
                            .coerceIn(0, baseOrder.size)
                    }
                    val nextOrder = baseOrder.toMutableList()
                    val oldIndex = nextOrder.indexOf("a:$packageName")
                    if (oldIndex >= 0) {
                        nextOrder.removeAt(oldIndex)
                        val target = if (isTopLevel && dragInsertIndex >= 0) {
                            dragInsertIndex.coerceIn(0, nextOrder.size)
                        } else {
                            if (oldIndex < index) index - 1 else index
                        }
                        nextOrder.add(target.coerceIn(0, nextOrder.size), "a:$packageName")
                    } else {
                        nextOrder.add(index.coerceIn(0, nextOrder.size), "a:$packageName")
                    }
                    commitState(withoutMember(folders, packageName), nextOrder)
                }
            }

            targetApp != null -> {
                val existing = folders.entries.firstOrNull { targetApp in it.value }?.key
                if (existing != null) {
                    if (packageName !in folders[existing].orEmpty()) {
                        val cleared = withoutMember(folders, packageName)
                        val updated = cleared + (existing to (cleared[existing].orEmpty() + packageName))
                        commitState(updated, baseOrder.filterNot { it == "a:$packageName" })
                    }
                } else {
                    val nextOrder = baseOrder.toMutableList()
                    nextOrder.remove("a:$packageName")
                    val targetIndex = nextOrder.indexOf("a:$targetApp")
                    if (targetIndex >= 0) {
                        val cleared = withoutMember(folders, packageName)
                        val folder = generateSequence("Folder") { previous ->
                            val suffix = previous.substringAfterLast(' ').toIntOrNull() ?: 1
                            "Folder ${suffix + 1}"
                        }.first { candidate -> candidate !in cleared }
                        nextOrder[targetIndex] = "f:$folder"
                        commitState(cleared + (folder to linkedSetOf(targetApp, packageName)), nextOrder)
                    }
                }
            }

            key != null && !key.startsWith("drawer_") -> {
                val cleared = withoutMember(folders, packageName)
                if (cleared != folders) commitState(cleared, baseOrder)
                currentOnDrop(session, key)
            }

            key == null -> currentOnDrop(session, key)
        }
    }

    val nestedScrollConnection = remember {
        object : NestedScrollConnection {
            var dragTotal = 0f
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y > 0 && gridState.firstVisibleItemIndex == 0 &&
                    gridState.firstVisibleItemScrollOffset == 0
                ) {
                    dragTotal += available.y
                    if (dragTotal > 52f) {
                        onClose()
                        dragTotal = 0f
                    }
                } else if (available.y < 0) dragTotal = 0f
                return Offset.Zero
            }
        }
    }

    // Auto-close the expanded folder if it no longer exists.
    LaunchedEffect(folders, expandedFolder) {
        if (expandedFolder != null && expandedFolder !in folders) expandedFolder = null
    }

    // While an application is being carried out of a folder the drawer opens as
    // a bottom sheet: the top of the home screen stays visible and droppable,
    // the sheet itself accepts the item as "put it back in the drawer here".
    //
    // The rect is tracked through a plain holder and published from a tight loop
    // instead of composition, so the sheet sliding in never recomposes the list.
    LaunchedEffect(pasteMode, controller.active) {
        if (!pasteMode || !controller.active) {
            controller.unregister("drawer_sheet")
            return@LaunchedEffect
        }
        var published: Rect? = null
        while (isActive && controller.active) {
            val current = sheetRect.rect
            if (current.width > 0f && current != published) {
                published = current
                controller.register("drawer_sheet", current)
            }
            delay(16)
        }
        controller.unregister("drawer_sheet")
    }
    DisposableEffect(controller) {
        onDispose { controller.unregister("drawer_sheet") }
    }

    Box(modifier = modifier.fillMaxSize()) {
        if (pasteMode) {
            Box(modifier = Modifier.fillMaxSize().background(palette.bg.copy(alpha = 0.45f)))
        }
        Column(
            modifier = (if (pasteMode) {
                Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.62f)
                    .align(Alignment.BottomCenter)
                    .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                    .border(
                        1.dp,
                        palette.border,
                        RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                    )
            } else {
                Modifier.fillMaxSize()
            })
                .background(palette.bg)
                .onGloballyPositioned { sheetRect.rect = it.boundsInWindow() }
                .nestedScroll(nestedScrollConnection),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 18.dp, end = 6.dp, top = 10.dp, bottom = 2.dp)
                    .pointerInput(Unit) {
                        var headerDragTotal = 0f
                        detectVerticalDragGestures(
                            onDragStart = { headerDragTotal = 0f },
                            onDragEnd = { headerDragTotal = 0f },
                            onDragCancel = { headerDragTotal = 0f },
                        ) { change, amount ->
                            headerDragTotal += amount
                            if (headerDragTotal > 48f) {
                                change.consume()
                                onClose()
                            }
                        }
                    },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        if (pasteMode) "Paste into the drawer" else "All apps",
                        color = palette.text,
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Text(
                        if (pasteMode) {
                            "Drop on a slot, a folder, or above on a home screen cell"
                        } else {
                            "${visibleApps.size} applications"
                        },
                        color = palette.textMuted,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                IconButton(onClick = onClose) {
                    Icon(Icons.Default.Close, contentDescription = "Close", tint = palette.textMuted)
                }
                TextButton(onClick = onOpenLauncherOptions) {
                    Text("Forge controls", color = palette.accent, style = MaterialTheme.typography.labelLarge)
                }
            }

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = {
                    Text("Search apps", color = palette.textMuted, style = MaterialTheme.typography.bodyMedium)
                },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = palette.textMuted) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Default.Close, contentDescription = "Clear", tint = palette.textMuted)
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
            )

            if (entries.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        if (query.isBlank()) "Nothing here" else "No matches",
                        color = palette.textMuted,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            } else {
                BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    val columns = settings.gridColumns.coerceIn(3, 7)
                    // Same formula the grid uses, so a label is measured against
                    // exactly the width it will be drawn in.
                    val cellWidth = (maxWidth - 24.dp - 4.dp * (columns - 1)) / columns
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(columns),
                        state = gridState,
                        modifier = Modifier
                            .fillMaxSize()
                            // Launcher3 clips the all-apps RecyclerView to its background
                            // in dispatchDraw; clipping here keeps overscroll from
                            // painting over the header.
                            .clipToBounds()
                            .onGloballyPositioned {
                                gridAnchor.topLeft = it.positionInWindow()
                            }
                            .then(
                                if (query.isBlank() && controller.active)
                                    Modifier.dropTarget(controller, "drawer_grid")
                                else Modifier
                            ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        itemsIndexed(
                            items = displayEntries,
                            key = { _, item -> item.token },
                            contentType = { _, item -> if (item is DrawerItem.Folder) "folder" else "app" },
                        ) { index, item ->
                            val zonesEnabled = query.isBlank()
                            when (item) {
                                is DrawerItem.Folder -> DrawerFolderCell(
                                    name = item.name,
                                    members = item.members,
                                    index = index,
                                    iconSize = settings.iconSize.dp,
                                    showLabel = settings.drawerLabels,
                                    iconStyle = settings.iconStyle,
                                    onOpen = { expandedFolder = item.name },
                                    onLongPress = { editingDrawerFolder = item.name },
                                    onDrop = handleDrawerDrop,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .then(
                                            if (draggedToken == item.token) Modifier.alpha(0.05f)
                                            else Modifier
                                        ),
                                    isDragging = controller.active,
                                    zonesEnabled = zonesEnabled,
                                )

                                is DrawerItem.App -> DrawerCell(
                                    entry = item.entry,
                                    index = index,
                                    iconSize = settings.iconSize.dp,
                                    cellWidth = cellWidth,
                                    cellHeight = cellHeight,
                                    measurer = measurer,
                                    layoutDirection = layoutDirection,
                                    showLabel = settings.drawerLabels,
                                    iconStyle = settings.iconStyle,
                                    onLaunch = onLaunch,
                                    onLongPress = onLongPress,
                                    onDrop = handleDrawerDrop,
                                    isDragging = controller.active,
                                    zonesEnabled = zonesEnabled,
                                    modifier = if (draggedToken == item.token) {
                                        Modifier.fillMaxWidth().alpha(0.05f)
                                    } else {
                                        Modifier.fillMaxWidth()
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }

        // In-composition folder panel (replaces AlertDialog). Kept alive during
        // drags so the child's gesture continues uninterrupted.
        expandedFolder?.let { name ->
            val members = visibleApps.filter { it.packageName in folders[name].orEmpty() }
            val isDraggingThisFoldersChild = controller.active &&
                controller.draggingFromDrawer &&
                controller.screen == DragScreen.DRAWER &&
                controller.session?.packageName?.let { folders[name]?.contains(it) } == true
            val panelAlpha by animateFloatAsState(
                targetValue = if (isDraggingThisFoldersChild) 0.35f else 1f,
                label = "folder-panel-alpha",
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(palette.bg.copy(alpha = 0.55f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { expandedFolder = null },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth(0.9f)
                        .fillMaxHeight(0.72f)
                        .alpha(panelAlpha)
                        .clip(RoundedCornerShape(20.dp))
                        .background(palette.surfaceHigh)
                        .border(1.dp, palette.border, RoundedCornerShape(20.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        )
                        .then(
                            if (!isDraggingThisFoldersChild)
                                Modifier.dropTarget(controller, "drawer_folder:$name")
                            else Modifier
                        )
                        .padding(16.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            name,
                            color = palette.text,
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = { expandedFolder = null }) {
                            Icon(Icons.Default.Close, contentDescription = "Close", tint = palette.textMuted)
                        }
                    }
                    if (members.isEmpty()) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("Drag apps here to add them", color = palette.textMuted)
                        }
                    } else {
                        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                            val columns = settings.gridColumns.coerceIn(3, 7)
                            val cellWidth = (maxWidth - 4.dp * (columns - 1)) / columns
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(columns),
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                itemsIndexed(
                                    items = members,
                                    key = { _, entry -> entry.packageName },
                                    contentType = { _, _ -> "app" },
                                ) { _, entry ->
                                    DrawerCell(
                                        entry = entry,
                                        index = -1,
                                        iconSize = settings.iconSize.dp,
                                        cellWidth = cellWidth,
                                        cellHeight = cellHeight,
                                        measurer = measurer,
                                        layoutDirection = layoutDirection,
                                        showLabel = settings.drawerLabels,
                                        iconStyle = settings.iconStyle,
                                        onLaunch = onLaunch,
                                        onLongPress = onLongPress,
                                        onDrop = handleDrawerDrop,
                                        isDragging = controller.active,
                                        zonesEnabled = false,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // --- Drawer folder menu (long press) ---------------------------------

    editingDrawerFolder?.let { name ->
        DrawerFolderDialog(
            name = name,
            memberCount = folders[name]?.size ?: 0,
            onOpen = {
                expandedFolder = name
                editingDrawerFolder = null
            },
            onRename = {
                renamingDrawerFolder = name
                editingDrawerFolder = null
            },
            onRemove = {
                dissolveDrawerFolder(name)
                editingDrawerFolder = null
            },
            onDismiss = { editingDrawerFolder = null },
        )
    }

    renamingDrawerFolder?.let { name ->
        TextInputDialog(
            title = "Rename folder",
            initial = name,
            label = "Folder name",
            onConfirm = { renameDrawerFolder(name, it) },
            onDismiss = { renamingDrawerFolder = null },
        )
    }
}

/** Long-press menu for a folder that lives in the application drawer. */
@Composable
private fun DrawerFolderDialog(
    name: String,
    memberCount: Int,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalForgePalette.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(name) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "$memberCount applications",
                    color = palette.textMuted,
                    style = MaterialTheme.typography.bodySmall,
                )
                TextButton(onClick = onOpen) { Text("Open folder", color = palette.accent) }
                TextButton(onClick = onRename) { Text("Rename folder", color = palette.accent) }
                TextButton(onClick = onRemove) {
                    Text("Remove folder", color = palette.danger)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close", color = palette.textMuted) }
        },
        containerColor = palette.surfaceHigh,
        titleContentColor = palette.text,
        textContentColor = palette.textMuted,
    )
}

private fun Modifier.drawerDropZones(
    controller: DragController,
    index: Int,
    centerKey: String,
    zonesEnabled: Boolean,
    isDragging: Boolean,
): Modifier = composed {
    if (!isDragging) return@composed this

    val beforeKey = "drawer_insert:$index"
    val afterKey = "drawer_insert:${index + 1}"
    DisposableEffect(controller, index, centerKey, zonesEnabled) {
        onDispose {
            controller.unregister(centerKey)
            if (zonesEnabled) {
                controller.unregister(beforeKey)
                controller.unregister(afterKey)
            }
        }
    }
    onGloballyPositioned { coords ->
        val bounds = coords.boundsInWindow()
        if (!zonesEnabled) {
            controller.register(centerKey, bounds)
        } else {
            val edge = bounds.width * 0.28f
            val left = bounds.left
            val right = bounds.right
            controller.register(beforeKey, Rect(left, bounds.top, left + edge, bounds.bottom))
            controller.register(centerKey, Rect(left + edge, bounds.top, right - edge, bounds.bottom))
            controller.register(afterKey, Rect(right - edge, bounds.top, right, bounds.bottom))
        }
    }
}

@Composable
private fun DrawerFolderCell(
    name: String,
    members: List<AppEntry>,
    index: Int,
    iconSize: Dp,
    showLabel: Boolean,
    iconStyle: String,
    onOpen: () -> Unit,
    onLongPress: () -> Unit,
    onDrop: (DragSession, String?) -> Unit,
    modifier: Modifier = Modifier,
    isDragging: Boolean,
    zonesEnabled: Boolean,
) {
    val controller = LocalDragController.current
    val palette = LocalForgePalette.current
    val currentOnOpen by rememberUpdatedState(onOpen)
    val currentOnLongPress by rememberUpdatedState(onLongPress)
    val currentOnDrop by rememberUpdatedState(onDrop)

    val isHoveredCenter = isDragging &&
        controller.screen == DragScreen.DRAWER &&
        controller.currentTarget == "drawer_folder:$name"

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .fillMaxWidth()
            .drawerDropZones(
                controller = controller,
                index = index,
                centerKey = "drawer_folder:$name",
                zonesEnabled = zonesEnabled,
                isDragging = isDragging,
            )
            .clip(RoundedCornerShape(16.dp))
            .then(
                if (isHoveredCenter) Modifier.border(2.dp, palette.accent, RoundedCornerShape(16.dp))
                else Modifier
            )
            // Long press and release opens the folder's menu; long press and move
            // drags the whole folder to another slot of the drawer.
            .tapDragGestures(
                controller = controller,
                source = DragSource.DRAWER,
                payload = { DragPayload.DrawerFolder(name = name, label = name) },
                onDrop = { session, key -> currentOnDrop(session, key) },
                onTap = { currentOnOpen() },
                onLongPress = { currentOnLongPress() },
            )
            .padding(vertical = 8.dp, horizontal = 2.dp),
    ) {
        Box(
            modifier = Modifier
                .size(iconSize + 18.dp)
                // Launcher3's BubbleTextView draws its icon well as plain paint:
                // a rounded rect in one draw pass, with no clip layer and no
                // background node per cell.
                .drawBehind {
                    drawRoundRect(
                        color = palette.surface,
                        cornerRadius = CornerRadius(16.dp.toPx(), 16.dp.toPx()),
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            val previews = members.take(4)
            if (previews.isEmpty()) {
                Text("+", color = palette.accent, style = MaterialTheme.typography.headlineSmall)
            } else {
                Column(
                    modifier = Modifier.padding(7.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    previews.chunked(2).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            row.forEach { app ->
                                PackageIcon(
                                    packageName = app.packageName,
                                    category = app.category,
                                    style = iconStyle,
                                    tint = palette.iconStroke,
                                    size = ((iconSize + 18.dp - 20.dp) / 2).coerceAtLeast(12.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
        if (showLabel) {
            Text(
                text = name,
                color = palette.textMuted,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 6.dp, start = 2.dp, end = 2.dp),
            )
        }
    }
}

@Composable
private fun DrawerCell(
    entry: AppEntry,
    index: Int,
    iconSize: Dp,
    cellWidth: Dp,
    cellHeight: Dp,
    measurer: TextMeasurer,
    layoutDirection: LayoutDirection,
    showLabel: Boolean,
    iconStyle: String,
    onLaunch: (AppEntry) -> Unit,
    onLongPress: (AppEntry) -> Unit,
    onDrop: (DragSession, String?) -> Unit,
    isDragging: Boolean,
    zonesEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val controller = LocalDragController.current
    val palette = LocalForgePalette.current
    val density = LocalDensity.current
    val context = LocalContext.current

    val currentOnLaunch by rememberUpdatedState(onLaunch)
    val currentOnLongPress by rememberUpdatedState(onLongPress)
    val currentOnDrop by rememberUpdatedState(onDrop)

    val payload = remember(entry) {
        {
            DragPayload.App(
                packageName = entry.packageName,
                label = entry.label,
                category = entry.category,
            )
        }
    }

    val isHoveredCenter = isDragging &&
        controller.screen == DragScreen.DRAWER &&
        controller.session?.packageName != entry.packageName &&
        controller.currentTarget == "drawer_app:${entry.packageName}"

    // Everything below is pre-resolved at composition so drawing a cell is nothing
    // but blits and one cached text layout. Launcher3's BubbleTextView does the
    // same thing: it owns its icon bitmap and a StaticLayout for the label, so a
    // fast fling binds data instead of building a small view tree per app.
    val config = LocalAppIcons.current[entry.packageName]
    val glyphKey = config?.iconKey ?: entry.category
    val glyphStyle = (config?.style ?: iconStyle).let { if (it == "original") "linear" else it }
    val glyphTint = if (config != null && config.fgColor.isNotBlank()) {
        parseColor(config.fgColor, palette.iconStroke)
    } else {
        palette.iconStroke
    }
    val iconPx = with(density) { iconSize.roundToPx() }
    val glyphTintArgb = glyphTint.toArgb()
    var glyph by remember(glyphKey, glyphStyle, iconPx, glyphTintArgb) {
        mutableStateOf(GlyphCache.peek(glyphKey, glyphStyle, iconPx, glyphTintArgb))
    }
    LaunchedEffect(glyphKey, glyphStyle, iconPx, glyphTintArgb) {
        if (glyph == null) {
            glyph = GlyphCache.load(context, glyphKey, glyphStyle, iconPx, glyphTintArgb)
        }
    }

    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = palette.textMuted)
    val labelWidthPx = with(density) { (cellWidth - 4.dp).roundToPx() }.coerceAtLeast(1)
    val label = remember(entry.label, labelWidthPx, labelStyle) {
        measurer.measure(
            text = AnnotatedString(entry.label),
            style = labelStyle,
            overflow = TextOverflow.Ellipsis,
            maxLines = 1,
            constraints = Constraints(maxWidth = labelWidthPx),
            layoutDirection = layoutDirection,
        )
    }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(cellHeight)
            .drawerDropZones(
                controller = controller,
                index = index,
                centerKey = "drawer_app:${entry.packageName}",
                zonesEnabled = zonesEnabled && index >= 0,
                isDragging = isDragging,
            )
            .tapDragGestures(
                controller = controller,
                source = DragSource.DRAWER,
                payload = payload,
                onDrop = { s, k -> currentOnDrop(s, k) },
                onTap = { currentOnLaunch(entry) },
                onLongPress = { currentOnLongPress(entry) },
            )
            .semantics {
                contentDescription = entry.label
                role = Role.Button
            },
    ) {
        val top = 4.dp.toPx()
        val wellPx = (iconSize + 18.dp).toPx()
        val wellLeft = (size.width - wellPx) / 2f
        val corner = CornerRadius(16.dp.toPx(), 16.dp.toPx())
        drawRoundRect(
            color = palette.surface,
            topLeft = Offset(wellLeft, top),
            size = Size(wellPx, wellPx),
            cornerRadius = corner,
        )
        if (isHoveredCenter) {
            drawRoundRect(
                color = palette.accent,
                topLeft = Offset(wellLeft, top),
                size = Size(wellPx, wellPx),
                cornerRadius = corner,
                style = Stroke(width = 2.dp.toPx()),
            )
        }
        glyph?.let { bitmap ->
            // Draw the bitmap 1:1 with its own pixel size: scaling it here would
            // re-introduce filtering work on every frame.
            val glyphPx = iconSize.roundToPx()
            drawImage(
                image = bitmap,
                dstOffset = IntOffset(
                    ((size.width - glyphPx) / 2f).toInt(),
                    (top + (wellPx - glyphPx) / 2f).toInt(),
                ),
                dstSize = IntSize(glyphPx, glyphPx),
            )
        }
        if (entry.hasTimer) {
            drawCircle(
                color = if (entry.restricted) palette.danger else palette.accent,
                radius = 3.5.dp.toPx(),
                center = Offset(wellLeft + wellPx - 6.dp.toPx(), top + 6.dp.toPx()),
            )
        }
        if (showLabel) {
            drawText(
                textLayoutResult = label,
                topLeft = Offset(
                    ((size.width - label.size.width) / 2f).coerceAtLeast(0f),
                    top + wellPx + 6.dp.toPx(),
                ),
            )
        }
    }
}
