package dev.forge.launcher.platform

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.forge.launcher.ForgeApp
import dev.forge.launcher.core.ForgeRepo

/**
 * Re-arms everything after the events that can invalidate in-memory or alarm
 * state: a reboot, an app update, a clock change or a timezone change.
 */
class SystemEventReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val appContext = context.applicationContext
        if (!ForgeApp.ensureEngine(appContext)) return

        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            -> {
                ForgeRepo.syncAppsAsync()
                ReminderScheduler.reschedule(appContext)
                MonitorService.sync(appContext)
            }
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            -> {
                // Fire times are absolute, so a clock change needs a rebuild.
                ReminderScheduler.reschedule(appContext)
                ForgeRepo.refreshAsync()
            }
        }
    }
}
