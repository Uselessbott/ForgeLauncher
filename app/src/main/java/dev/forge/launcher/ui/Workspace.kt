package dev.forge.launcher.ui

import android.content.Context
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import dev.forge.launcher.core.AppEntry
import dev.forge.launcher.core.ChecklistItem
import dev.forge.launcher.core.Habit
import dev.forge.launcher.core.HomeItem
import dev.forge.launcher.core.Reminder
import dev.forge.launcher.core.Settings
import dev.forge.launcher.core.Snapshot
import dev.forge.launcher.platform.AndroidAppWidgets

private val RowHeight = 84.dp
private val CellGap = 8.dp
private val PagePadding = 12.dp

/**
 * Rows a page may reveal *below* its content while something is being dragged,
 * so an icon can be moved further down. The page stops growing at
 * [MaxGridRows], which keeps a page from becoming an endless canvas.
 */
private const val DragExtraRows = 6
private const val MaxGridRows = 24

fun cellGhostSize(cellWidth: Dp, spanX: Int, spanY: Int): Pair<Dp, Dp> {
    val w = cellWidth * spanX + CellGap * (spanX - 1)
    val h = RowHeight * spanY + CellGap * (spanY - 1)
    return w to h
}

/**
 * Local folder labels for home-screen folders.
 *
 * `HomeItem` has no label field and `ForgeRepo` has no rename API, so folder
 * names live here, keyed by the folder's stable home-item id. Reads go through
 * a [androidx.compose.runtime.mutableStateMapOf] so `FolderCell` and
 * `FolderOverlay` recompose the moment a name is set.
 */
object HomeFolderLabels {
    private const val PREFS = "forge_home_folder_labels"
    private val cache = androidx.compose.runtime.mutableStateMapOf<Long, String>()
    private var loaded = false

    fun load(context: Context) {
        if (loaded) return
        loaded = true
        try {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            prefs.all.forEach { (k, v) ->
                val id = k.toLongOrNull() ?: return@forEach
                if (v is String && v.isNotBlank()) cache[id] = v
            }
        } catch (_: Exception) {
            // A broken prefs file just means no custom labels.
        }
    }

    fun labelFor(id: Long, fallback: String = "Folder"): String =
        cache[id]?.takeIf { it.isNotBlank() } ?: fallback

    fun set(context: Context, id: Long, label: String) {
        val trimmed = label.trim()
        if (trimmed.isBlank()) {
            cache.remove(id)
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .remove(id.toString()).apply()
        } else {
            cache[id] = trimmed
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(id.toString(), trimmed).apply()
        }
    }

    fun remove(context: Context, id: Long) {
        cache.remove(id)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(id.toString()).apply()
    }
}

class WorkspaceActions(
    val onLaunch: (String) -> Unit,
    val onToggleTask: (Long) -> Unit,
    val onAddTask: (String) -> Unit,
    val onRenameTask: (ChecklistItem) -> Unit,
    val onDeleteTask: (Long) -> Unit,
    val onClearTasks: () -> Unit,
    val onToggleHabit: (Long) -> Unit,
    val onAddHabit: (String) -> Unit,
    val onRenameHabit: (Habit) -> Unit,
    val onDeleteHabit: (Long) -> Unit,
    val onToggleReminder: (Long, Boolean) -> Unit,
    val onEditReminder: (Reminder) -> Unit,
    val onAddReminder: () -> Unit,
)

@Composable
fun WorkspaceGrid(
    pageId: Long,
    items: List<HomeItem>,
    snapshot: Snapshot,
    editing: Boolean,
    actions: WorkspaceActions,
    onItemMenu: (HomeItem) -> Unit,
    onRemoveItem: (HomeItem) -> Unit,
    onOpenFolder: (HomeItem) -> Unit,
    onLongPressEmpty: () -> Unit,
    onDrop: (DragSession, String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val controller = LocalDragController.current
    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val columns = snapshot.settings.workspaceColumns
    val scrollState = rememberScrollState()
    var selectedItemId by remember(pageId) { mutableStateOf<Long?>(null) }

    LaunchedEffect(editing) {
        if (!editing) selectedItemId = null
    }

    DisposableEffect(controller, pageId) {
        onDispose { controller.unregister("page:$pageId") }
    }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val cellWidth = (maxWidth - PagePadding * 2 - CellGap * (columns - 1)) / columns
        // How many whole rows fit on screen. The page never renders more than
        // that unless it actually holds something below, so a page with a single
        // clock cannot be scrolled at all.
        val rowsFitting = (maxHeight - PagePadding * 2 + CellGap) / (RowHeight + CellGap)
        val minRows = if (rowsFitting.isFinite()) {
            rowsFitting.toInt().coerceAtLeast(1)
        } else {
            4
        }
        val usedRows = items.maxOfOrNull { it.cellY + it.spanY } ?: 0
        val baseRows = maxOf(minRows, usedRows)
        // While an item is being dragged the page may grow a few rows below the
        // content, but only up to [MaxGridRows] rows in total.
        val contentRows = if (controller.active) {
            minOf(baseRows + DragExtraRows, maxOf(baseRows, MaxGridRows))
        } else {
            baseRows
        }
        val contentHeight = RowHeight * contentRows + CellGap * (contentRows - 1)
        var viewportBounds by remember { mutableStateOf(Rect.Zero) }

        // Auto-scroll the page while dragging *on* the page. A folder drag is
        // scoped to the folder board, so it must never move the home screen.
        LaunchedEffect(controller.active, controller.hasMoved, viewportBounds) {
            if (!controller.active || viewportBounds.height <= 0f) return@LaunchedEffect
            val edgeThreshold = with(density) { 90.dp.toPx() }
            while (isActive && controller.active) {
                if (controller.screen == DragScreen.HOME &&
                    controller.hasMoved &&
                    !controller.draggingFromFolder
                ) {
                    val y = controller.position.y
                    val top = viewportBounds.top
                    val bottom = viewportBounds.bottom

                    if (y > bottom - edgeThreshold && y <= bottom + with(density) { 80.dp.toPx() }) {
                        val fraction = ((y - (bottom - edgeThreshold)) / edgeThreshold).coerceIn(0.15f, 1f)
                        val step = fraction * with(density) { 16.dp.toPx() }
                        if (scrollState.value < scrollState.maxValue) {
                            scrollState.scrollBy(step)
                        }
                    } else if (y < top + edgeThreshold && y >= top - with(density) { 60.dp.toPx() }) {
                        val fraction = (((top + edgeThreshold) - y) / edgeThreshold).coerceIn(0.15f, 1f)
                        val step = fraction * with(density) { 16.dp.toPx() }
                        if (scrollState.value > 0) {
                            scrollState.scrollBy(-step)
                        }
                    }
                }
                delay(16)
            }
        }

        LaunchedEffect(scrollState.value, viewportBounds, contentHeight, cellWidth) {
            if (viewportBounds.width > 0f) {
                val pad = with(density) { PagePadding.toPx() }
                val gridTop = viewportBounds.top + pad - scrollState.value
                val fullHeight = with(density) { (contentHeight + PagePadding * 2).toPx() }
                controller.registerGrid(
                    "page:$pageId",
                    Rect(
                        viewportBounds.left + pad,
                        gridTop,
                        viewportBounds.right - pad,
                        gridTop + fullHeight,
                    ),
                    with(density) { (cellWidth + CellGap).toPx() },
                    with(density) { (RowHeight + CellGap).toPx() },
                    columns,
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .onGloballyPositioned { viewportBounds = it.boundsInWindow() }
                .verticalScroll(scrollState)
                .pointerInput(pageId, editing) {
                    detectTapGestures(
                        onTap = {
                            focusManager.clearFocus()
                            keyboard?.hide()
                        },
                        onLongPress = { onLongPressEmpty() },
                    )
                },
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(contentHeight + PagePadding * 2)
                    .onGloballyPositioned { coords ->
                        val bounds = coords.boundsInWindow()
                        val pad = with(density) { PagePadding.toPx() }
                        controller.registerGrid(
                            "page:$pageId",
                            Rect(
                                bounds.left + pad,
                                bounds.top + pad,
                                bounds.right - pad,
                                bounds.bottom - pad,
                            ),
                            with(density) { (cellWidth + CellGap).toPx() },
                            with(density) { (RowHeight + CellGap).toPx() },
                            columns,
                        )
                    },
            ) {
                items.forEach { item ->
                    key(item.id) {
                        val x = PagePadding + cellWidth * item.cellX + CellGap * item.cellX
                        val y = PagePadding + RowHeight * item.cellY + CellGap * item.cellY
                        val animatedX by animateDpAsState(x, label = "item-x-${item.id}")
                        val animatedY by animateDpAsState(y, label = "item-y-${item.id}")
                        val w = cellWidth * item.spanX + CellGap * (item.spanX - 1)
                        val h = RowHeight * item.spanY + CellGap * (item.spanY - 1)
                        val ghost = with(density) {
                            val (gw, gh) = cellGhostSize(cellWidth, item.spanX, item.spanY)
                            gw.toPx() to gh.toPx()
                        }

                        WorkspaceItem(
                            item = item,
                            snapshot = snapshot,
                            editing = editing,
                            selected = selectedItemId == item.id,
                            actions = actions,
                            cellWidth = cellWidth,
                            ghostPx = ghost,
                            sourcePageId = pageId,
                            onMenu = { onItemMenu(item) },
                            onSelect = { selectedItemId = item.id },
                            onRemove = { onRemoveItem(item) },
                            onOpenFolder = { onOpenFolder(item) },
                            onDrop = onDrop,
                            modifier = Modifier
                                .offset(animatedX, animatedY)
                                .size(w, h),
                        )
                    }
                }
            }
        }
    }
}

/**
 * The launcher-visible name of a widget item.
 *
 * An installed Android widget is stored with the engine's generic `widget`
 * column, so its real name comes from the widget provider.
 */
fun widgetItemLabel(context: Context, item: HomeItem): String? {
    val packageName = item.packageName ?: return null
    if (!packageName.startsWith("appwidget:")) return null
    val id = packageName.removePrefix("appwidget:").toIntOrNull() ?: return null
    return AndroidAppWidgets.label(context, id)
}

private fun payloadOf(
    item: HomeItem,
    snapshot: Snapshot,
    widgetLabel: String? = null,
): DragPayload.Item {
    val entry = item.packageName?.let { snapshot.appFor(it) }
    val label = when {
        item.isFolder -> HomeFolderLabels.labelFor(item.id)
        widgetLabel != null -> widgetLabel
        entry != null -> entry.label
        item.packageName?.startsWith("appwidget:") == true -> "Widget"
        item.widget != null -> item.widget.replaceFirstChar { it.uppercase() }
        else -> "Item"
    }
    return DragPayload.Item(
        id = item.id,
        packageName = item.packageName,
        label = label,
        category = entry?.category ?: "app",
        widget = item.widget,
        kind = item.kind,
        spanX = item.spanX,
        spanY = item.spanY,
    )
}

@Composable
private fun WorkspaceItem(
    item: HomeItem,
    snapshot: Snapshot,
    editing: Boolean,
    selected: Boolean,
    actions: WorkspaceActions,
    cellWidth: Dp,
    ghostPx: Pair<Float, Float>,
    sourcePageId: Long,
    onMenu: () -> Unit,
    onSelect: () -> Unit,
    onRemove: () -> Unit,
    onOpenFolder: () -> Unit,
    onDrop: (DragSession, String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val controller = LocalDragController.current
    val palette = LocalForgePalette.current
    val settings = snapshot.settings
    val context = LocalContext.current
    // Installed widgets carry the provider's own name, not the generic engine kind.
    val widgetLabel = remember(item.packageName) { widgetItemLabel(context, item) }

    Box(
        modifier = modifier
            .then(
                if (editing && selected) {
                    Modifier.border(2.dp, palette.accent, RoundedCornerShape(12.dp))
                } else Modifier,
            )
            // Register every non-widget home item as a drop target so dragging
            // an app onto another item routes to a folder merge.
            .then(
                if (!item.isWidget) {
                    Modifier.dropTarget(controller, "workspace_item:${item.id}")
                } else Modifier
            ),
    ) {
        when {
            item.isFolder -> FolderCell(
                item = item,
                snapshot = snapshot,
                controller = controller,
                iconStyle = settings.iconStyle,
                showLabel = true,
                payload = { payloadOf(item, snapshot, widgetLabel) },
                ghostPx = ghostPx,
                sourcePageId = sourcePageId,
                onOpen = { if (editing) onSelect() else onOpenFolder() },
                onMenu = { onSelect(); onMenu() },
                onDrop = onDrop,
                modifier = Modifier.fillMaxSize(),
            )

            item.isWidget -> {
                // Widgets keep all of their own taps: the host content stays
                // interactive and only a long press takes the drag. In editing
                // mode the overlay underneath takes over so a tap selects it.
                val widgetGesture = if (editing) {
                    Modifier
                } else {
                    Modifier.longPressDragGestures(
                        controller = controller,
                        source = DragSource.WORKSPACE,
                        sourceItemId = item.id,
                        sourcePageId = sourcePageId,
                        ghostSize = { ghostPx },
                        payload = { payloadOf(item, snapshot, widgetLabel) },
                        onDrop = onDrop,
                        onLongPress = onMenu,
                    )
                }
                Box(modifier = Modifier.fillMaxSize().then(widgetGesture)) {
                    WidgetHost(item, snapshot, settings, actions, label = widgetLabel, modifier = Modifier.fillMaxSize())
                }

                if (editing) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .tapDragGestures(
                                controller = controller,
                                source = DragSource.WORKSPACE,
                                sourceItemId = item.id,
                                sourcePageId = sourcePageId,
                                ghostSize = { ghostPx },
                                payload = { payloadOf(item, snapshot, widgetLabel) },
                                onDrop = onDrop,
                                onTap = onSelect,
                                onLongPress = onSelect,
                            )
                    )
                }
            }

            else -> {
                val entry = item.packageName?.let { snapshot.appFor(it) }
                val gesture = if (editing) {
                    Modifier.tapDragGestures(
                        controller = controller,
                        source = DragSource.WORKSPACE,
                        sourceItemId = item.id,
                        sourcePageId = sourcePageId,
                        ghostSize = { ghostPx },
                        payload = { payloadOf(item, snapshot, widgetLabel) },
                        onDrop = onDrop,
                        onTap = onSelect,
                        onLongPress = { onSelect(); onMenu() },
                    )
                } else {
                    Modifier.tapDragGestures(
                        controller = controller,
                        source = DragSource.WORKSPACE,
                        sourceItemId = item.id,
                        sourcePageId = sourcePageId,
                        ghostSize = { ghostPx },
                        payload = { payloadOf(item, snapshot, widgetLabel) },
                        onDrop = onDrop,
                        onTap = { item.packageName?.let(actions.onLaunch) },
                        onLongPress = onMenu,
                    )
                }

                Box(modifier = Modifier.fillMaxSize().then(gesture)) {
                    ShortcutView(
                        entry = entry,
                        iconStyle = settings.iconStyle,
                        iconSize = settings.iconSize.dp,
                        maxSize = cellWidth,
                        showLabel = true,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }

        if (editing && selected) {
            if (item.isWidget) {
                Text(
                    "Resize",
                    color = palette.text,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(palette.surfaceHigh.copy(alpha = 0.96f))
                        .clickable(onClick = onMenu)
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                )
            }
            if (!controller.active) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(2.dp)
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(palette.danger)
                        .clickable(onClick = onRemove),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "Remove",
                        tint = palette.bg,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
    }
}

/**
 * A folder on a home page.
 *
 * A long press that is released in place opens the folder's edit menu; a long
 * press that keeps moving drags the folder itself to another slot (or page).
 */
@Composable
private fun FolderCell(
    item: HomeItem,
    snapshot: Snapshot,
    controller: DragController,
    iconStyle: String,
    showLabel: Boolean,
    payload: () -> DragPayload,
    ghostPx: Pair<Float, Float>,
    sourcePageId: Long,
    onOpen: () -> Unit,
    onMenu: () -> Unit,
    onDrop: (DragSession, String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    HomeFolderLabels.load(context)
    val palette = LocalForgePalette.current
    val children = snapshot.childrenOf(item.id)
    // Reading HomeFolderLabels.labelFor() through the mutable state map means
    // this cell recomposes the moment the user renames the folder.
    val folderLabel = HomeFolderLabels.labelFor(item.id)

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .tapDragGestures(
                controller = controller,
                source = DragSource.WORKSPACE,
                sourceItemId = item.id,
                sourcePageId = sourcePageId,
                ghostSize = { ghostPx },
                payload = payload,
                onDrop = onDrop,
                onTap = onOpen,
                onLongPress = onMenu,
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(0.74f)
                .aspectRatio(1f)
                .clip(RoundedCornerShape(18.dp))
                .background(palette.surface.copy(alpha = 0.6f))
                .padding(4.dp),
            contentAlignment = Alignment.Center,
        ) {
            val previews = children.take(9)
            if (previews.isEmpty()) {
                Text("+", color = palette.accent, style = MaterialTheme.typography.titleLarge)
            } else {
                Column(
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    previews.chunked(3).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            row.forEach { child ->
                                val entry = child.packageName?.let { snapshot.appFor(it) }
                                if (entry != null) {
                                    PackageIcon(
                                        packageName = entry.packageName,
                                        category = entry.category,
                                        style = iconStyle,
                                        tint = palette.iconStroke,
                                        size = 13.dp,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        if (showLabel) {
            Text(
                text = folderLabel,
                color = palette.textMuted,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun WidgetHost(
    item: HomeItem,
    snapshot: Snapshot,
    settings: Settings,
    actions: WorkspaceActions,
    label: String? = null,
    modifier: Modifier = Modifier,
) {
    if (item.packageName?.startsWith("appwidget:") == true) {
        val appWidgetId = item.packageName.removePrefix("appwidget:").toIntOrNull()
        if (appWidgetId == null) {
            Box(modifier, contentAlignment = Alignment.Center) {
                Text(label ?: "Widget unavailable", color = LocalForgePalette.current.textMuted)
            }
        } else AndroidView(
            factory = { context ->
                AndroidAppWidgets.createView(context, appWidgetId) ?: android.widget.TextView(context).apply {
                    text = label ?: "Widget unavailable"
                    gravity = android.view.Gravity.CENTER
                }
            },
            modifier = modifier,
        )
    } else when (item.widget) {
        null -> Box(modifier)
        "clock" -> ClockWidget(config = snapshot.clock, modifier = modifier.padding(horizontal = 4.dp, vertical = 2.dp))
        "checklist" -> ChecklistCard(
            state = snapshot.checklist, alpha = settings.cardOpacity, onToggle = actions.onToggleTask,
            onAdd = actions.onAddTask, onRename = actions.onRenameTask, onDelete = actions.onDeleteTask,
            onClearCompleted = actions.onClearTasks, modifier = modifier, fill = true,
        )
        "habits" -> HabitsCard(
            habits = snapshot.activeHabits, alpha = settings.cardOpacity, onToggle = actions.onToggleHabit,
            onAdd = actions.onAddHabit, onRename = actions.onRenameHabit, onDelete = actions.onDeleteHabit,
            modifier = modifier, fill = true,
        )
        "reminders" -> RemindersCard(
            reminders = snapshot.reminders, alpha = settings.cardOpacity, onToggle = actions.onToggleReminder,
            onEdit = actions.onEditReminder, onAdd = actions.onAddReminder,
            modifier = modifier, fill = true,
        )
        else -> Box(modifier, contentAlignment = Alignment.Center) {
            Text(item.widget ?: "Widget", color = LocalForgePalette.current.textMuted, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
fun ShortcutView(
    entry: AppEntry?,
    iconStyle: String,
    iconSize: Dp,
    maxSize: Dp,
    showLabel: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = LocalForgePalette.current
    val maxBox = if (showLabel) (maxSize - 12.dp).coerceAtMost(52.dp) else maxSize
    val box = (iconSize + (if (showLabel) 6.dp else 16.dp)).coerceAtMost(maxBox).coerceAtLeast(36.dp)
    val glyph = (box - 14.dp).coerceAtLeast(20.dp)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier.padding(vertical = 2.dp),
    ) {
        Box(
            modifier = Modifier
                .size(box)
                .clip(RoundedCornerShape(16.dp))
                .background(palette.surface.copy(alpha = 0.5f)),
            contentAlignment = Alignment.Center,
        ) {
            if (entry != null) {
                PackageIcon(
                    packageName = entry.packageName,
                    category = entry.category,
                    style = iconStyle,
                    tint = palette.iconStroke,
                    size = glyph,
                )
            } else {
                CategoryGlyph(category = "app", tint = palette.iconStroke, size = glyph)
            }
        }
        if (showLabel && entry != null) {
            Text(
                text = entry.label,
                color = palette.text,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp, start = 2.dp, end = 2.dp),
            )
        }
    }
}
