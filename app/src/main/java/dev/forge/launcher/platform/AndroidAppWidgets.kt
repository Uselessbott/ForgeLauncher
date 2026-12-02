package dev.forge.launcher.platform

import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.content.Intent
import android.view.ViewGroup

/** Small bridge to Android's native widget host; widgets remain entirely on-device. */
object AndroidAppWidgets {
    const val HOST_ID = 0x464F5247
    const val EXTRA_ID = AppWidgetManager.EXTRA_APPWIDGET_ID
    private var host: AppWidgetHost? = null

    @Synchronized
    fun host(context: Context): AppWidgetHost = host ?: AppWidgetHost(context.applicationContext, HOST_ID)
        .also { host = it; it.startListening() }

    fun pickerIntent(context: Context): Intent {
        val id = host(context).allocateAppWidgetId()
        return Intent(AppWidgetManager.ACTION_APPWIDGET_PICK)
            .putExtra(EXTRA_ID, id)
    }

    fun abandon(context: Context, id: Int) {
        host(context).deleteAppWidgetId(id)
    }

    fun createView(context: Context, id: Int): AppWidgetHostView? {
        val manager = AppWidgetManager.getInstance(context)
        val info = manager.getAppWidgetInfo(id) ?: return null
        return host(context).createView(context, id, info).apply {
            setAppWidget(id, info)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
    }

    fun provider(context: Context, id: Int): AppWidgetProviderInfo? =
        AppWidgetManager.getInstance(context).getAppWidgetInfo(id)

    /**
     * The name the widget provider gives itself ("Weather", "Analog clock", …).
     *
     * Widgets share the engine's generic `widget` column, so this is what the
     * launcher shows for an installed widget: the provider's own label, falling
     * back to the owning application's name.
     */
    fun label(context: Context, id: Int): String? {
        val info = provider(context, id) ?: return null
        val manager = context.packageManager
        val fromWidget = runCatching { info.loadLabel(manager)?.toString()?.trim() }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }
        if (fromWidget != null) return fromWidget
        return runCatching {
            val application = manager.getApplicationInfo(info.provider.packageName, 0)
            manager.getApplicationLabel(application).toString()
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    /** Converts the provider's minimum dp size to workspace cell spans. */
    fun minimumSpan(context: Context, id: Int, columns: Int, cellHeightDp: Int = 84): Pair<Int, Int> {
        val info = provider(context, id) ?: return 2 to 2
        val resources = context.resources
        val screenWidthDp = resources.configuration.screenWidthDp.takeIf { it > 0 }
            ?: (resources.displayMetrics.widthPixels / resources.displayMetrics.density).toInt()
        val cellWidthDp = (screenWidthDp / columns.coerceAtLeast(1)).coerceAtLeast(1)
        return ((info.minWidth + cellWidthDp - 1) / cellWidthDp).coerceIn(1, columns) to
            ((info.minHeight + cellHeightDp - 1) / cellHeightDp).coerceAtLeast(1)
    }
}
