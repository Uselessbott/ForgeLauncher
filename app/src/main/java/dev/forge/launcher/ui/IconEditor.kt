package dev.forge.launcher.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.forge.launcher.core.AppIconConfig
import dev.forge.launcher.core.ForgeRepo
import dev.forge.launcher.core.parseColor
import dev.forge.launcher.platform.IconCategories

/** The three icon sources offered by the editor. */
private val IconSources: List<Pair<String, String>> = listOf(
    "library" to "Library",
    "image" to "Image",
    "original" to "Original",
)

/** Colour presets, including the theme-tinted variants the launcher uses. */
private val ColorPresets: List<Pair<String, String>> = listOf(
    "" to "Theme",
    "#B39DDB" to "Purple",
    "#A5D6A7" to "Green",
    "#90CAF9" to "Blue",
    "#C97A7A" to "Maroon",
    "#FFFFFF" to "White",
    "#000000" to "Black",
)

/**
 * The per-application icon editor.
 *
 * Everything is previewed live against a real icon render. A glyph may come from
 * the built-in library, an image the user picks from their own storage, or the
 * untouched package icon. Imported images are copied into private storage, and
 * applying a new image removes the one it replaced so files never accumulate.
 * The customisation is per package: it never changes the app's code, identity or
 * behaviour, and nothing leaves the device.
 */
@Composable
fun IconEditorDialog(
    packageName: String,
    label: String,
    category: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val palette = LocalForgePalette.current
    val settings = ForgeRepo.snapshot.settings
    val existing = ForgeRepo.snapshot.iconFor(packageName)

    val initialKey = existing?.iconKey?.takeIf { it.isNotBlank() && ForgeIconResources.keys.contains(it) }
        ?: category.takeIf { IconCategories.isValid(it) }
        ?: "app"

    var source by remember { mutableStateOf(existing?.source ?: "library") }
    var iconKey by remember { mutableStateOf(initialKey) }
    var style by remember { mutableStateOf((existing?.style ?: settings.iconStyle).let { if (it == "original") "linear" else it }) }
    var imagePath by remember { mutableStateOf(existing?.imagePath ?: "") }
    var cropScale by remember { mutableStateOf(existing?.cropScale ?: 1f) }
    var cropOffsetX by remember { mutableStateOf(existing?.cropOffsetX ?: 0f) }
    var cropOffsetY by remember { mutableStateOf(existing?.cropOffsetY ?: 0f) }
    var padding by remember { mutableStateOf(existing?.padding ?: 0) }
    var bgColor by remember { mutableStateOf(existing?.bgColor ?: "") }
    var fgColor by remember { mutableStateOf(existing?.fgColor ?: "") }
    var outlineColor by remember { mutableStateOf(existing?.outlineColor ?: "") }
    var stroke by remember { mutableStateOf(existing?.stroke ?: 2f) }
    var imported by remember { mutableStateOf<String?>(null) }

    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val path = IconStorage.import(context, uri, packageName)
            if (path != null) {
                // Discard a previous, not-yet-applied import so files do not pile up.
                imported?.takeIf { it != path }?.let { IconStorage.delete(context, it) }
                imported = path
                imagePath = path
                source = "image"
            }
        }
    }

    val preview = AppIconConfig(
        packageName = packageName,
        source = source,
        iconKey = iconKey,
        style = style,
        imagePath = imagePath,
        cropScale = cropScale,
        cropOffsetX = cropOffsetX,
        cropOffsetY = cropOffsetY,
        padding = padding,
        bgColor = bgColor,
        fgColor = fgColor,
        outlineColor = outlineColor,
        stroke = stroke,
    )

    fun apply() {
        ForgeRepo.setAppIcon(
            packageName = packageName,
            source = source,
            iconKey = iconKey,
            style = style,
            imagePath = imagePath,
            cropScale = cropScale,
            cropOffsetX = cropOffsetX,
            cropOffsetY = cropOffsetY,
            padding = padding,
            bgColor = bgColor,
            fgColor = fgColor,
            outlineColor = outlineColor,
            stroke = stroke,
        )
        // The replaced image is no longer referenced.
        existing?.imagePath?.takeIf { it.isNotBlank() && it != imagePath }?.let {
            IconCache.evictImage(it)
            IconStorage.delete(context, it)
        }
        imported = null
        onDismiss()
    }

    fun reset() {
        imported?.let { IconStorage.delete(context, it) }
        imported = null
        existing?.imagePath?.takeIf { it.isNotBlank() }?.let {
            IconCache.evictImage(it)
            IconStorage.delete(context, it)
        }
        ForgeRepo.resetAppIcon(packageName)
        onDismiss()
    }

    AlertDialog(
        onDismissRequest = {
            // Drop an image the user imported but never applied.
            imported?.takeIf { it != existing?.imagePath }?.let { IconStorage.delete(context, it) }
            onDismiss()
        },
        title = { Text("Edit icon — $label") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    CustomIconPreview(
                        config = preview,
                        tint = palette.iconStroke,
                        size = 76.dp,
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    IconSources.forEach { (key, text) ->
                        FilterChip(
                            selected = source == key,
                            onClick = { source = key },
                            label = { Text(text) },
                        )
                    }
                }

                when (source) {
                    "library" -> IconLibraryPicker(
                        selectedKey = iconKey,
                        selectedStyle = style,
                        onPickKey = { iconKey = it },
                        onPickStyle = { style = it },
                    )
                    "image" -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { pickImage.launch("image/*") }) {
                            Text(if (imagePath.isBlank()) "Choose an image" else "Replace image", color = palette.accent)
                        }
                        Text(
                            if (imagePath.isBlank()) {
                                "PNG, JPEG, WebP or SVG from your device."
                            } else {
                                "Imported and stored privately on this device."
                            },
                            color = palette.textMuted,
                            style = MaterialTheme.typography.labelSmall,
                        )
                        EditorSlider("Zoom", cropScale, 0.5f..3f, 24, "${(cropScale * 100).toInt()}%") { cropScale = it }
                        EditorSlider("Horizontal offset", cropOffsetX, -0.5f..0.5f, 20, "${(cropOffsetX * 100).toInt()}%") { cropOffsetX = it }
                        EditorSlider("Vertical offset", cropOffsetY, -0.5f..0.5f, 20, "${(cropOffsetY * 100).toInt()}%") { cropOffsetY = it }
                    }
                    else -> Text(
                        "The application's own icon is used, exactly as the system provides it.",
                        color = palette.textMuted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }

                EditorSlider("Padding", padding.toFloat(), 0f..24f, 24, "${padding}dp") { padding = it.toInt() }

                if (source == "library") {
                    ColorChoiceRow("Icon colour", fgColor) { fgColor = it }
                }
                ColorChoiceRow("Background", bgColor) { bgColor = it }
                ColorChoiceRow("Outline", outlineColor) { outlineColor = it }
                if (outlineColor.isNotBlank()) {
                    EditorSlider("Outline width", stroke, 0.5f..5f, 9, "%.1f".format(stroke)) { stroke = it }
                }

                TextButton(onClick = { reset() }) {
                    Text("Reset to original", color = palette.danger)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { apply() }) { Text("Apply", color = palette.accent) }
        },
        dismissButton = {
            TextButton(onClick = {
                imported?.takeIf { it != existing?.imagePath }?.let { IconStorage.delete(context, it) }
                onDismiss()
            }) { Text("Cancel", color = palette.textMuted) }
        },
        containerColor = palette.surfaceHigh,
        titleContentColor = palette.text,
        textContentColor = palette.textMuted,
    )
}

@Composable
private fun EditorSlider(
    title: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    display: String,
    onChange: (Float) -> Unit,
) {
    val palette = LocalForgePalette.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(title, color = palette.text, style = MaterialTheme.typography.bodySmall)
            Text(display, color = palette.textMuted, style = MaterialTheme.typography.labelSmall)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range,
            steps = steps,
            modifier = Modifier.height(28.dp),
        )
    }
}

@Composable
private fun ColorChoiceRow(label: String, value: String, onPick: (String) -> Unit) {
    val palette = LocalForgePalette.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(label, color = palette.text, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ColorPresets.forEach { (hex, name) ->
                val selected = value.equals(hex, ignoreCase = true) || (value.isBlank() && hex.isBlank())
                val swatch = if (hex.isBlank()) palette.accentDim else parseColor(hex, palette.accent)
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.clickable { onPick(hex) },
                ) {
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(swatch)
                            .border(
                                width = if (selected) 3.dp else 1.dp,
                                color = if (selected) palette.accent else palette.border,
                                shape = CircleShape,
                            ),
                    )
                    Text(
                        name,
                        color = if (selected) palette.accent else palette.textMuted,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
        }
    }
}
