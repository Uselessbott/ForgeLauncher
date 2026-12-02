package dev.forge.launcher.ui

import android.content.Context
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.forge.launcher.core.AppEntry
import dev.forge.launcher.core.HomeItem
import dev.forge.launcher.core.Snapshot
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.json.JSONArray

/**
 * Per-folder icon order.
 *
 * The engine stores folder children as a set (every child row sits at cell 0,0),
 * so the *position inside* a folder is a presentation concern and lives here: one
 * ordered package list per folder id, persisted in SharedPreferences and observed
 * through a [mutableStateMapOf] so a reorder recomposes instantly.
 *
 * The order is always reconciled against the children the engine reports, so an
 * uninstalled or relocated application can never leave a hole behind.
 */
object FolderOrder {
    private const val PREFS = "forge_folder_order"
    private val cache = mutableStateMapOf<Long, List<String>>()
    private val loaded = mutableSetOf<Long>()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Reads a folder's stored order once; safe to call from composition. */
    fun load(context: Context, folderId: Long) {
        if (folderId in loaded) return
        loaded += folderId
        val stored = try {
            val raw = prefs(context).getString(folderId.toString(), null)
            if (raw.isNullOrBlank()) {
                emptyList()
            } else {
                val array = JSONArray(raw)
                (0 until array.length()).mapNotNull { index ->
                    array.optString(index).takeIf { it.isNotBlank() }
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
        cache[folderId] = stored
    }

    /** The children of [folderId] in their stored (or default) order. */
    fun ordered(context: Context, folderId: Long, children: List<HomeItem>): List<HomeItem> {
        val stored = cache[folderId].orEmpty()
        if (stored.isEmpty()) return children.sortedBy { it.id }
        val byPackage = children.mapNotNull { child ->
            child.packageName?.let { it to child }
        }.toMap()
        val placed = mutableSetOf<String>()
        val result = ArrayList<HomeItem>(children.size)
        stored.forEach { packageName ->
            val child = byPackage[packageName] ?: return@forEach
            if (placed.add(packageName)) result += child
        }
        children.sortedBy { it.id }.forEach { child ->
            val packageName = child.packageName
            if (packageName == null || packageName !in placed) {
                result += child
                if (packageName != null) placed += packageName
            }
        }
        return result
    }

    fun save(context: Context, folderId: Long, packages: List<String>) {
        val cleaned = packages.filter { it.isNotBlank() }.distinct()
        cache[folderId] = cleaned
        loaded += folderId
        prefs(context).edit().putString(folderId.toString(), JSONArray(cleaned).toString()).apply()
    }

    /** Moves [packageName] so that it ends up at [index] of [packages]. */
    fun moveTo(
        context: Context,
        folderId: Long,
        packages: List<String>,
        packageName: String,
        index: Int,
    ) {
        val list = packages.toMutableList()
        val from = list.indexOf(packageName)
        if (from < 0) return
        list.removeAt(from)
        list.add(index.coerceIn(0, list.size), packageName)
        save(context, folderId, list)
    }

    /** Inserts [packageName] at [index], pushing the icons from there on right. */
    fun insert(
        context: Context,
        folderId: Long,
        packages: List<String>,
        packageName: String,
        index: Int,
    ) {
        val list = packages.toMutableList()
        list.remove(packageName)
        list.add(index.coerceIn(0, list.size), packageName)
        save(context, folderId, list)
    }

    fun drop(context: Context, folderId: Long, packageName: String) {
        val current = cache[folderId].orEmpty()
        if (packageName in current) save(context, folderId, current - packageName)
    }

    fun clear(context: Context, folderId: Long) {
        cache[folderId] = emptyList()
        loaded += folderId
        prefs(context).edit().remove(folderId.toString()).apply()
    }
}

/**
 * Rebuilds the folder list with the child [draggedId] moved to [insertIndex]
 * (an index into the list *without* that child).
 */
private fun reorderFolderDisplay(
    children: List<HomeItem>,
    draggedId: Long?,
    insertIndex: Int,
): List<HomeItem> {
    if (draggedId == null || insertIndex < 0) return children
    val dragged = children.firstOrNull { it.id == draggedId } ?: return children
    val without = children.filter { it.id != draggedId }.toMutableList()
    without.add(insertIndex.coerceIn(0, without.size), dragged)
    return without
}

/**
 * An open home-screen folder.
 *
 * It is deliberately a twin of the application drawer: full screen, the same
 * header, the same search field, the same labelled icon grid, the same long-press
 * menu and the same drag behaviour. Dragging an icon into the header carries it
 * out of the folder, which hands the drag to the launcher (the drawer opens in
 * paste mode so it can be dropped anywhere).
 */
@Composable
fun FolderOverlay(
    folder: HomeItem,
    snapshot: Snapshot,
    onDismiss: () -> Unit,
    onLaunch: (String) -> Unit,
    onChildMenu: (HomeItem) -> Unit,
    onEditFolder: () -> Unit,
    onDrop: (DragSession, String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    HomeFolderLabels.load(context)
    val controller = LocalDragController.current
    val palette = LocalForgePalette.current
    val density = LocalDensity.current
    val keyboard = LocalSoftwareKeyboardController.current
    val settings = snapshot.settings

    // A limited application is hidden here as well, so it vanishes from the
    // folder until its reset time and then comes back in its stored slot.
    val children = snapshot.childrenOf(folder.id)
        .filter { !snapshot.isRestricted(it.packageName) }
    val childIds = children.map { it.id }.sorted()
    LaunchedEffect(folder.id, childIds) { FolderOrder.load(context, folder.id) }
    val ordered = FolderOrder.ordered(context, folder.id, children)

    var query by remember(folder.id) { mutableStateOf("") }
    val gridState = rememberLazyGridState()
    var gridOrigin by remember(folder.id) { mutableStateOf(Offset.Zero) }
    var gridBounds by remember(folder.id) { mutableStateOf(Rect.Zero) }
    var panelBounds by remember(folder.id) { mutableStateOf(Rect.Zero) }
    var dragInsertIndex by remember(folder.id) { mutableStateOf(-1) }

    val label = HomeFolderLabels.labelFor(folder.id)
    val entryLabels = remember(children, snapshot.apps) {
        val labels = HashMap<Long, String>(children.size)
        children.forEach { child ->
            labels[child.id] = child.packageName
                ?.let { snapshot.appFor(it)?.label }
                ?: child.widget?.replaceFirstChar { it.uppercase() }
                ?: "Item"
        }
        labels
    }

    val session = controller.session
    val draggingHere = session != null &&
        session.source == DragSource.FOLDER &&
        session.sourceFolderId == folder.id
    val draggedChildId = if (draggingHere) session?.sourceItemId else null
    val escaped = draggingHere && controller.folderEscaped

    val panelAlpha by animateFloatAsState(
        targetValue = if (escaped) 0f else 1f,
        animationSpec = tween(160),
        label = "folder-panel-alpha",
    )

    // Dragging a child up into the header carries it out of the folder.
    LaunchedEffect(draggedChildId, panelBounds) {
        if (draggedChildId == null || panelBounds.height <= 0f) return@LaunchedEffect
        val zone = with(density) { 118.dp.toPx() }
        while (isActive && controller.active) {
            if (!controller.folderEscaped && controller.position.y < panelBounds.top + zone) {
                controller.markFolderEscaped()
            }
            delay(16)
        }
    }

    val filtered = remember(query, ordered, entryLabels) {
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) {
            ordered
        } else {
            ordered.filter { (entryLabels[it.id] ?: "").lowercase().contains(needle) }
        }
    }
    val display = remember(filtered, draggedChildId, dragInsertIndex) {
        reorderFolderDisplay(filtered, draggedChildId, dragInsertIndex)
    }

    // Live insertion slot, exactly like the drawer: the nearest icon decides
    // whether the carried one goes before or after it.
    LaunchedEffect(draggedChildId, gridOrigin, escaped) {
        if (draggedChildId == null) {
            dragInsertIndex = -1
            return@LaunchedEffect
        }
        while (isActive && controller.active) {
            if (!controller.folderEscaped) {
                val relative = controller.position - gridOrigin
                val visible = gridState.layoutInfo.visibleItemsInfo
                if (visible.isNotEmpty()) {
                    val currentDisplay =
                        reorderFolderDisplay(filtered, draggedChildId, dragInsertIndex)
                    val nearest = visible
                        .filter { it.index in currentDisplay.indices }
                        .filter { currentDisplay[it.index].id != draggedChildId }
                        .minByOrNull { item ->
                            val dx = relative.x - (item.offset.x + item.size.width / 2f)
                            val dy = relative.y - (item.offset.y + item.size.height / 2f)
                            dx * dx + dy * dy
                        }
                    if (nearest != null) {
                        val centerX = nearest.offset.x + nearest.size.width / 2f
                        val position = nearest.index + if (relative.x >= centerX) 1 else 0
                        val next = (if (position > dragInsertIndex) position - 1 else position)
                            .coerceIn(0, filtered.size - 1)
                        if (next != dragInsertIndex) dragInsertIndex = next
                    }
                }
            }
            delay(16)
        }
    }

    // Scroll the grid while a child is held near the top or bottom edge.
    LaunchedEffect(draggedChildId, gridBounds) {
        if (draggedChildId == null || gridBounds.height <= 0f) return@LaunchedEffect
        val threshold = with(density) { 64.dp.toPx() }
        val step = with(density) { 10.dp.toPx() }
        while (isActive && controller.active) {
            if (!controller.folderEscaped) {
                val y = controller.position.y
                val topEdge = gridBounds.top + threshold
                val bottomEdge = gridBounds.bottom - threshold
                val delta = when {
                    y < topEdge && gridState.canScrollBackward ->
                        -step * ((topEdge - y) / threshold).coerceIn(0.2f, 2.2f)
                    y > bottomEdge && gridState.canScrollForward ->
                        step * ((y - bottomEdge) / threshold).coerceIn(0.2f, 2.2f)
                    else -> 0f
                }
                if (delta != 0f) gridState.scrollBy(delta)
            }
            delay(16)
        }
    }

    // Drops that land on this folder's grid carry the slot the user saw.
    val childDrop: (DragSession, String?) -> Unit = { dragged, key ->
        val target = folderBoardTarget(key)
        if (target != null && target.first == folder.id && !controller.folderEscaped) {
            val fallback = ordered.indexOfFirst { it.id == dragged.sourceItemId }
            val index = if (dragInsertIndex >= 0) {
                dragInsertIndex
            } else {
                fallback.coerceAtLeast(0)
            }
            onDrop(dragged, "$key:$index")
        } else {
            onDrop(dragged, key)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .alpha(panelAlpha)
            .background(palette.bg)
            .onGloballyPositioned { panelBounds = it.boundsInWindow() },
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 18.dp, end = 6.dp, top = 10.dp, bottom = 2.dp)
                    .pointerInput(folder.id) {
                        // Swipe the header down to close the folder, like the drawer.
                        var total = 0f
                        detectVerticalDragGestures(
                            onDragStart = { total = 0f },
                            onDragEnd = { total = 0f },
                            onDragCancel = { total = 0f },
                        ) { change, amount ->
                            total += amount
                            if (total > 48f) {
                                change.consume()
                                onDismiss()
                            }
                        }
                    },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = label,
                        color = palette.text,
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Text(
                        text = "${children.size} applications · drag one up to move it out",
                        color = palette.textMuted,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Close folder", tint = palette.textMuted)
                }
                TextButton(onClick = onEditFolder) {
                    Text("Edit", color = palette.accent, style = MaterialTheme.typography.labelLarge)
                }
            }

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = {
                    Text("Search this folder", color = palette.textMuted, style = MaterialTheme.typography.bodyMedium)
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

            if (display.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        if (query.isBlank()) "Empty folder" else "No matches",
                        color = palette.textMuted,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(settings.gridColumns.coerceIn(3, 7)),
                    state = gridState,
                    modifier = Modifier
                        .fillMaxSize()
                        .onGloballyPositioned {
                            gridOrigin = it.positionInWindow()
                            gridBounds = it.boundsInWindow()
                        }
                        .then(
                            if (query.isBlank()) {
                                Modifier.dropTarget(controller, folderBoardKey(folder.id))
                            } else {
                                Modifier
                            }
                        ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    itemsIndexed(
                        items = display,
                        key = { _, child -> child.id },
                        contentType = { _, _ -> "app" },
                    ) { _, child ->
                        FolderAppCell(
                            child = child,
                            entry = child.packageName?.let { snapshot.appFor(it) },
                            controller = controller,
                            folderId = folder.id,
                            iconSize = settings.iconSize.dp,
                            showLabel = settings.drawerLabels,
                            iconStyle = settings.iconStyle,
                            onLaunch = { child.packageName?.let(onLaunch) ?: onChildMenu(child) },
                            onLongPress = { onChildMenu(child) },
                            onDrop = childDrop,
                            modifier = Modifier.alpha(
                                if (child.id == draggedChildId) 0.05f else 1f
                            ),
                        )
                    }
                }
            }
        }
    }
}

/** One icon inside an open folder: the drawer cell, without the drop zones. */
@Composable
private fun FolderAppCell(
    child: HomeItem,
    entry: AppEntry?,
    controller: DragController,
    folderId: Long,
    iconSize: Dp,
    showLabel: Boolean,
    iconStyle: String,
    onLaunch: () -> Unit,
    onLongPress: () -> Unit,
    onDrop: (DragSession, String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalForgePalette.current
    val density = LocalDensity.current
    val ghost = with(density) { (iconSize + 18.dp).toPx() }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .tapDragGestures(
                controller = controller,
                source = DragSource.FOLDER,
                sourceItemId = child.id,
                sourceFolderId = folderId,
                sourcePageId = child.pageId,
                ghostSize = { ghost to ghost },
                payload = {
                    DragPayload.Item(
                        id = child.id,
                        packageName = child.packageName,
                        label = entry?.label ?: child.packageName ?: "Item",
                        category = entry?.category ?: "app",
                        widget = child.widget,
                        kind = child.kind,
                        spanX = 1,
                        spanY = 1,
                    )
                },
                onDrop = onDrop,
                onTap = onLaunch,
                onLongPress = onLongPress,
            )
            .padding(vertical = 8.dp, horizontal = 2.dp),
    ) {
        Box(
            modifier = Modifier
                .size(iconSize + 18.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(palette.surface),
            contentAlignment = Alignment.Center,
        ) {
            if (entry != null) {
                PackageIcon(
                    packageName = entry.packageName,
                    category = entry.category,
                    style = iconStyle,
                    tint = palette.iconStroke,
                    size = iconSize,
                )
                if (entry.hasTimer) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(5.dp)
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(if (entry.restricted) palette.danger else palette.accent),
                    )
                }
            } else {
                CategoryGlyph(category = "app", tint = palette.iconStroke, size = iconSize)
            }
        }
        if (showLabel) {
            Text(
                text = entry?.label ?: child.packageName ?: "Item",
                color = palette.textMuted,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 6.dp, start = 2.dp, end = 2.dp),
            )
        }
    }
}

/** Long-press / Edit menu for one home-screen folder. */
@Composable
fun FolderEditDialog(
    label: String,
    childCount: Int,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalForgePalette.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(label) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "$childCount applications in this folder",
                    color = palette.textMuted,
                    style = MaterialTheme.typography.bodySmall,
                )
                TextButton(onClick = onOpen) { Text("Open folder", color = palette.accent) }
                TextButton(onClick = onRename) { Text("Rename folder", color = palette.accent) }
                TextButton(onClick = onRemove) { Text("Remove folder", color = palette.danger) }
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
