package dev.forge.launcher.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.forge.launcher.core.AppEntry
import dev.forge.launcher.core.TimerInfo

/**
 * The primary way to reach applications: a compact, paged grid of themed
 * linear icons. A short tap launches; a long press opens the per-app sheet.
 */
@Composable
fun AppGrid(
    apps: List<AppEntry>,
    columns: Int,
    iconSize: Dp,
    showLabels: Boolean,
    iconStyle: String,
    onLaunch: (AppEntry) -> Unit,
    onLongPress: (AppEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (apps.isEmpty()) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                "No applications",
                color = LocalForgePalette.current.textMuted,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        return
    }
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns.coerceIn(3, 7)),
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        items(apps, key = { it.packageName }) { entry ->
            AppCell(
                entry = entry,
                iconSize = iconSize,
                showLabels = showLabels,
                iconStyle = iconStyle,
                onLaunch = { onLaunch(entry) },
                onLongPress = { onLongPress(entry) },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AppCell(
    entry: AppEntry,
    iconSize: Dp,
    showLabels: Boolean,
    iconStyle: String,
    onLaunch: () -> Unit,
    onLongPress: () -> Unit,
) {
    val palette = LocalForgePalette.current
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .combinedClickable(onClick = onLaunch, onLongClick = onLongPress)
            .padding(vertical = 8.dp, horizontal = 2.dp),
    ) {
        Box(
            modifier = Modifier
                .size(iconSize + 18.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(palette.surface.copy(alpha = 0.55f)),
            contentAlignment = Alignment.Center,
        ) {
            AppIcon(
                entry = entry,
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
        }
        if (showLabels) {
            Text(
                text = entry.label,
                color = palette.textMuted,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 6.dp, start = 2.dp, end = 2.dp),
            )
        }
    }
}

/** The long-press menu for one application. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppActionSheet(
    entry: AppEntry,
    timer: TimerInfo?,
    usedToday: Long = 0L,
    inDock: Boolean = false,
    onDismiss: () -> Unit,
    onLaunch: () -> Unit,
    onHide: () -> Unit,
    onRename: () -> Unit,
    onIcon: () -> Unit,
    onTimer: () -> Unit,
    onUsage: () -> Unit,
    onRestore: () -> Unit,
    onAddHome: () -> Unit,
    onAddDock: () -> Unit,
    onRemoveDock: () -> Unit = {},
) {
    val palette = LocalForgePalette.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = palette.surfaceHigh,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppIcon(entry = entry, style = "linear", tint = palette.iconStroke, size = 26.dp)
                Column(modifier = Modifier.padding(start = 12.dp)) {
                    Text(entry.label, color = palette.text, style = MaterialTheme.typography.titleMedium)
                    Text(entry.packageName, color = palette.textMuted, style = MaterialTheme.typography.labelSmall)
                }
            }
            if (timer != null) {
                Text(
                    "Used ${formatDuration(timer.usedSeconds)} of ${formatDuration(timer.limitSeconds)} today",
                    color = if (timer.restricted) palette.danger else palette.textMuted,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 10.dp),
                )
            } else if (usedToday > 0L) {
                // Every app accumulates screen time, not only limited ones.
                Text(
                    "Used ${formatDuration(usedToday)} today",
                    color = palette.textMuted,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 10.dp),
                )
            }
            SheetAction("Open", onClick = onLaunch)
            SheetAction("Add to home", onClick = onAddHome)
            if (inDock) {
                SheetAction("Remove from dock", danger = true, onClick = onRemoveDock)
            } else {
                SheetAction("Add to dock", onClick = onAddDock)
            }
            SheetAction(
                if (timer == null) "Set daily limit" else "Edit daily limit",
                onClick = onTimer,
            )
            SheetAction("Category & reminders", onClick = onUsage)
            if (timer != null && (timer.restricted || timer.usedSeconds > 0)) {
                SheetAction("Reset usage now", onClick = onRestore)
            }
            SheetAction("Rename", onClick = onRename)
            SheetAction("Edit icon", onClick = onIcon)
            SheetAction(
                if (entry.hidden) "Show in launcher" else "Hide from launcher",
                danger = !entry.hidden,
                onClick = onHide,
            )
        }
    }
}

@Composable
private fun SheetAction(label: String, danger: Boolean = false, onClick: () -> Unit) {
    val palette = LocalForgePalette.current
    Text(
        text = label,
        color = if (danger) palette.danger else palette.text,
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 14.dp),
    )
}
