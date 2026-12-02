package dev.forge.launcher.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.forge.launcher.core.DockItem
import dev.forge.launcher.core.Snapshot

/**
 * The persistent bottom dock.
 *
 * It sits below every page, holds a customisable set of application shortcuts
 * and doubles as the drawer handle: swiping up on it opens the application
 * drawer. Shortcuts can be reordered by dragging, removed from their menu, and
 * added by dropping an application onto the dock.
 */
@Composable
fun Dock(
    snapshot: Snapshot,
    onOpenDrawer: () -> Unit,
    onLaunch: (String) -> Unit,
    onItemMenu: (DockItem) -> Unit,
    onDrop: (DragSession, String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val controller = LocalDragController.current
    val palette = LocalForgePalette.current
    val settings = snapshot.settings
    // A limited application disappears from the dock until its reset time too.
    val items = snapshot.dock.filter { !snapshot.isRestricted(it.packageName) }
    val columns = settings.dockColumns
    var dragTotal by remember { mutableStateOf(0f) }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(palette.surface.copy(alpha = 0.7f))
            .dropTarget(controller, "dock")
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragStart = { dragTotal = 0f },
                    onDragEnd = { dragTotal = 0f },
                    onDragCancel = { dragTotal = 0f },
                ) { change, amount ->
                    // Never open the drawer while an item is being carried.
                    // A drag that originated inside a home-screen folder must be
                    // able to finish on the home screen without the dock's
                    // swipe-up gesture hijacking it.
                    if (controller.active) {
                        dragTotal = 0f
                    } else {
                        dragTotal += amount
                        if (dragTotal < -36f) {
                            change.consume()
                            onOpenDrawer()
                        }
                    }
                }
            },
    ) {
        if (items.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxWidth().height(58.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "Swipe up for all apps",
                    color = palette.textMuted,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        } else {
            val slot = (maxWidth - 8.dp) / columns
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Start,
            ) {
                items.forEachIndexed { index, item ->
                    DockSlot(
                        snapshot = snapshot,
                        item = item,
                        index = index,
                        width = slot,
                        showLabel = settings.dockLabels,
                        onLaunch = onLaunch,
                        onItemMenu = onItemMenu,
                        onDrop = onDrop,
                    )
                }
            }
        }
    }
}

@Composable
private fun DockSlot(
    snapshot: Snapshot,
    item: DockItem,
    index: Int,
    width: Dp,
    showLabel: Boolean,
    onLaunch: (String) -> Unit,
    onItemMenu: (DockItem) -> Unit,
    onDrop: (DragSession, String?) -> Unit,
) {
    val controller = LocalDragController.current
    val palette = LocalForgePalette.current
    val settings = snapshot.settings
    val entry = snapshot.appFor(item.packageName)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
            .width(width)
            .dropTarget(controller, "dock_slot:$index")
            .tapDragGestures(
                controller = controller,
                source = DragSource.DOCK,
                payload = {
                    DragPayload.DockEntry(
                        packageName = item.packageName,
                        label = entry?.label ?: item.packageName,
                        category = entry?.category ?: "app",
                    )
                },
                onDrop = onDrop,
                onTap = { onLaunch(item.packageName) },
                onLongPress = { onItemMenu(item) },
            )
            .padding(vertical = 6.dp),
    ) {
        PackageIcon(
            packageName = item.packageName,
            category = entry?.category ?: "app",
            style = settings.iconStyle,
            tint = palette.iconStroke,
            size = 30.dp,
        )
        if (showLabel) {
            Text(
                text = entry?.label ?: item.packageName,
                color = palette.textMuted,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}
