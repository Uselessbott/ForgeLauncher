package dev.forge.launcher

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import dev.forge.launcher.core.ForgeRepo
import dev.forge.launcher.core.Snapshot
import dev.forge.launcher.ui.DragOverlay
import dev.forge.launcher.ui.ForgeTheme
import dev.forge.launcher.ui.HomeScreen
import dev.forge.launcher.ui.LocalAppIcons
import dev.forge.launcher.ui.LocalDragController
import dev.forge.launcher.ui.LocalForgePalette
import dev.forge.launcher.ui.SettingsScreen
import dev.forge.launcher.ui.rememberDragController

/**
 * The launcher activity: a thin shell around the Compose tree.
 *
 * The Rust engine is opened by [ForgeApp] before this activity exists, so all
 * that happens here is drawing the current snapshot and nudging the engine to
 * republish whenever the launcher returns to the foreground.
 */
class MainActivity : ComponentActivity() {

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The launcher draws edge to edge; content is inset inside Compose.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContent { ForgeRoot() }
        requestNotificationsIfNeeded()
    }

    override fun onResume() {
        super.onResume()
        // Synchronise installed applications and time-sensitive state
        // (streaks, limits, reminder windows) when returning to the foreground.
        ForgeRepo.syncAppsAsync()
        ForgeRepo.refreshAsync()
        // Re-arm the monitor: usage access, the overlay permission or a timer can
        // have been granted while the launcher was in the background, and the
        // service is the only thing that shows the floating timer.
        ForgeRepo.syncMonitor()
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        // Pressing Home on an already-running launcher must return to the
        // default page with the drawer/settings closed, not restore stale UI.
        if (intent.hasCategory(android.content.Intent.CATEGORY_HOME)) {
            ForgeRepo.refreshAsync()
        }
    }

    /**
     * POST_NOTIFICATIONS is a normal runtime permission on API 33+. Asking once
     * here is enough: reminders and limit alerts simply stay silent if the user
     * declines, and the toggle remains available in system settings.
     */
    private fun requestNotificationsIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

@Composable
private fun ForgeRoot() {
    val snapshot = ForgeRepo.snapshot
    val error = ForgeRepo.lastError

    ForgeTheme(palette = snapshot.theme, fontScale = snapshot.settings.fontScale) {
        val palette = LocalForgePalette.current
        val controller = rememberDragController()
        // Indexed once per snapshot so each icon cell is an O(1) lookup.
        val iconIndex = remember(snapshot.appIcons) {
            snapshot.appIcons.associateBy { it.packageName }
        }
        Surface(modifier = Modifier.fillMaxSize(), color = palette.bg) {
            CompositionLocalProvider(
                LocalDragController provides controller,
                LocalAppIcons provides iconIndex,
            ) {
                // The overlay lives outside the safe-drawing inset so its window
                // coordinates line up with the drop targets the cells register.
                Box(modifier = Modifier.fillMaxSize()) {
                    Box(modifier = Modifier.fillMaxSize().safeDrawingPadding()) {
                        if (snapshot.loaded) {
                            LauncherContent(snapshot)
                        } else {
                            BootState(error)
                        }
                    }
                    DragOverlay(controller)
                }
            }
        }
    }
}

/** Home and Settings, with back navigation between them. */
@Composable
private fun LauncherContent(snapshot: Snapshot) {
    var showSettings by rememberSaveable { mutableStateOf(false) }
    if (showSettings) {
        BackHandler { showSettings = false }
        SettingsScreen(snapshot = snapshot, onBack = { showSettings = false })
    } else {
        HomeScreen(snapshot = snapshot, onOpenSettings = { showSettings = true })
    }
}

/**
 * Shown for the instant between the process starting and the engine's first
 * snapshot. If the engine reports a problem instead, the same surface offers a
 * retry rather than leaving the user on an endless spinner.
 */
@Composable
private fun BootState(error: String?) {
    val palette = LocalForgePalette.current
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (error == null) {
            CircularProgressIndicator(color = palette.accent)
            Spacer(Modifier.height(18.dp))
            Text(
                "Starting Forge…",
                color = palette.textMuted,
                style = MaterialTheme.typography.bodyMedium,
            )
        } else {
            Text(
                "Forge could not start",
                color = palette.text,
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                error,
                color = palette.textMuted,
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(16.dp))
            TextButton(onClick = {
                ForgeRepo.clearError()
                ForgeRepo.refreshAsync()
            }) {
                Text("Try again", color = palette.accent)
            }
        }
    }
}
