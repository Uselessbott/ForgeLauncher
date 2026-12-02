package dev.forge.launcher.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import dev.forge.launcher.core.AppEntry
import dev.forge.launcher.core.ChecklistItem
import dev.forge.launcher.core.ForgeRepo
import dev.forge.launcher.core.Habit
import dev.forge.launcher.core.HomeItem
import dev.forge.launcher.core.Reminder
import dev.forge.launcher.core.Snapshot
import dev.forge.launcher.platform.AndroidAppWidgets
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

private const val TAG = "ForgeDrop"

private val WidgetKinds: List<Pair<String, String>> = listOf(
    "clock" to "Clock",
    "checklist" to "Checklist",
    "habits" to "Habits",
    "reminders" to "Reminders",
)

@Composable
fun HomeScreen(
    snapshot: Snapshot,
    onOpenSettings: () -> Unit,
) {
    val controller = LocalDragController.current
    val palette = LocalForgePalette.current
    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()
    val settings = snapshot.settings
    val pages = snapshot.pages
    val context = LocalContext.current

    // Load the local folder-label store once. HomeFolderLabels.load is idempotent.
    LaunchedEffect(Unit) { HomeFolderLabels.load(context) }

    val pagerState = rememberPagerState(
        initialPage = snapshot.defaultPageIndex,
        pageCount = { pages.size.coerceAtLeast(1) },
    )

    var showDrawer by remember { mutableStateOf(false) }
    var drawerToHome by remember { mutableStateOf(false) }
    var openFolderId by remember { mutableStateOf<Long?>(null) }
    var editing by remember { mutableStateOf(false) }
    var widgetPicker by remember { mutableStateOf(false) }
    var itemMenu by remember { mutableStateOf<HomeItem?>(null) }
    var editingFolder by remember { mutableStateOf<HomeItem?>(null) }
    var itemIcon by remember { mutableStateOf<HomeItem?>(null) }
    var appSheet by remember { mutableStateOf<AppEntry?>(null) }
    var renameApp by remember { mutableStateOf<AppEntry?>(null) }
    var iconApp by remember { mutableStateOf<AppEntry?>(null) }
    var timerApp by remember { mutableStateOf<AppEntry?>(null) }
    var usageApp by remember { mutableStateOf<AppEntry?>(null) }
    var editingReminder by remember { mutableStateOf<Reminder?>(null) }
    var addingReminder by remember { mutableStateOf(false) }
    var deletingReminder by remember { mutableStateOf<Reminder?>(null) }
    var renamingTask by remember { mutableStateOf<ChecklistItem?>(null) }
    var renamingHabit by remember { mutableStateOf<Habit?>(null) }
    var renamingFolder by remember { mutableStateOf<HomeItem?>(null) }
    var clearingTasks by remember { mutableStateOf(false) }
    var confirmDeletePage by remember { mutableStateOf<Long?>(null) }
    var showClockEditor by remember { mutableStateOf(false) }
    var widgetPageId by remember { mutableStateOf<Long?>(null) }
    var pendingWidgetId by remember { mutableStateOf(-1) }

    val appWidgetPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val id = result.data?.getIntExtra(AndroidAppWidgets.EXTRA_ID, pendingWidgetId) ?: pendingWidgetId
        val pageId = widgetPageId
        if (result.resultCode == android.app.Activity.RESULT_OK && id > 0 && pageId != null) {
            // Size the widget from the provider's own minimum so the placed item
            // looks like the widget that was picked, not a full-width strip.
            val span = AndroidAppWidgets.minimumSpan(
                context,
                id,
                ForgeRepo.snapshot.settings.workspaceColumns,
            )
            ForgeRepo.addHomeItem(
                pageId,
                packageName = "appwidget:$id",
                widget = "clock",
                spanX = span.first,
                spanY = span.second,
            )
        } else if (id > 0) {
            AndroidAppWidgets.abandon(context, id)
        }
        widgetPageId = null
        pendingWidgetId = -1
    }

    val drawerGrid = rememberLazyGridState()
    var pagerBounds by remember { mutableStateOf(Rect.Zero) }

    val actions = WorkspaceActions(
        onLaunch = { ForgeRepo.launch(it) },
        onToggleTask = { ForgeRepo.toggleTask(it) },
        onAddTask = { ForgeRepo.addTask(it) },
        onRenameTask = { renamingTask = it },
        onDeleteTask = { ForgeRepo.removeTask(it) },
        onClearTasks = { clearingTasks = true },
        onToggleHabit = { ForgeRepo.toggleHabit(it) },
        onAddHabit = { ForgeRepo.addHabit(it) },
        onRenameHabit = { renamingHabit = it },
        onDeleteHabit = { ForgeRepo.removeHabit(it) },
        onToggleReminder = { id, enabled -> ForgeRepo.toggleReminder(id, enabled) },
        onEditReminder = { editingReminder = it },
        onAddReminder = { addingReminder = true },
    )

    fun openDrawer() {
        // A drag that originated inside a home-screen folder must never end
        // with the app drawer opening — the home screen stays active so the
        // item can be dropped onto a page cell.
        if (controller.active) return
        openFolderId = null
        drawerToHome = false
        showDrawer = true
    }

    val openFolder = openFolderId?.let { id ->
        snapshot.homeItems.firstOrNull { it.id == id && it.isFolder }
    }

    // ----- Folder order helpers -------------------------------------------

    fun folderPackages(folderId: Long): List<String> {
        // Make sure the stored order is in memory before it is rewritten.
        FolderOrder.load(context, folderId)
        return FolderOrder.ordered(context, folderId, snapshot.childrenOf(folderId))
            .mapNotNull { it.packageName }
    }

    /** Keeps the local folder order in step with an item leaving its folder. */
    fun forgetInSourceFolder(session: DragSession, packageName: String) {
        if (session.source != DragSource.FOLDER) return
        val folderId = session.sourceFolderId ?: return
        FolderOrder.drop(context, folderId, packageName)
    }

    fun sourceName(session: DragSession): String = when (session.source) {
        DragSource.DRAWER -> "drawer"
        DragSource.WORKSPACE -> "workspace"
        DragSource.FOLDER -> "folder"
        DragSource.DOCK -> "dock"
    }

    fun handleDrop(session: DragSession, key: String?) {
        try {
            if (key == null) return
            val item = session.payload as? DragPayload.Item

            // --- the open folder ------------------------------------------
            // Dropped between two icons: the icons to the right (and every icon
            // after them) slide one block, so the empty space is filled.
            val boardTarget = folderBoardTarget(key)
            if (boardTarget != null) {
                val boardFolderId = boardTarget.first
                val slot = boardTarget.second
                if (item != null && (item.isFolder || item.isWidget)) return
                val packageName = session.packageName ?: return
                if (session.source == DragSource.FOLDER &&
                    session.sourceFolderId == boardFolderId
                ) {
                    val packages = folderPackages(boardFolderId)
                    FolderOrder.moveTo(
                        context,
                        boardFolderId,
                        packages,
                        packageName,
                        slot ?: packages.indexOf(packageName).coerceAtLeast(0),
                    )
                    return
                }
                val destination = folderPackages(boardFolderId)
                forgetInSourceFolder(session, packageName)
                ForgeRepo.dropHome(
                    packageName = packageName,
                    source = sourceName(session),
                    target = "folder",
                    sourceItemId = session.sourceItemId,
                    sourceFolderId = session.sourceFolderId,
                    targetItemId = boardFolderId,
                )
                FolderOrder.insert(
                    context,
                    boardFolderId,
                    destination,
                    packageName,
                    slot ?: destination.size,
                )
                return
            }

            // --- another home item (shortcut or folder) --------------------
            if (key.startsWith("workspace_item:")) {
                val targetId = key.removePrefix("workspace_item:").toLongOrNull() ?: return
                val target = snapshot.homeItems.firstOrNull { it.id == targetId } ?: return
                if (item != null && item.isWidget) {
                    // A widget is repositioned onto the slot it was dropped on;
                    // widgets can never be folded into a folder.
                    if (!target.isFolder) {
                        ForgeRepo.moveHomeItem(item.id, target.pageId, target.cellX, target.cellY)
                    }
                    return
                }
                if (item != null && item.isFolder) {
                    // A folder is repositioned onto the slot it was dropped on.
                    ForgeRepo.moveHomeItem(item.id, target.pageId, target.cellX, target.cellY)
                    return
                }
                if (session.source == DragSource.WORKSPACE && session.sourceItemId == targetId) return
                if (session.source == DragSource.FOLDER && session.sourceFolderId == targetId) return
                val packageName = session.packageName ?: return
                val destination = if (target.isFolder) folderPackages(targetId) else emptyList()
                forgetInSourceFolder(session, packageName)
                if (target.isFolder) {
                    ForgeRepo.dropHome(
                        packageName = packageName,
                        source = sourceName(session),
                        target = "folder",
                        sourceItemId = session.sourceItemId,
                        sourceFolderId = session.sourceFolderId,
                        targetItemId = targetId,
                    )
                    FolderOrder.insert(
                        context,
                        targetId,
                        destination,
                        packageName,
                        destination.size,
                    )
                } else {
                    // Two apps on one cell become a folder holding both. The
                    // engine only does that for a *cell* destination, so a drop
                    // on another shortcut has to be sent as one.
                    ForgeRepo.dropHome(
                        packageName = packageName,
                        source = sourceName(session),
                        target = "cell",
                        sourceItemId = session.sourceItemId,
                        sourceFolderId = session.sourceFolderId,
                        targetItemId = targetId,
                        pageId = target.pageId,
                        cellX = target.cellX,
                        cellY = target.cellY,
                    )
                }
                return
            }

            // --- a page cell ----------------------------------------------
            if (key.startsWith("page:")) {
                val pageId = key.removePrefix("page:").toLongOrNull() ?: return
                if (item != null && (item.isWidget || item.isFolder)) {
                    // Widgets and folders are repositioned, never folded.
                    if (session.source != DragSource.WORKSPACE) return
                    val cell = controller.cellAt(key, controller.position)
                    ForgeRepo.moveHomeItem(item.id, pageId, cell?.first ?: 0, cell?.second ?: 0)
                    return
                }
                val packageName = session.packageName ?: return
                val cell = controller.cellAt(key, controller.position)
                forgetInSourceFolder(session, packageName)
                ForgeRepo.dropHome(
                    packageName = packageName,
                    source = sourceName(session),
                    target = "cell",
                    sourceItemId = session.sourceItemId,
                    sourceFolderId = session.sourceFolderId,
                    pageId = pageId,
                    cellX = cell?.first ?: 0,
                    cellY = cell?.second ?: 0,
                )
                return
            }

            // --- dock -------------------------------------------------------
            if (key == "dock" || key.startsWith("dock_slot:")) {
                if (item != null && (item.isFolder || item.isWidget)) return
                val packageName = session.packageName ?: return
                forgetInSourceFolder(session, packageName)
                if (key == "dock") {
                    ForgeRepo.dropHome(
                        packageName = packageName,
                        source = sourceName(session),
                        target = "dock",
                        sourceItemId = session.sourceItemId,
                        sourceFolderId = session.sourceFolderId,
                    )
                } else {
                    val index = key.removePrefix("dock_slot:").toIntOrNull()
                    ForgeRepo.dropHome(
                        packageName = packageName,
                        source = sourceName(session),
                        target = "dock_slot",
                        sourceItemId = session.sourceItemId,
                        sourceFolderId = session.sourceFolderId,
                        dockIndex = index,
                    )
                }
                return
            }

            // --- drawer (paste mode) ---------------------------------------
            // Dropping an app that was carried out of a folder onto the drawer
            // leaves it in the drawer and pastes it into the slot it was dropped
            // on; the folder it came from forgets it.
            if (key.startsWith("drawer_")) {
                if (session.source == DragSource.FOLDER) {
                    val packageName = session.packageName ?: return
                    DrawerLayoutStore.placeFromDrop(context, packageName, key)
                    forgetInSourceFolder(session, packageName)
                    session.sourceItemId?.let { ForgeRepo.removeHomeItem(it) }
                }
                return
            }
        } catch (t: Throwable) {
            android.util.Log.e(TAG, "drop failed for key=$key source=${session.source}", t)
        } finally {
            if (session.source == DragSource.DRAWER) {
                showDrawer = false
                drawerToHome = false
            }
            if (session.source == DragSource.FOLDER && controller.folderEscaped) {
                // The item was carried out of the folder: close it so the drop
                // destination (home page or drawer) is what the user sees next.
                openFolderId = null
            }
        }
    }

    // Edge auto-page-switch while dragging on the home screen.
    LaunchedEffect(controller, pagerState, pagerBounds, pages.size) {
        snapshotFlow {
            if (!controller.active ||
                !controller.hasMoved ||
                controller.screen != DragScreen.HOME ||
                controller.draggingFromFolder
            ) {
                return@snapshotFlow 0
            }
            val bounds = pagerBounds
            if (bounds.width <= 0f) return@snapshotFlow 0
            val threshold = with(density) { 64.dp.toPx() }
            when {
                controller.position.x < bounds.left + threshold -> -1
                controller.position.x > bounds.right - threshold -> 1
                else -> 0
            }
        }.collectLatest { direction ->
            if (direction == 0) return@collectLatest
            delay(400)
            val target = pagerState.currentPage + direction
            if (target in pages.indices) {
                pagerState.animateScrollToPage(target)
            }
        }
    }

    // Drawer → home transition gated on the pointer reaching the top edge.
    val drawerToHomeThresholdPx = remember(density) { with(density) { 120.dp.toPx() } }
    LaunchedEffect(controller, drawerToHomeThresholdPx) {
        snapshotFlow {
            val s = controller.session
            s != null &&
                s.source == DragSource.DRAWER &&
                controller.hasMoved &&
                controller.screen == DragScreen.DRAWER &&
                controller.position.y < drawerToHomeThresholdPx
        }.collect { atTop ->
            if (atTop) {
                showDrawer = false
                drawerToHome = true
                controller.transitionTo(DragScreen.HOME)
            }
        }
    }

    LaunchedEffect(controller) {
        snapshotFlow { controller.session == null }.collect { ended ->
            if (ended) drawerToHome = false
        }
    }

    // Warm the local 9x9 order of every folder as soon as it exists, so opening
    // one never paints the engine's default order for a frame first.
    val folderIds = snapshot.homeItems.filter { it.isFolder }.map { it.id }.sorted()
    LaunchedEffect(folderIds) {
        folderIds.forEach { FolderOrder.load(context, it) }
    }

    // Keep the local folder order in sync, remove folders that no longer hold
    // anything, and dissolve a folder that has dropped to a single child so
    // the last remaining app is placed on the home screen on its own.
    //
    // Empty folders are removed by the engine. Single-child folders used to be
    // left alone because the "move last child out, then delete the folder" path
    // folded the child back into the folder and lost the app. The safe order is
    // the reverse: remove the folder (the engine deletes the folder AND its
    // children together), then add the package back as a fresh top-level
    // shortcut. Per-package state — icon config, label — is keyed by package
    // name and survives the round-trip.
    LaunchedEffect(
        snapshot.homeItems.mapNotNull { item ->
            if (item.isFolder) "${item.id}:${snapshot.childrenOf(item.id).size}" else null
        }.sorted(),
        controller.active,
    ) {
        if (controller.active) return@LaunchedEffect
        // Give a just-finished drag-drop time to propagate through the engine
        // before deciding a folder is "down to one child". Without this wait,
        // the effect can fire on stale state right after a drag ends and
        // dissolve a folder that was about to receive a new member.
        delay(200)

        snapshot.homeItems.filter { it.isFolder }.forEach { folder ->
            val children = snapshot.childrenOf(folder.id)
            when {
                children.isEmpty() -> {
                    runCatching {
                        ForgeRepo.removeHomeItem(folder.id)
                        HomeFolderLabels.remove(context, folder.id)
                        FolderOrder.clear(context, folder.id)
                    }.onFailure {
                        android.util.Log.e(TAG, "remove empty folder ${folder.id} failed", it)
                    }
                }
                children.size == 1 -> {
                    val packageName = children.first().packageName ?: return@forEach
                    runCatching {
                        ForgeRepo.removeHomeItem(folder.id)
                        ForgeRepo.addHomeItem(folder.pageId, packageName = packageName)
                        HomeFolderLabels.remove(context, folder.id)
                        FolderOrder.clear(context, folder.id)
                    }.onFailure {
                        android.util.Log.e(TAG, "dissolve folder ${folder.id} failed", it)
                    }
                }
            }
        }
    }

    // Back unwinds the launcher's own sub-states and is then *consumed* on the
    // home screen itself. Leaving the press to the system makes the home activity
    // finish and be restarted, which shows up as the launcher re-opening its
    // animation while staying on the same page; a launcher has nothing to go back
    // to, so swallowing it is the correct behaviour.
    BackHandler {
        if (controller.active) return@BackHandler
        when {
            openFolderId != null -> openFolderId = null
            showDrawer -> showDrawer = false
            editing -> editing = false
            pagerState.currentPage != snapshot.defaultPageIndex ->
                scope.launch { pagerState.animateScrollToPage(snapshot.defaultPageIndex) }
            // Otherwise: nothing. The press is still consumed.
        }
    }

    val currentPageId = pages.getOrNull(pagerState.currentPage)?.id

    LaunchedEffect(pagerState.currentPage, pages) {
        controller.setActivePage(currentPageId?.let { "page:$it" })
    }

    val pasteMode = controller.active && controller.draggingFromFolder && controller.folderEscaped

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Final)
                    val up = waitForUpOrCancellation(pass = PointerEventPass.Final)
                    if (up != null && !up.isConsumed) {
                        focusManager.clearFocus()
                        keyboard?.hide()
                    }
                }
            },
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            HomeTopBar(
                pageCount = pages.size,
                currentPage = pagerState.currentPage,
                onJump = { scope.launch { pagerState.animateScrollToPage(it) } },
            )

            HorizontalPager(
                state = pagerState,
                beyondViewportPageCount = 1,
                userScrollEnabled = !controller.active,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .onGloballyPositioned { pagerBounds = it.boundsInWindow() },
            ) { index ->
                val page = pages.getOrNull(index)
                if (page == null) {
                    Box(Modifier.fillMaxSize())
                } else {
                    WorkspaceGrid(
                        pageId = page.id,
                        items = snapshot.itemsForPage(page.id).filter { item ->
                            val enabled = when (item.widget) {
                                "checklist" -> settings.checklistEnabled
                                "habits" -> settings.habitsEnabled
                                "reminders" -> settings.remindersEnabled
                                else -> true
                            }
                            // A limited application disappears from every home
                            // surface until its reset time, exactly like it
                            // disappears from the drawer and search.
                            enabled && !snapshot.isRestricted(item.packageName)
                        },
                        snapshot = snapshot,
                        editing = editing,
                        actions = actions,
                        onItemMenu = { itemMenu = it },
                        onRemoveItem = {
                            it.packageName?.takeIf { pkg -> pkg.startsWith("appwidget:") }
                                ?.removePrefix("appwidget:")?.toIntOrNull()?.let { id ->
                                    AndroidAppWidgets.abandon(context, id)
                                }
                            if (it.isFolder) {
                                HomeFolderLabels.remove(context, it.id)
                                FolderOrder.clear(context, it.id)
                            }
                            ForgeRepo.removeHomeItem(it.id)
                        },
                        onLongPressEmpty = { editing = true },
                        onOpenFolder = { openFolderId = it.id },
                        onDrop = ::handleDrop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            if (editing) {
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    EditingPanel(
                        snapshot = snapshot,
                        pages = pages,
                        currentPage = pagerState.currentPage,
                        onJump = { scope.launch { pagerState.animateScrollToPage(it) } },
                        onAddPage = { ForgeRepo.addPage() },
                        onAddWidget = { widgetPicker = true },
                        onSetDefault = { currentPageId?.let { ForgeRepo.setDefaultPage(it) } },
                        onMoveLeft = { movePage(scope, pages, pagerState.currentPage, -1, pagerState) },
                        onMoveRight = { movePage(scope, pages, pagerState.currentPage, 1, pagerState) },
                        onDeletePage = { confirmDeletePage = currentPageId },
                        onDone = { editing = false },
                    )
                }
            } else {
                Dock(
                    snapshot = snapshot,
                    onOpenDrawer = { openDrawer() },
                    onLaunch = { ForgeRepo.launch(it) },
                    onItemMenu = { item ->
                        val entry = snapshot.appFor(item.packageName)
                        if (entry != null) appSheet = entry
                    },
                    onDrop = ::handleDrop,
                )
            }
        }

        openFolder?.let { folder ->
            FolderOverlay(
                folder = folder,
                snapshot = snapshot,
                onDismiss = { openFolderId = null },
                onLaunch = { ForgeRepo.launch(it) },
                // Same menu the drawer shows for an application.
                onChildMenu = { child ->
                    val entry = child.packageName?.let { snapshot.appFor(it) }
                    if (entry != null) appSheet = entry else itemMenu = child
                },
                onEditFolder = { editingFolder = folder },
                onDrop = ::handleDrop,
            )
        }

        val drawerSessionActive = controller.active && controller.draggingFromDrawer
        val drawerAlpha by animateFloatAsState(
            targetValue = if (drawerToHome) 0f else 1f,
            animationSpec = tween(200),
            label = "drawer-alpha",
        )
        // Drawer open/close, done the way Launcher3's AllAppsTransitionController
        // does it: the container is attached first, then a *single* progress value
        // moves it with setTranslationY. Translation is a draw-time transform, so
        // the list is never re-laid out or recomposed during the animation.
        //
        // Only the drawer itself (or a drag that started in it) opens the drawer.
        // Pulling an app out of a home folder must reveal the *home screen* — which
        // is exactly what is underneath — never the drawer.
        val drawerVisible = showDrawer || drawerSessionActive
        var drawerMounted by remember { mutableStateOf(false) }
        val drawerProgress = remember { Animatable(1f) }
        LaunchedEffect(drawerVisible) {
            if (drawerVisible) {
                if (!drawerMounted) {
                    drawerMounted = true
                    // One frame to compose and measure the drawer before it moves
                    // (Launcher3 marks the container VISIBLE before the pull).
                    withFrameNanos { }
                }
                drawerProgress.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(220, easing = FastOutSlowInEasing),
                )
            } else if (drawerMounted) {
                drawerProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(170, easing = FastOutLinearInEasing),
                )
                drawerMounted = false
            }
        }
        if (drawerMounted) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        translationY = drawerProgress.value * size.height
                    },
            ) {
                AppDrawer(
                    snapshot = snapshot,
                    gridState = drawerGrid,
                    onClose = { showDrawer = false; drawerToHome = false },
                    onLaunch = { ForgeRepo.launch(it.packageName); showDrawer = false },
                    onLongPress = { appSheet = it },
                    onDrop = ::handleDrop,
                    onSearchSubmit = { ForgeRepo.recordSearch(it) },
                    onClearSearches = { ForgeRepo.clearSearches() },
                    onOpenLauncherOptions = onOpenSettings,
                    // Only pay for a full-screen layer during the drawer → page
                    // hand-over, never while the drawer is simply open.
                    modifier = if (drawerToHome) Modifier.alpha(drawerAlpha) else Modifier,
                )
            }
        }
    }

    // --- Dialogs ---

    appSheet?.let { entry ->
        val inDock = snapshot.dock.any { it.packageName == entry.packageName }
        // Read once per sheet: shows that screen time is being logged and keeps
        // accumulating across launches.
        val usedToday = remember(entry.packageName) {
            ForgeRepo.usagePreview(entry.packageName).dailyUsedSeconds
        }
        AppActionSheet(
            entry = entry,
            timer = snapshot.timerFor(entry.packageName),
            usedToday = usedToday,
            inDock = inDock,
            onDismiss = { appSheet = null },
            onLaunch = { ForgeRepo.launch(entry.packageName); appSheet = null },
            onHide = { ForgeRepo.hideApp(entry.packageName, !entry.hidden); appSheet = null },
            onRename = { renameApp = entry; appSheet = null },
            onIcon = { iconApp = entry; appSheet = null },
            onTimer = { timerApp = entry; appSheet = null },
            onUsage = { usageApp = entry; appSheet = null },
            onRestore = { ForgeRepo.restoreTimer(entry.packageName); appSheet = null },
            onAddHome = {
                currentPageId?.let { ForgeRepo.addHomeItem(it, packageName = entry.packageName) }
                appSheet = null
            },
            onAddDock = { ForgeRepo.addToDock(entry.packageName); appSheet = null },
            onRemoveDock = { ForgeRepo.removeFromDock(entry.packageName); appSheet = null },
        )
    }

    renameApp?.let { entry ->
        TextInputDialog(
            title = "Rename",
            initial = entry.label,
            label = "Label",
            onConfirm = { ForgeRepo.setAppLabel(entry.packageName, it) },
            onDismiss = { renameApp = null },
        )
    }

    iconApp?.let { entry ->
        IconEditorDialog(
            packageName = entry.packageName,
            label = entry.label,
            category = entry.category,
            onDismiss = { iconApp = null },
        )
    }

    timerApp?.let { entry ->
        TimerDialog(
            appLabel = entry.label,
            existing = snapshot.timerFor(entry.packageName),
            onConfirm = { limit, warn, reset, enabled ->
                ForgeRepo.setTimer(entry.packageName, limit, enabled, warn, reset)
            },
            onDelete = { ForgeRepo.deleteTimer(entry.packageName) },
            onRestore = { ForgeRepo.restoreTimer(entry.packageName) },
            onDismiss = { timerApp = null },
        )
    }

    usageApp?.let { entry ->
        AppUsageDialog(
            packageName = entry.packageName,
            apps = snapshot.apps,
            onDismiss = { usageApp = null },
        )
    }

    itemMenu?.let { item ->
        val entry = item.packageName?.let { snapshot.appFor(it) }
        val label = entry?.label
            ?: if (item.isFolder) {
                HomeFolderLabels.labelFor(item.id)
            } else {
                // Installed widgets show the provider's own name, not the kind.
                widgetItemLabel(context, item)
                    ?: if (item.packageName?.startsWith("appwidget:") == true) "Widget"
                    else item.widget?.replaceFirstChar { it.uppercase() } ?: "Item"
            }
        HomeItemMenuDialog(
            item = item,
            columns = settings.workspaceColumns,
            label = label,
            onResize = { sx, sy -> ForgeRepo.resizeHomeItem(item.id, sx, sy) },
            onEditIcon = { itemIcon = item; itemMenu = null },
            onCustomizeClock = {
                if (item.widget == "clock" && item.packageName?.startsWith("appwidget:") != true) {
                    showClockEditor = true
                }
                itemMenu = null
            },
            onRemove = {
                item.packageName?.takeIf { it.startsWith("appwidget:") }
                    ?.removePrefix("appwidget:")?.toIntOrNull()?.let { id ->
                        AndroidAppWidgets.abandon(context, id)
                    }
                if (item.isFolder) {
                    HomeFolderLabels.remove(context, item.id)
                    FolderOrder.clear(context, item.id)
                }
                ForgeRepo.removeHomeItem(item.id)
                itemMenu = null
            },
            onDismiss = { itemMenu = null },
            onRenameFolder = if (item.isFolder) {
                { renamingFolder = item; itemMenu = null }
            } else null,
        )
    }

    editingFolder?.let { folder ->
        FolderEditDialog(
            label = HomeFolderLabels.labelFor(folder.id),
            childCount = snapshot.childrenOf(folder.id).size,
            onOpen = {
                if (editing) editing = false
                openFolderId = folder.id
                editingFolder = null
            },
            onRename = {
                renamingFolder = folder
                editingFolder = null
            },
            onRemove = {
                HomeFolderLabels.remove(context, folder.id)
                FolderOrder.clear(context, folder.id)
                ForgeRepo.removeHomeItem(folder.id)
                if (openFolderId == folder.id) openFolderId = null
                editingFolder = null
            },
            onDismiss = { editingFolder = null },
        )
    }

    renamingFolder?.let { folder ->
        TextInputDialog(
            title = "Rename folder",
            initial = HomeFolderLabels.labelFor(folder.id),
            label = "Folder name",
            onConfirm = { HomeFolderLabels.set(context, folder.id, it) },
            onDismiss = { renamingFolder = null },
        )
    }

    itemIcon?.let { item ->
        val entry = item.packageName?.let { snapshot.appFor(it) }
        if (entry != null) {
            IconEditorDialog(
                packageName = entry.packageName,
                label = entry.label,
                category = entry.category,
                onDismiss = { itemIcon = null },
            )
        }
    }

    if (widgetPicker) {
        AlertDialog(
            onDismissRequest = { widgetPicker = false },
            title = { Text("Add a widget") },
            text = {
                Column {
                    WidgetKinds.forEach { (kind, label) ->
                        Text(
                            text = label,
                            color = palette.text,
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    currentPageId?.let { ForgeRepo.addHomeItem(it, widget = kind) }
                                    widgetPicker = false
                                }
                                .padding(vertical = 14.dp),
                        )
                    }
                    Text(
                        text = "Installed app widgets…",
                        color = palette.accent,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable {
                                val pageId = currentPageId
                                if (pageId != null) {
                                    widgetPageId = pageId
                                    val intent = AndroidAppWidgets.pickerIntent(context)
                                    pendingWidgetId = intent.getIntExtra(AndroidAppWidgets.EXTRA_ID, -1)
                                    appWidgetPicker.launch(intent)
                                }
                                widgetPicker = false
                            }
                            .padding(vertical = 14.dp),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { widgetPicker = false }) {
                    Text("Cancel", color = palette.textMuted)
                }
            },
            containerColor = palette.surfaceHigh,
            titleContentColor = palette.text,
            textContentColor = palette.textMuted,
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

    renamingTask?.let { item ->
        TextInputDialog(
            title = "Rename task",
            initial = item.title,
            label = "Task",
            onConfirm = { ForgeRepo.renameTask(item.id, it) },
            onDismiss = { renamingTask = null },
        )
    }

    renamingHabit?.let { habit ->
        TextInputDialog(
            title = "Rename habit",
            initial = habit.name,
            label = "Habit",
            onConfirm = { ForgeRepo.renameHabit(habit.id, it) },
            onDismiss = { renamingHabit = null },
        )
    }

    if (clearingTasks) {
        ConfirmDialog(
            title = "Clear completed",
            message = "Remove every completed task from today's list?",
            confirmLabel = "Clear",
            onConfirm = { ForgeRepo.clearCompletedTasks() },
            onDismiss = { clearingTasks = false },
        )
    }

    confirmDeletePage?.let { id ->
        ConfirmDialog(
            title = "Delete page",
            message = "Remove this page and everything on it?",
            confirmLabel = "Delete",
            danger = true,
            onConfirm = { ForgeRepo.deletePage(id) },
            onDismiss = { confirmDeletePage = null },
        )
    }

    if (showClockEditor) {
        ClockCustomizerDialog(
            initial = snapshot.clock,
            onDismiss = { showClockEditor = false },
        )
    }
}

private fun movePage(
    scope: kotlinx.coroutines.CoroutineScope,
    pages: List<dev.forge.launcher.core.HomePage>,
    current: Int,
    delta: Int,
    pagerState: androidx.compose.foundation.pager.PagerState,
) {
    val target = current + delta
    if (target !in pages.indices) return
    val order = pages.map { it.id }.toMutableList()
    val moved = order.removeAt(current)
    order.add(target, moved)
    ForgeRepo.reorderPages(order)
    scope.launch { pagerState.animateScrollToPage(target) }
}

@Composable
private fun HomeTopBar(
    pageCount: Int,
    currentPage: Int,
    onJump: (Int) -> Unit,
) {
    val palette = LocalForgePalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (pageCount > 1) {
                repeat(pageCount) { index ->
                    val selected = index == currentPage
                    Box(
                        modifier = Modifier
                            .size(if (selected) 8.dp else 6.dp)
                            .clip(CircleShape)
                            .background(if (selected) palette.accent else palette.border)
                            .clickable { onJump(index) },
                    )
                }
            }
        }
    }
}

@Composable
private fun EditingPanel(
    snapshot: Snapshot,
    pages: List<dev.forge.launcher.core.HomePage>,
    currentPage: Int,
    modifier: Modifier = Modifier,
    onJump: (Int) -> Unit,
    onAddPage: () -> Unit,
    onAddWidget: () -> Unit,
    onSetDefault: () -> Unit,
    onMoveLeft: () -> Unit,
    onMoveRight: () -> Unit,
    onDeletePage: () -> Unit,
    onDone: () -> Unit,
) {
    val palette = LocalForgePalette.current
    var minimized by remember { mutableStateOf(false) }
    val currentPageObj = pages.getOrNull(currentPage)
    val isDefault = currentPageObj?.id == snapshot.defaultPage

    if (minimized) {
        Row(
            modifier = modifier
                .padding(bottom = 16.dp)
                .clip(RoundedCornerShape(30.dp))
                .background(palette.surfaceHigh.copy(alpha = 0.95f))
                .border(1.dp, palette.border, RoundedCornerShape(30.dp))
                .clickable { minimized = false }
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Editor", color = palette.accent, style = MaterialTheme.typography.labelLarge)
        }
    } else {
        Column(
            modifier = modifier
                .padding(horizontal = 10.dp, vertical = 16.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(palette.surfaceHigh.copy(alpha = 0.95f))
                .border(1.dp, palette.border, RoundedCornerShape(20.dp))
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = false, onClick = onAddWidget, label = { Text("+ Add widget") })
                    FilterChip(selected = false, onClick = onAddPage, label = { Text("+ Add page") })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Done",
                        color = palette.accent,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onDone)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(palette.surface)
                            .clickable { minimized = true },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("_", color = palette.textMuted)
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                pages.forEachIndexed { index, _ ->
                    val selected = index == currentPage
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 4.dp)
                            .size(if (selected) 10.dp else 8.dp)
                            .clip(CircleShape)
                            .background(if (selected) palette.accent else palette.border)
                            .clickable { onJump(index) },
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!isDefault) {
                    EditAction("Set Default", onSetDefault)
                }
                if (currentPage > 0) {
                    EditAction("←", onMoveLeft)
                }
                if (currentPage < pages.size - 1) {
                    EditAction("→", onMoveRight)
                }
                if (pages.size > 1) {
                    EditAction("Delete", onDeletePage, danger = true)
                }
            }
        }
    }
}

@Composable
private fun EditAction(label: String, onClick: () -> Unit, danger: Boolean = false) {
    val palette = LocalForgePalette.current
    Text(
        text = label,
        color = if (danger) palette.danger else palette.accent,
        style = MaterialTheme.typography.labelLarge,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
    )
}

@Composable
private fun HomeItemMenuDialog(
    item: HomeItem,
    columns: Int,
    label: String,
    onResize: (Int, Int) -> Unit,
    onEditIcon: () -> Unit,
    onCustomizeClock: () -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
    onRenameFolder: (() -> Unit)? = null,
) {
    val palette = LocalForgePalette.current
    var spanX by remember(item.id) { mutableStateOf(item.spanX.coerceIn(1, columns)) }
    var spanY by remember(item.id) { mutableStateOf(item.spanY.coerceIn(1, 12)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(label) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (item.isWidget) {
                    Text("Width: $spanX", color = palette.text, style = MaterialTheme.typography.bodyMedium)
                    Slider(
                        value = spanX.toFloat(),
                        onValueChange = { spanX = it.toInt().coerceIn(1, columns) },
                        valueRange = 1f..columns.toFloat(),
                        steps = (columns - 2).coerceAtLeast(0),
                        onValueChangeFinished = { onResize(spanX, spanY) },
                    )
                    Text("Height: $spanY", color = palette.text, style = MaterialTheme.typography.bodyMedium)
                    Slider(
                        value = spanY.toFloat(),
                        onValueChange = { spanY = it.toInt().coerceIn(1, 12) },
                        valueRange = 1f..12f,
                        steps = 10,
                        onValueChangeFinished = { onResize(spanX, spanY) },
                    )
                    if (item.widget == "clock" && item.packageName?.startsWith("appwidget:") != true) {
                        TextButton(onClick = onCustomizeClock) {
                            Text("Customise clock style", color = palette.accent)
                        }
                    }
                } else {
                    if (onRenameFolder != null) {
                        TextButton(onClick = onRenameFolder) {
                            Text("Rename folder", color = palette.accent)
                        }
                    }
                    if (item.packageName != null) {
                        TextButton(onClick = onEditIcon) {
                            Text("Edit icon", color = palette.accent)
                        }
                    }
                }
                TextButton(onClick = onRemove) {
                    Text("Remove from home", color = palette.danger)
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
