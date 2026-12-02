package dev.forge.launcher.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Pre-rendered launcher glyphs.
 *
 * This is the Compose equivalent of what Launcher3 does in `IconCache` and
 * `BubbleTextView`: an icon is rasterised **once** at the exact pixel size it
 * will be drawn at, tinted once, and its bitmap is handed to the render thread
 * with `Bitmap.prepareToDraw()` before it ever reaches the screen. Binding a
 * cell then only draws a ready bitmap — no scaling, no tinting, no GPU upload
 * while the list is scrolling.
 *
 * Entries are keyed by glyph + style + pixel size + tint, so a size change
 * simply produces a different set of entries.
 */
object GlyphCache {
    private const val MAX_BYTES = 8 * 1024 * 1024

    private val cache = object : LruCache<String, ImageBitmap>(MAX_BYTES) {
        override fun sizeOf(key: String, value: ImageBitmap): Int =
            value.width * value.height * 4
    }

    /** Cache lookup only — never rasterises, so composition never blocks the UI thread. */
    fun peek(glyph: String, style: String, sizePx: Int, tint: Int): ImageBitmap? {
        if (sizePx <= 0) return null
        return cache.get("$glyph/$style/$sizePx/$tint")
    }

    /**
     * Returns the cached glyph, rasterising it off the main thread on a miss.
     *
     * Rasterising inside composition was the last main-thread stall during a fast
     * fling: `Bitmap.createBitmap` + a vector draw + a forced GPU upload costs
     * milliseconds, and a fling can present a dozen new cells in one frame.
     */
    suspend fun load(
        context: Context,
        glyph: String,
        style: String,
        sizePx: Int,
        tint: Int,
    ): ImageBitmap? {
        if (sizePx <= 0) return null
        val key = "$glyph/$style/$sizePx/$tint"
        cache.get(key)?.let { return it }
        val appContext = context.applicationContext
        return withContext(Dispatchers.Default) {
            cache.get(key) ?: render(appContext, glyph, style, sizePx, tint)?.also { cache.put(key, it) }
        }
    }

    /**
     * Rasterises the glyphs a screen is about to show, off the main thread, so the
     * first scroll of the drawer never pays for it.
     */
    suspend fun prewarm(
        context: Context,
        glyphs: Collection<String>,
        style: String,
        sizePx: Int,
        tint: Int,
    ) {
        if (sizePx <= 0 || glyphs.isEmpty()) return
        glyphs.forEach { load(context, it, style, sizePx, tint) }
    }

    private fun render(
        context: Context,
        glyph: String,
        style: String,
        sizePx: Int,
        tint: Int,
    ): ImageBitmap? {
        val drawable = ContextCompat.getDrawable(
            context,
            ForgeIconResources.drawable(glyph, style),
        ) ?: return null
        val bitmap = try {
            Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        } catch (t: Throwable) {
            return null
        }
        val canvas = Canvas(bitmap)
        // The icon resources are monochrome: draw them through a SRC_IN layer so
        // the tint is applied once, at raster time, instead of every frame.
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            colorFilter = PorterDuffColorFilter(tint, PorterDuff.Mode.SRC_IN)
        }
        val layer = canvas.saveLayer(0f, 0f, sizePx.toFloat(), sizePx.toFloat(), paint)
        drawable.setBounds(0, 0, sizePx, sizePx)
        drawable.draw(canvas)
        canvas.restoreToCount(layer)
        // Launcher3 does exactly this on bind: upload now, not on the first frame
        // the icon is composited.
        bitmap.prepareToDraw()
        return bitmap.asImageBitmap()
    }
}
