package dev.forge.launcher.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** Prefix used for the drop target that belongs to an open folder. */
const val FOLDER_BOARD_PREFIX = "folder_board:"

/** The drop-target key of one open folder. */
fun folderBoardKey(folderId: Long): String = "$FOLDER_BOARD_PREFIX$folderId"

/**
 * Reads `<folderId>` and the optional target slot out of a folder drop key:
 * `folder_board:12` or `folder_board:12:3`.
 */
fun folderBoardTarget(key: String?): Pair<Long, Int?>? {
    val raw = key?.takeIf { it.startsWith(FOLDER_BOARD_PREFIX) }
        ?.removePrefix(FOLDER_BOARD_PREFIX)
        ?: return null
    val parts = raw.split(":")
    val folderId = parts.getOrNull(0)?.toLongOrNull() ?: return null
    return folderId to parts.getOrNull(1)?.toIntOrNull()
}

class PositionHolder {
    var topLeft: Offset = Offset.Zero
}

/**
 * A measured rect that is *not* Compose state.
 *
 * Surfaces that animate (the drawer slides in) move every frame, so writing
 * their bounds into state would recompose the whole content on every animation
 * frame. Drop-target geometry only has to be read from a gesture, so a plain
 * field is both cheaper and correct.
 */
class RectHolder {
    var rect: Rect = Rect.Zero
}

sealed interface DragPayload {
    val category: String
    val label: String

    data class App(
        val packageName: String,
        override val label: String,
        override val category: String,
    ) : DragPayload

    /**
     * A home-screen item: a shortcut, a folder or a widget.
     *
     * [kind] mirrors [dev.forge.launcher.core.HomeItem.kind] so the drop handler
     * can tell a folder apart from an application without guessing from the
     * nullable package name.
     */
    data class Item(
        val id: Long,
        val packageName: String?,
        override val label: String,
        override val category: String,
        val widget: String?,
        val kind: String = "shortcut",
        val spanX: Int = 1,
        val spanY: Int = 1,
    ) : DragPayload {
        val isFolder: Boolean get() = kind == "folder"
        val isWidget: Boolean get() = kind == "widget"
    }

    data class DockEntry(
        val packageName: String,
        override val label: String,
        override val category: String,
    ) : DragPayload

    /** A folder inside the application drawer. */
    data class DrawerFolder(
        val name: String,
        override val label: String,
    ) : DragPayload {
        override val category: String get() = "folder"
    }
}

enum class DragSource { DRAWER, WORKSPACE, FOLDER, DOCK }

enum class DragScreen { DRAWER, HOME }

enum class DragPhase { IDLE, DRAGGING, TRANSITIONING, DROPPING }

data class DragSession(
    val id: Long,
    val source: DragSource,
    val payload: DragPayload,
    val origin: Offset,
    val grabOffset: Offset,
    val size: Pair<Float, Float>?,
    val sourceItemId: Long?,
    val sourceFolderId: Long?,
    val sourcePageId: Long?,
) {
    val packageName: String?
        get() = when (val p = payload) {
            is DragPayload.App -> p.packageName
            is DragPayload.DockEntry -> p.packageName
            is DragPayload.Item -> p.packageName
            is DragPayload.DrawerFolder -> null
        }
}

/**
 * Owns the single active drag.
 *
 * `position` is updated every pointer frame and drives only the drag overlay.
 * `currentTarget` is a coarse state that changes only when the resolved target
 * *string* changes; list cells observe it (via `derivedStateOf`) so that a
 * pointer moving across a grid does not force every cell to recompose.
 *
 * A drag that starts inside a folder is *scoped*: until the pointer leaves the
 * folder's board only that board is a drop target. Leaving the board flips
 * [folderEscaped], which is what opens the drawer in paste mode.
 */
class DragController {

    /**
     * The geometry of a grid of home items. Only pages use this now: an open
     * folder is a free-scrolling list, like the drawer.
     */
    data class GridSpec(
        val rect: Rect,
        val cellWidth: Float,
        val rowHeight: Float,
        val columns: Int,
    )

    var session by mutableStateOf<DragSession?>(null)
        private set

    var phase by mutableStateOf(DragPhase.IDLE)
        private set

    var screen by mutableStateOf(DragScreen.HOME)
        private set

    var activePageKey by mutableStateOf<String?>(null)
        private set

    /** Pointer position in window coordinates; changes every frame. */
    var position by mutableStateOf(Offset.Zero)
        private set

    /** The target under the pointer; changes only when it actually changes. */
    var currentTarget by mutableStateOf<String?>(null)
        private set

    var hasMoved by mutableStateOf(false)
        private set

    var origin by mutableStateOf(Offset.Zero)
        private set

    var offset by mutableStateOf(Offset.Zero)
        private set

    /** The folder whose child is being dragged, if any. */
    var folderScope by mutableStateOf<Long?>(null)
        private set

    /** True once a folder child has been carried outside its 9x9 board. */
    var folderEscaped by mutableStateOf(false)
        private set

    private var nextId = 0L

    private val targets = mutableStateMapOf<String, Rect>()
    private val grids = mutableStateMapOf<String, GridSpec>()

    val active: Boolean get() = session != null

    val draggingFromDrawer: Boolean get() = session?.source == DragSource.DRAWER

    val draggingFromFolder: Boolean get() = session?.source == DragSource.FOLDER

    val draggingFromWorkspace: Boolean get() = session?.source == DragSource.WORKSPACE

    /**
     * True while an application is being carried out of a folder. The rest of
     * the launcher (drawer, pages, dock) accepts the drop in this state.
     */
    val pasting: Boolean get() = folderScope != null && folderEscaped

    fun register(key: String, rect: Rect) {
        targets[key] = rect
    }

    fun registerGrid(
        key: String,
        rect: Rect,
        cellWidth: Float,
        rowHeight: Float,
        columns: Int = 0,
    ) {
        targets[key] = rect
        grids[key] = GridSpec(rect, cellWidth, rowHeight, columns)
    }

    fun unregister(key: String) {
        targets.remove(key)
        grids.remove(key)
    }

    /**
     * Marks the carried folder item as "out of the folder". The folder surface
     * owns this decision (a drag towards the folder's header leaves it) and the
     * state is latched for the rest of the drag so the pill cannot be pulled back
     * into a folder that is no longer visible.
     */
    fun markFolderEscaped() {
        if (folderScope == null || folderEscaped) return
        folderEscaped = true
    }

    fun targetAt(point: Offset): String? {
        // In paste mode the drawer sheet floats above the home screen. Whatever
        // is geometrically underneath the sheet must not steal the drop, so only
        // drawer targets answer while the pointer is over the sheet.
        val sheet = if (pasting) targets["drawer_sheet"] else null
        val overSheet = sheet != null && sheet.contains(point)
        return targets.entries
            .filter { (key, rect) ->
                rect.contains(point) &&
                    visibleOnActiveScreen(key) &&
                    inFolderScope(key) &&
                    (!overSheet || key.startsWith("drawer_"))
            }
            .minByOrNull { it.value.width * it.value.height }
            ?.key
    }

    private fun inFolderScope(key: String): Boolean {
        val scope = folderScope ?: return true
        return if (!folderEscaped) {
            key == folderBoardKey(scope)
        } else {
            // Once the item is out of the folder the board no longer competes
            // with the drawer / page / dock underneath it.
            !key.startsWith(FOLDER_BOARD_PREFIX)
        }
    }

    private fun visibleOnActiveScreen(key: String): Boolean {
        val drawerKey = key.startsWith("drawer_")
        return when (screen) {
            DragScreen.DRAWER -> drawerKey
            // In paste mode the drawer is open *over* the home screen, so both
            // surfaces have to answer at the same time.
            DragScreen.HOME -> if (pasting) {
                true
            } else {
                !drawerKey && (!key.startsWith("page:") || key == activePageKey)
            }
        }
    }

    fun setActivePage(key: String?) {
        activePageKey = key
    }

    /** Top-left cell of the dragged item as a (column, row) pair. */
    fun cellAt(key: String, point: Offset): Pair<Int, Int>? {
        val spec = grids[key] ?: return null
        val grab = session?.grabOffset ?: Offset.Zero
        val itemTopLeft = point - grab
        val x = ((itemTopLeft.x - spec.rect.left) / spec.cellWidth).toInt().coerceAtLeast(0)
        val y = ((itemTopLeft.y - spec.rect.top) / spec.rowHeight).toInt().coerceAtLeast(0)
        return x to y
    }

    fun start(
        source: DragSource,
        what: DragPayload,
        fingerWindow: Offset,
        itemOrigin: Offset,
        size: Pair<Float, Float>? = null,
        sourceItemId: Long? = null,
        sourceFolderId: Long? = null,
        sourcePageId: Long? = null,
    ) {
        nextId += 1
        session = DragSession(
            id = nextId,
            source = source,
            payload = what,
            origin = itemOrigin,
            grabOffset = fingerWindow - itemOrigin,
            size = size,
            sourceItemId = sourceItemId,
            sourceFolderId = sourceFolderId,
            sourcePageId = sourcePageId,
        )
        origin = itemOrigin
        position = fingerWindow
        offset = Offset.Zero
        hasMoved = false
        phase = DragPhase.DRAGGING
        folderScope = if (source == DragSource.FOLDER) sourceFolderId else null
        folderEscaped = false
        screen = if (source == DragSource.DRAWER) DragScreen.DRAWER else DragScreen.HOME
        currentTarget = targetAt(fingerWindow)
    }

    fun moveTo(point: Offset) {
        val current = session ?: return
        if (point != position) hasMoved = true
        position = point
        offset = point - origin - current.grabOffset
        // The open folder decides when its item has left it (see setFolderEscaped).
        val resolved = targetAt(point)
        if (resolved != currentTarget) currentTarget = resolved
        if (phase == DragPhase.TRANSITIONING) phase = DragPhase.DRAGGING
    }

    fun transitionTo(target: DragScreen) {
        if (session == null || screen == target) return
        screen = target
        phase = DragPhase.TRANSITIONING
        currentTarget = targetAt(position)
    }

    fun drop(): Pair<DragSession, String?>? {
        val current = session ?: return null
        phase = DragPhase.DROPPING
        return current to targetAt(position)
    }

    fun finish() {
        session = null
        phase = DragPhase.IDLE
        offset = Offset.Zero
        hasMoved = false
        currentTarget = null
        folderScope = null
        folderEscaped = false
    }

    fun cancel() = finish()
}

val LocalDragController = staticCompositionLocalOf<DragController> {
    error("DragController was not provided")
}

@Composable
fun rememberDragController(): DragController = remember { DragController() }

fun Modifier.dropTarget(controller: DragController, key: String): Modifier = composed {
    DisposableEffect(controller, key) {
        onDispose { controller.unregister(key) }
    }
    onGloballyPositioned { controller.register(key, it.boundsInWindow()) }
}

/**
 * Long-press drag with no click handling.
 *
 * Used by surfaces that must keep receiving ordinary taps and scrolls — Android
 * app widgets above all. The gesture detector does not consume anything until the
 * long press fires, so the widget's own buttons keep working, and a long press
 * that is released without moving reports [onLongPress] (the edit menu).
 */
@Composable
fun Modifier.longPressDragGestures(
    controller: DragController,
    enabled: Boolean = true,
    source: DragSource = DragSource.WORKSPACE,
    sourceItemId: Long? = null,
    sourceFolderId: Long? = null,
    sourcePageId: Long? = null,
    ghostSize: (() -> Pair<Float, Float>?)? = null,
    payload: () -> DragPayload,
    onDrop: (DragSession, String?) -> Unit,
    onLongPress: () -> Unit = {},
): Modifier {
    if (!enabled) return this

    val currentPayload by rememberUpdatedState(payload)
    val currentGhostSize by rememberUpdatedState(ghostSize)
    val currentOnDrop by rememberUpdatedState(onDrop)
    val currentOnLongPress by rememberUpdatedState(onLongPress)
    val currentSource by rememberUpdatedState(source)
    val currentItemId by rememberUpdatedState(sourceItemId)
    val currentFolderId by rememberUpdatedState(sourceFolderId)
    val currentPageId by rememberUpdatedState(sourcePageId)

    val posHolder = remember { PositionHolder() }

    return this
        .onGloballyPositioned { posHolder.topLeft = it.positionInWindow() }
        .pointerInput(controller, enabled) {
            val touchSlop = viewConfiguration.touchSlop
            var moved = 0f
            detectDragGesturesAfterLongPress(
                onDragStart = { offset ->
                    moved = 0f
                    val startOrigin = posHolder.topLeft
                    val startFinger = startOrigin + offset
                    controller.start(
                        source = currentSource,
                        what = currentPayload(),
                        fingerWindow = startFinger,
                        itemOrigin = startOrigin,
                        size = currentGhostSize?.invoke(),
                        sourceItemId = currentItemId,
                        sourceFolderId = currentFolderId,
                        sourcePageId = currentPageId,
                    )
                },
                onDrag = { change, _ ->
                    moved += change.positionChange().getDistance()
                    controller.moveTo(posHolder.topLeft + change.position)
                    change.consume()
                },
                onDragEnd = {
                    if (moved < touchSlop) {
                        controller.cancel()
                        currentOnLongPress()
                    } else {
                        val result = controller.drop()
                        try {
                            result?.let { (session, key) -> currentOnDrop(session, key) }
                        } finally {
                            controller.finish()
                        }
                    }
                    moved = 0f
                },
                onDragCancel = {
                    moved = 0f
                    controller.cancel()
                },
            )
        }
}

/**
 * Tap, long-press and drag in one gesture detector.
 *
 * A long press that is released without moving reports [onLongPress] (the edit
 * menu); a long press that keeps moving starts a drag through [controller].
 */
@Composable
fun Modifier.tapDragGestures(
    controller: DragController,
    enabled: Boolean = true,
    source: DragSource = DragSource.DRAWER,
    sourceItemId: Long? = null,
    sourceFolderId: Long? = null,
    sourcePageId: Long? = null,
    ghostSize: (() -> Pair<Float, Float>?)? = null,
    payload: () -> DragPayload,
    onDrop: (DragSession, String?) -> Unit,
    onTap: () -> Unit = {},
    onLongPress: () -> Unit = {},
): Modifier {
    if (!enabled) return this

    val currentOnTap by rememberUpdatedState(onTap)

    return this
        .combinedClickable(onClick = { currentOnTap() }, onLongClick = { })
        .longPressDragGestures(
            controller = controller,
            enabled = enabled,
            source = source,
            sourceItemId = sourceItemId,
            sourceFolderId = sourceFolderId,
            sourcePageId = sourcePageId,
            ghostSize = ghostSize,
            payload = payload,
            onDrop = onDrop,
            onLongPress = onLongPress,
        )
}

@Composable
fun DragOverlay(controller: DragController) {
    val session = controller.session ?: return
    val palette = LocalForgePalette.current
    val density = LocalDensity.current

    val size = session.size
    val (wPx, hPx) = size ?: with(density) { 56.dp.toPx() to 56.dp.toPx() }
    // Keep the feedback compact even when the source cell is a big widget cell.
    val boxPx = minOf(wPx, with(density) { 96.dp.toPx() })
    val boxPy = minOf(hPx, with(density) { 96.dp.toPx() })
    val glyphDp = with(density) { (minOf(boxPx, boxPy) * 0.62f).toDp() }.coerceIn(18.dp, 40.dp)

    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .offset {
                    IntOffset(
                        (controller.origin.x + controller.offset.x).roundToInt(),
                        (controller.origin.y + controller.offset.y).roundToInt()
                    )
                }
                .size(with(density) { boxPx.toDp() }, with(density) { boxPy.toDp() })
                .shadow(8.dp, RoundedCornerShape(18.dp))
                .alpha(0.95f)
                .clip(RoundedCornerShape(18.dp))
                .background(palette.surfaceHigh.copy(alpha = 0.95f))
                .then(
                    if (size != null) {
                        Modifier.border(
                            if (controller.folderEscaped) 2.dp else 1.dp,
                            if (controller.folderEscaped) palette.accent else palette.border,
                            RoundedCornerShape(18.dp),
                        )
                    } else {
                        Modifier
                    }
                ),
            contentAlignment = Alignment.Center,
        ) {
            when (val payload = session.payload) {
                is DragPayload.App -> PackageIcon(
                    payload.packageName, payload.category, "linear", palette.iconStroke, glyphDp,
                )
                is DragPayload.DockEntry -> PackageIcon(
                    payload.packageName, payload.category, "linear", palette.iconStroke, glyphDp,
                )
                is DragPayload.DrawerFolder -> FolderDragGlyph(palette.iconStroke, glyphDp)
                is DragPayload.Item -> when {
                    payload.isFolder -> FolderDragGlyph(palette.iconStroke, glyphDp)
                    payload.packageName != null && payload.widget == null -> PackageIcon(
                        payload.packageName, payload.category, "linear", palette.iconStroke, glyphDp,
                    )
                    else -> Text(
                        payload.label,
                        color = palette.text,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
    }
}

/** The 2x2 mark that stands in for a folder while it is being dragged. */
@Composable
fun FolderDragGlyph(tint: androidx.compose.ui.graphics.Color, size: androidx.compose.ui.unit.Dp = 34.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val cell = this.size.minDimension * 0.40f
        val gap = this.size.minDimension * 0.10f
        val start = (this.size.minDimension - (cell * 2 + gap)) / 2f
        val radius = CornerRadius(cell * 0.28f, cell * 0.28f)
        for (row in 0..1) {
            for (column in 0..1) {
                drawRoundRect(
                    color = tint.copy(alpha = 0.9f),
                    topLeft = Offset(start + column * (cell + gap), start + row * (cell + gap)),
                    size = Size(cell, cell),
                    cornerRadius = radius,
                )
            }
        }
    }
}
