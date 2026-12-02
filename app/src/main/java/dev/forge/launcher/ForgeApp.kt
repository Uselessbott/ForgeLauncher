package dev.forge.launcher

import android.app.Application
import android.content.Context
import android.content.pm.LauncherApps
import android.os.UserHandle
import dev.forge.launcher.core.ForgeCore
import dev.forge.launcher.core.ForgeRepo
import dev.forge.launcher.platform.MonitorService
import dev.forge.launcher.platform.Notifications
import dev.forge.launcher.platform.ReminderScheduler
import java.io.File

/**
 * Process entry point.
 *
 * The Rust engine is opened synchronously here — before any activity, service
 * or receiver can call into it — and the UI repository is attached. Channels
 * are created and alarms/monitor re-armed so the launcher is fully functional
 * the moment the process exists, even when it was started by an alarm.
 */
class ForgeApp : Application() {

    override fun onCreate() {
        super.onCreate()
        ensureEngine(this)
        Notifications.ensureChannels(this)
        ForgeRepo.attach(this)
        registerPackageChanges()
        ReminderScheduler.reschedule(this)
        MonitorService.sync(this)
    }

    /**
     * LauncherApps tells us when applications appear or disappear, which is the
     * only reliable way to keep the grid current without polling the package
     * manager.
     */
    private fun registerPackageChanges() {
        val launcherApps = getSystemService(LauncherApps::class.java) ?: return
        val callback = object : LauncherApps.Callback() {
            override fun onPackageAdded(packageName: String?, user: UserHandle?) = resync()
            override fun onPackageRemoved(packageName: String?, user: UserHandle?) = resync()
            override fun onPackageChanged(packageName: String?, user: UserHandle?) = resync()
            override fun onPackagesAvailable(
                packageNames: Array<out String>?,
                user: UserHandle?,
                replacing: Boolean,
            ) = resync()

            override fun onPackagesUnavailable(
                packageNames: Array<out String>?,
                user: UserHandle?,
                replacing: Boolean,
            ) = resync()

            private fun resync() {
                ForgeRepo.syncAppsAsync()
            }
        }
        launcherApps.registerCallback(callback)
    }

    companion object {
        @Volatile
        private var engineReady = false

        /** Opens the engine once; safe to call from any thread or component. */
        @Synchronized
        fun ensureEngine(context: Context): Boolean {
            if (engineReady) return true
            return try {
                val dbPath = File(context.applicationContext.filesDir, "forge.db").absolutePath
                val response = ForgeCore.init(dbPath)
                engineReady = ForgeCore.ok(response)
                if (!engineReady) {
                    android.util.Log.e("ForgeApp", "engine init failed: ${ForgeCore.error(response)}")
                }
                engineReady
            } catch (t: Throwable) {
                android.util.Log.e("ForgeApp", "engine init crashed", t)
                false
            }
        }
    }
}
