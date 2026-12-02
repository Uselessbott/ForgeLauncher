package dev.forge.launcher.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.PathParser
import androidx.core.graphics.drawable.toBitmap
import dev.forge.launcher.core.AppEntry
import dev.forge.launcher.core.AppIconConfig
import dev.forge.launcher.core.parseColor
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Per-application icon customisations, published once per snapshot.
 *
 * Reading a `package -> config` map from a CompositionLocal keeps every icon
 * cell independent of the global snapshot state, so a snapshot change never
 * recomposes a grid full of icons and each lookup is O(1) instead of a scan.
 */
val LocalAppIcons = staticCompositionLocalOf<Map<String, AppIconConfig>> { emptyMap() }

/**
 * The launcher's icon set.
 *
 * Category glyphs are vector resources. Per-app customisations are layered on
 * top by PackageIcon.
 */
object ForgeIcons {
    fun resource(category: String): Int =
        ForgeIconResources.drawable(category, "linear")

    fun resource(category: String, style: String): Int =
        ForgeIconResources.drawable(category, style)
}

@Composable
fun CategoryGlyph(
    category: String,
    tint: Color,
    size: Dp,
    modifier: Modifier = Modifier,
    style: String = "linear",
) {
    Image(
        painter = painterResource(ForgeIcons.resource(category, style)),
        contentDescription = null,
        colorFilter = ColorFilter.tint(tint),
        modifier = modifier.size(size),
    )
}

private fun iconTint(config: AppIconConfig?, fallback: Color): Color =
    if (config != null && config.fgColor.isNotBlank()) {
        parseColor(config.fgColor, fallback)
    } else {
        fallback
    }

/**
 * Loads package icons and imported images asynchronously.
 *
 * The composable only reads an already-cached bitmap during composition.
 * Disk decoding and PackageManager icon retrieval happen on Dispatchers.IO.
 */
@Composable
fun PackageIcon(
    packageName: String,
    category: String,
    style: String,
    tint: Color,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current.applicationContext
    val config = LocalAppIcons.current[packageName]
    val shape = RoundedCornerShape(size * 0.22f)

    val source = config?.source ?: if (style == "original") "original" else "library"

    val bitmapKey: String? = when (source) {
        "original" -> "pkg:$packageName"
        "image" -> config?.imagePath?.takeIf { it.isNotBlank() }?.let { "file:$it" }
        else -> null
    }

    val bitmap = if (bitmapKey != null) {
        val key = bitmapKey
        rememberIconBitmap(key) {
            when (source) {
                "original" -> IconCache.loadOriginal(context, packageName)
                "image" -> config?.imagePath?.let { IconCache.loadImage(context, it) }
                else -> null
            }
        }
    } else {
        null
    }

    val glyph: @Composable () -> Unit = {
        when (source) {
            "original" -> {
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap,
                        contentDescription = null,
                        modifier = Modifier.size(size),
                    )
                }
            }

            "image" -> {
                if (bitmap != null && config != null) {
                    CroppedImageIcon(bitmap, config, size)
                }
            }

            else -> {
                val key = config?.iconKey ?: category
                val glyphStyle = (config?.style ?: style).let { if (it == "original") "linear" else it }
                val glyphTint = iconTint(config, tint)
                // Pre-rendered bitmap (Launcher3-style icon cache): drawing a cell
                // then costs one bitmap blit instead of a vector draw per frame.
                // A miss is rasterised on a worker thread, never in composition.
                val glyphPx = with(LocalDensity.current) { size.roundToPx() }
                val tintArgb = glyphTint.toArgb()
                var cached by remember(key, glyphStyle, glyphPx, tintArgb) {
                    mutableStateOf(GlyphCache.peek(key, glyphStyle, glyphPx, tintArgb))
                }
                LaunchedEffect(key, glyphStyle, glyphPx, tintArgb) {
                    if (cached == null) {
                        cached = GlyphCache.load(context, key, glyphStyle, glyphPx, tintArgb)
                    }
                }
                val bitmap = cached
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap,
                        contentDescription = null,
                        modifier = Modifier.size(size),
                    )
                } else {
                    CategoryGlyph(
                        category = key,
                        tint = glyphTint,
                        size = size,
                        style = glyphStyle,
                    )
                }
            }
        }
    }

    IconBackdrop(
        config = config,
        size = size,
        shape = shape,
        modifier = modifier,
        content = glyph,
    )
}

/**
 * A small composable bridge around the process-wide cache.
 * produceState cancels the UI collection when the item leaves composition;
 * the actual blocking work is dispatched away from the main thread.
 */
@Composable
private fun rememberIconBitmap(
    key: String,
    loader: suspend () -> ImageBitmap?,
): ImageBitmap? {
    val cached = IconCache.get(key)

    val state = produceState<ImageBitmap?>(initialValue = cached, key1 = key) {
        if (value == null) {
            value = withContext(Dispatchers.IO) {
                loader()
            }
        }
    }
    return state.value
}

/** Paints an optional custom background and outline behind an icon glyph. */
@Composable
private fun IconBackdrop(
    config: AppIconConfig?,
    size: Dp,
    shape: RoundedCornerShape,
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    val backgroundColor = config?.bgColor
        ?.takeIf { it.isNotBlank() }
        ?.let { parseColor(it) }

    val outline = config?.outlineColor
        ?.takeIf { it.isNotBlank() }
        ?.let { parseColor(it) }

    val stroke = config?.stroke ?: 0f
    val contentPadding = (config?.padding ?: 0).dp

    var box = modifier
        .size(size)
        .clip(shape)

    if (backgroundColor != null) {
        box = box.background(backgroundColor)
    }

    if (outline != null && stroke > 0f) {
        box = box.border(stroke.dp, outline, shape)
    }

    Box(
        modifier = box.padding(contentPadding),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

/** Renders a stored customisation directly, for the editor's live preview. */
@Composable
fun CustomIconPreview(
    config: AppIconConfig,
    tint: Color,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current.applicationContext
    val shape = RoundedCornerShape(size * 0.22f)

    val bitmapKey = when (config.source) {
        "original" -> "pkg:${config.packageName}"
        "image" -> config.imagePath
            .takeIf { it.isNotBlank() }
            ?.let { "file:$it" }
        else -> null
    }

    val bitmap = bitmapKey?.let { key ->
        rememberIconBitmap(key) {
            when (config.source) {
                "original" -> IconCache.loadOriginal(context, config.packageName)
                "image" -> config.imagePath
                    .takeIf { it.isNotBlank() }
                    ?.let { IconCache.loadImage(context, it) }
                else -> null
            }
        }
    }

    val glyph: @Composable () -> Unit = {
        when (config.source) {
            "original" -> {
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap,
                        contentDescription = null,
                        modifier = Modifier.size(size),
                    )
                } else {
                    CategoryGlyph("app", tint, size)
                }
            }

            "image" -> {
                if (bitmap != null) {
                    CroppedImageIcon(bitmap, config, size)
                } else {
                    CategoryGlyph("app", tint, size)
                }
            }

            else -> CategoryGlyph(
                category = config.iconKey.ifBlank { "app" },
                tint = iconTint(config, tint),
                size = size,
                style = if (config.style == "original") "linear" else config.style,
            )
        }
    }

    IconBackdrop(
        config = config,
        size = size,
        shape = shape,
        modifier = modifier,
        content = glyph,
    )
}

/** An imported image rendered with its configured crop and offset. */
@Composable
private fun CroppedImageIcon(
    bitmap: ImageBitmap,
    config: AppIconConfig,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(size * 0.22f)

    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .clipToBounds(),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            bitmap = bitmap,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(size)
                .scale(config.cropScale.coerceAtLeast(0.2f))
                .offset(
                    x = size * config.cropOffsetX,
                    y = size * config.cropOffsetY,
                ),
        )
    }
}

/** Common entry point for callers that already have an AppEntry. */
@Composable
fun AppIcon(
    entry: AppEntry,
    style: String,
    tint: Color,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    PackageIcon(
        packageName = entry.packageName,
        category = entry.category,
        style = style,
        tint = tint,
        size = size,
        modifier = modifier,
    )
}

/**
 * Process-wide bitmap cache. Its limit is measured in bytes, not entries.
 *
 * Android's LruCache synchronizes its own get/put/remove operations. Duplicate
 * loads can still occur if several cells request the same uncached icon at the
 * same time, but the result is safely shared after the first insertion.
 */
internal object IconCache {
    private const val CACHE_SIZE_BYTES = 12 * 1024 * 1024
    private const val PACKAGE_ICON_EDGE = 144

    private val cache = object : LruCache<String, ImageBitmap>(CACHE_SIZE_BYTES) {
        override fun sizeOf(key: String, value: ImageBitmap): Int {
            return (value.width.toLong() * value.height.toLong() * 4L)
                .coerceAtMost(Int.MAX_VALUE.toLong())
                .toInt()
        }
    }

    fun get(key: String): ImageBitmap? = cache.get(key)

    fun loadOriginal(context: Context, packageName: String): ImageBitmap? {
        val key = "pkg:$packageName"
        cache.get(key)?.let { return it }

        val result = try {
            context.packageManager
                .getApplicationIcon(packageName)
                .toBitmap(
                    width = PACKAGE_ICON_EDGE,
                    height = PACKAGE_ICON_EDGE,
                )
                .asImageBitmap()
        } catch (_: Exception) {
            null
        }

        if (result != null) {
            cache.put(key, result)
        }
        return result
    }

    fun loadImage(context: Context, path: String): ImageBitmap? {
        if (path.isBlank()) return null

        val key = "file:$path"
        cache.get(key)?.let { return it }

        val file = File(context.filesDir, path)
        if (!file.isFile) return null

        val result = try {
            val bounds = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            BitmapFactory.decodeFile(file.absolutePath, bounds)

            val sampleSize = calculateInSampleSize(
                width = bounds.outWidth,
                height = bounds.outHeight,
                requestedEdge = 384,
            )

            val options = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }

            BitmapFactory.decodeFile(file.absolutePath, options)?.asImageBitmap()
        } catch (_: Exception) {
            null
        }

        if (result != null) {
            cache.put(key, result)
        }
        return result
    }

    private fun calculateInSampleSize(
        width: Int,
        height: Int,
        requestedEdge: Int,
    ): Int {
        if (width <= 0 || height <= 0) return 1

        var sample = 1
        val largest = maxOf(width, height)

        while (largest / (sample * 2) >= requestedEdge) {
            sample *= 2
        }
        return sample
    }

    /** Drops a cached entry after the user replaces an imported image. */
    fun evictImage(path: String) {
        cache.remove("file:$path")
    }

    /** Drops a package icon after an app is updated or removed. */
    fun evictPackage(packageName: String) {
        cache.remove("pkg:$packageName")
    }

    /** Clears all cached icons, for example after changing icon packs. */
    fun clear() {
        cache.evictAll()
    }
}

/** The eight icon styles, with the labels shown in pickers. */
val IconStyles: List<Pair<String, String>> = listOf(
    "linear" to "Minimal linear",
    "thin" to "Thin outline",
    "bold" to "Bold outline",
    "rounded" to "Rounded linear",
    "geometric" to "Geometric",
    "mono" to "Minimal monochrome",
    "filled" to "Filled minimal",
    "original" to "Original icon",
)

/**
 * Local storage for user-imported icons.
 *
 * Files are stored privately and only a relative path is persisted.
 */
object IconStorage {
    private const val DIR = "app_icons"
    private const val MAX_EDGE = 384

    private fun decodeSvg(text: String, targetSize: Int): Bitmap? {
        return try {
            val viewBoxMatch = Regex(
                """viewBox=["']\s*([-.\d]+)[,\s]+([-.\d]+)[,\s]+([-.\d]+)[,\s]+([-.\d]+)["']"""
            ).find(text)

            val minX = viewBoxMatch?.groupValues?.get(1)?.toFloatOrNull() ?: 0f
            val minY = viewBoxMatch?.groupValues?.get(2)?.toFloatOrNull() ?: 0f
            val viewBoxWidth = viewBoxMatch?.groupValues?.get(3)?.toFloatOrNull() ?: 24f
            val viewBoxHeight = viewBoxMatch?.groupValues?.get(4)?.toFloatOrNull() ?: 24f

            val pathRegex = Regex(
                """<(?:path|PATH)[^>]*?(?:android:pathData|d)=["']([^"']+)["'][^>]*?>"""
            )
            val pathMatches = pathRegex.findAll(text).toList()
            if (pathMatches.isEmpty()) return null

            val bitmap = Bitmap.createBitmap(
                targetSize,
                targetSize,
                Bitmap.Config.ARGB_8888,
            )
            val canvas = Canvas(bitmap)

            val scaleX = targetSize.toFloat() / viewBoxWidth.coerceAtLeast(1f)
            val scaleY = targetSize.toFloat() / viewBoxHeight.coerceAtLeast(1f)

            canvas.scale(scaleX, scaleY)
            canvas.translate(-minX, -minY)

            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.WHITE
                strokeWidth = 2f
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }

            for (match in pathMatches) {
                val fullTag = match.value
                val pathData = match.groupValues[1]
                val path = PathParser.createPathFromPathData(pathData) ?: continue

                val isFill = fullTag.contains("fill=") &&
                    !fullTag.contains("""fill="none"""")

                paint.style = if (isFill) Paint.Style.FILL else Paint.Style.STROKE
                canvas.drawPath(path, paint)
            }

            bitmap
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Copies an image or SVG URI into private storage and returns its relative
     * path. Call this from a background dispatcher because decoding and file
     * operations are blocking.
     */
    fun import(
        context: Context,
        uri: Uri,
        packageName: String,
    ): String? {
        val bytes = try {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        } catch (_: Exception) {
            null
        } ?: return null

        val textCandidate = if (bytes.size < 300_000) {
            try {
                String(bytes, Charsets.UTF_8)
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }

        val decoded = (
            if (textCandidate != null &&
                (textCandidate.contains("<svg") || textCandidate.contains("<vector"))
            ) {
                decodeSvg(textCandidate, MAX_EDGE)
                    ?: BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            } else {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }
        ) ?: return null

        val largestEdge = maxOf(decoded.width, decoded.height).coerceAtLeast(1)

        val scaled = if (largestEdge > MAX_EDGE) {
            val ratio = MAX_EDGE.toFloat() / largestEdge
            Bitmap.createScaledBitmap(
                decoded,
                (decoded.width * ratio).toInt().coerceAtLeast(1),
                (decoded.height * ratio).toInt().coerceAtLeast(1),
                true,
            )
        } else {
            decoded
        }

        val directory = File(context.filesDir, DIR).apply {
            mkdirs()
        }

        val filename = "icon_${packageName.hashCode().toUInt().toString(16)}_${System.currentTimeMillis()}.png"
        val file = File(directory, filename)

        val success = try {
            FileOutputStream(file).use { output ->
                scaled.compress(Bitmap.CompressFormat.PNG, 100, output)
            }
        } catch (_: Exception) {
            false
        }

        if (scaled !== decoded) {
            scaled.recycle()
        }
        decoded.recycle()

        if (!success) {
            file.delete()
            return null
        }

        return "$DIR/$filename"
    }

    /** Deletes a previously imported image, if it still exists. */
    fun delete(context: Context, path: String) {
        if (path.isBlank()) return

        try {
            File(context.filesDir, path).delete()
        } catch (_: Exception) {
            // The file is harmless if deletion fails.
        }

        IconCache.evictImage(path)
    }
}
