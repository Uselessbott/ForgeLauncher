package dev.forge.launcher.platform

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import dev.forge.launcher.ForgeApp
import dev.forge.launcher.core.ForgeCore
import dev.forge.launcher.core.ForgeRepo
import dev.forge.launcher.core.TimeCtx

/**
 * Mirrors the engine's reminder schedule onto [AlarmManager].
 *
 * Rust decides *when* each reminder fires (`reminders.schedule` returns the
 * exact epoch millis); this object only registers and cancels the alarms. The
 * whole set is rebuilt on every change, so a deleted or disabled reminder can
 * never leave a stale alarm behind.
 */
object ReminderScheduler {

    const val ACTION_REMINDER = "dev.forge.launcher.action.REMINDER"
    const val EXTRA_ID = "reminder_id"

    fun reschedule(context: Context) {
        val appContext = context.applicationContext
        if (!ForgeApp.ensureEngine(appContext)) return

        val response = ForgeCore.call("reminders.schedule", TimeCtx.payload())
        if (!ForgeCore.ok(response)) return
        val data = ForgeCore.dataObject(response)

        val alarmManager = appContext.getSystemService(AlarmManager::class.java) ?: return
        val canExact = SystemAccess.canScheduleExactAlarms(appContext)

        // Cancel every known alarm first: ids come back for all reminders.
        data.optJSONArray("cancel")?.let { cancel ->
            for (i in 0 until cancel.length()) {
                alarmManager.cancel(pendingIntent(appContext, cancel.optLong(i)))
            }
        }

        val fires = data.optJSONArray("fires") ?: return
        for (i in 0 until fires.length()) {
            val fire = fires.getJSONObject(i)
            val id = fire.optLong("id")
            val at = fire.optLong("fire_at")
            if (id <= 0 || at <= 0) continue
            val intent = pendingIntent(appContext, id)
            try {
                if (canExact) {
                    alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
                } else {
                    alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
                }
            } catch (t: SecurityException) {
                // Exact alarms were revoked between the check and the call.
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
            }
        }
    }

    fun cancelAll(context: Context) {
        val appContext = context.applicationContext
        val alarmManager = appContext.getSystemService(AlarmManager::class.java) ?: return
        if (!ForgeApp.ensureEngine(appContext)) return
        val response = ForgeCore.call("reminders.schedule", TimeCtx.payload())
        if (!ForgeCore.ok(response)) return
        val cancel = ForgeCore.dataObject(response).optJSONArray("cancel") ?: return
        for (i in 0 until cancel.length()) {
            alarmManager.cancel(pendingIntent(appContext, cancel.optLong(i)))
        }
    }

    private fun pendingIntent(context: Context, id: Long): PendingIntent {
        val intent = Intent(context, ReminderReceiver::class.java).apply {
            action = ACTION_REMINDER
            data = Uri.parse("forge://reminder/$id")
            putExtra(EXTRA_ID, id)
        }
        return PendingIntent.getBroadcast(
            context,
            id.toInt(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}

/**
 * Delivers one reminder: the engine decides whether it is a genuine fire (it
 * de-duplicates alarms delivered twice), the notification is posted, and the
 * schedule is rebuilt for the next interval.
 */
class ReminderReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ReminderScheduler.ACTION_REMINDER) return
        val id = intent.getLongExtra(ReminderScheduler.EXTRA_ID, -1L)
        if (id <= 0) return

        val appContext = context.applicationContext
        if (!ForgeApp.ensureEngine(appContext)) return

        val response = ForgeCore.call("reminders.fired", TimeCtx.payload("id" to id))
        if (ForgeCore.ok(response)) {
            val data = ForgeCore.dataObject(response)
            if (data.optBoolean("notify", false)) {
                Notifications.ensureChannels(appContext)
                Notifications.notifyReminder(
                    appContext,
                    id,
                    data.optString("title"),
                    data.optString("description"),
                )
            }
            ForgeRepo.refreshAsync()
        }

        // Rebuild the full schedule so the next interval is always armed.
        ReminderScheduler.reschedule(appContext)
    }
}
