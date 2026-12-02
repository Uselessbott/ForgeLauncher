package dev.forge.launcher.platform

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import dev.forge.launcher.MainActivity
import dev.forge.launcher.R

/**
 * Every notification the launcher can post, in one place.
 *
 * Three channels keep the user in control: the silent usage-tracking channel
 * (the foreground service), reminders and limit alerts. Nothing here is
 * marketing or "engagement" — only information the user explicitly configured.
 */
object Notifications {

    const val CHANNEL_TRACKING = "tracking"
    const val CHANNEL_REMINDERS = "reminders"
    const val CHANNEL_LIMITS = "limits"
    const val CHANNEL_USAGE_REMINDERS = "usage_reminders"

    /** Id of the ongoing foreground-service notification. */
    const val TRACKING_ID = 1000

    private const val REMINDER_BASE = 2000
    private const val WARNING_BASE = 3000
    private const val LIMIT_BASE = 4000
    private const val USAGE_REMINDER_BASE = 5000

    /** How long a heads-up usage reminder stays on screen before dismissing. */
    private const val USAGE_REMINDER_TIMEOUT_MS = 4500L

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_TRACKING,
                context.getString(R.string.tracking_channel),
                NotificationManager.IMPORTANCE_MIN,
            ).apply {
                description = "Keeps the usage monitor and floating timer alive."
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_SECRET
            },
        )
        // Reminders and limits have to be able to appear *on screen*, which needs
        // high importance. Android never raises a channel's importance once the
        // channel exists, so a channel created by an older build is replaced once
        // (that is why they used to arrive as silent shade-only entries).
        ensureHeadsUpChannel(
            manager = manager,
            id = CHANNEL_REMINDERS,
            name = context.getString(R.string.reminders_channel),
            description = "Recurring reminders you created in Forge.",
        ) { channel -> channel.enableVibration(true) }

        ensureHeadsUpChannel(
            manager = manager,
            id = CHANNEL_LIMITS,
            name = context.getString(R.string.limits_channel),
            description = "Warnings and daily limits for timed applications.",
        ) { channel -> channel.enableVibration(true) }

        // Heads-up category reminders: high importance so Android shows them over
        // the current app, but silent — no sound, no vibration, no badge.
        ensureHeadsUpChannel(
            manager = manager,
            id = CHANNEL_USAGE_REMINDERS,
            name = context.getString(R.string.usage_reminders_channel),
            description = "Break and time-check reminders while an app is in use.",
        ) { channel ->
            channel.setSound(null, null)
            channel.enableVibration(false)
            channel.setShowBadge(false)
        }
    }

    private fun ensureHeadsUpChannel(
        manager: NotificationManager,
        id: String,
        name: String,
        description: String,
        configure: (NotificationChannel) -> Unit,
    ) {
        val desired = NotificationManager.IMPORTANCE_HIGH
        val existing = manager.getNotificationChannel(id)
        if (existing != null && existing.importance < desired) {
            manager.deleteNotificationChannel(id)
        }
        manager.createNotificationChannel(
            NotificationChannel(id, name, desired).apply {
                this.description = description
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                configure(this)
            },
        )
    }

    /**
     * Posts a real heads-up notification so the user can check that banners are
     * allowed for this app in the system settings.
     */
    fun notifyTest(context: Context) {
        ensureChannels(context)
        val notification = NotificationCompat.Builder(context, CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Notifications work")
            .setContentText("This banner should appear on screen for a few seconds.")
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText("If you only see this in the shade, allow banners for Forge in the system notification settings."),
            )
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setTimeoutAfter(6000L)
            .setContentIntent(openLauncher(context))
            .build()
        post(context, 1900, notification)
    }

    /** The silent, ongoing notification that keeps [MonitorService] alive. */
    fun tracking(context: Context, text: String): Notification =
        NotificationCompat.Builder(context, CHANNEL_TRACKING)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(text)
            .setOngoing(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openLauncher(context))
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()

    fun notifyReminder(context: Context, id: Long, title: String, description: String) {
        val heading = title.ifBlank { "Reminder" }
        val body = description.ifBlank { "It's time." }
        val notification = NotificationCompat.Builder(context, CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(heading)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(openLauncher(context))
            .build()
        post(context, REMINDER_BASE + (id % 1000).toInt(), notification)
    }

    fun notifyWarning(context: Context, packageName: String, label: String, remainingSeconds: Long) {
        val notification = NotificationCompat.Builder(context, CHANNEL_LIMITS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("$label is running low")
            .setContentText("${formatRemaining(remainingSeconds)} left today.")
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setContentIntent(openLauncher(context))
            .build()
        post(context, WARNING_BASE + bucket(packageName), notification)
    }

    fun notifyLimitReached(context: Context, packageName: String, label: String) {
        val notification = NotificationCompat.Builder(context, CHANNEL_LIMITS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("$label has reached its limit")
            .setContentText("It is hidden from the launcher until tomorrow.")
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText("$label is hidden from the launcher until its next reset. You can lift the limit from Settings → Time limits."),
            )
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setContentIntent(openLauncher(context))
            .build()
        post(context, LIMIT_BASE + bucket(packageName), notification)
    }

    fun cancelTracking(context: Context) {
        NotificationManagerCompat.from(context).cancel(TRACKING_ID)
    }

    /**
     * A small, silent heads-up reminder shown above whatever the user is doing.
     *
     * It carries no action buttons — no Continue/Exit/Later — auto-dismisses
     * after a few seconds, and can be swiped away. Re-posting the same id
     * replaces the previous one so the shade never fills with duplicates.
     */
    fun notifyUsageReminder(context: Context, packageName: String, title: String, message: String) {
        val notification = NotificationCompat.Builder(context, CHANNEL_USAGE_REMINDERS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title.ifBlank { "Usage reminder" })
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setTimeoutAfter(USAGE_REMINDER_TIMEOUT_MS)
            .setContentIntent(openLauncher(context))
            .build()
        post(context, USAGE_REMINDER_BASE + bucket(packageName), notification)
    }

    private fun post(context: Context, id: Int, notification: Notification) {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        try {
            manager.notify(id, notification)
        } catch (t: SecurityException) {
            // POST_NOTIFICATIONS not granted: the alert is simply skipped.
        }
    }

    private fun openLauncher(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        return PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /** Stable, small, non-negative notification id derived from a package name. */
    private fun bucket(packageName: String): Int = packageName.hashCode() and 0x3FF

    private fun formatRemaining(seconds: Long): String {
        if (seconds <= 0) return "0m"
        if (seconds < 60) return "less than a minute"
        val minutes = seconds / 60
        val hours = minutes / 60
        val rest = minutes % 60
        return when {
            hours == 0L -> "${minutes}m"
            rest == 0L -> "${hours}h"
            else -> "${hours}h ${rest}m"
        }
    }
}
