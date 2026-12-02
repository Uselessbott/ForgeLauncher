package dev.forge.launcher.ui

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.forge.launcher.core.ClockConfig
import dev.forge.launcher.core.ForgeRepo
import dev.forge.launcher.core.parseColor
import org.json.JSONObject

/** Colour presets for the clock customization interface. */
private val ClockColorPresets: List<Pair<String, String>> = listOf(
    "" to "Theme",
    "accent" to "Accent",
    "#B39DDB" to "Purple",
    "#A5D6A7" to "Green",
    "#90CAF9" to "Blue",
    "#C97A7A" to "Maroon",
    "#FFFFFF" to "White",
    "#000000" to "Black",
)

private val ClockFonts: List<Pair<String, String>> = listOf(
    "default" to "Default",
    "sans" to "Sans-Serif",
    "serif" to "Serif",
    "mono" to "Monospace",
)

private val ClockAlignments: List<Pair<String, String>> = listOf(
    "start" to "Left",
    "center" to "Center",
    "end" to "Right",
)

/**
 * Dedicated clock customization dialog with real-time live preview.
 * Allows customizing clock style (15+ styles), typography, weight, size,
 * alignment, colour, alpha transparency, date formatting, and spacing.
 */
@Composable
fun ClockCustomizerDialog(
    initial: ClockConfig,
    onDismiss: () -> Unit,
) {
    val palette = LocalForgePalette.current

    var style by remember { mutableStateOf(initial.style) }
    var font by remember { mutableStateOf(initial.font) }
    var weight by remember { mutableIntStateOf(initial.weight) }
    var size by remember { mutableIntStateOf(initial.size) }
    var align by remember { mutableStateOf(initial.align) }
    var color by remember { mutableStateOf(initial.color) }
    var alpha by remember { mutableFloatStateOf(initial.alpha) }
    var showDate by remember { mutableStateOf(initial.showDate) }
    var dateFormat by remember { mutableStateOf(initial.dateFormat) }
    var hour24 by remember { mutableStateOf(initial.hour24) }
    var spacing by remember { mutableIntStateOf(initial.spacing) }

    val resolvedColor = when (color) {
        "accent" -> "#${Integer.toHexString(palette.accent.hashCode()).takeLast(6)}"
        else -> color
    }

    val previewConfig = ClockConfig(
        style = style,
        font = font,
        weight = weight,
        size = size,
        align = align,
        color = resolvedColor,
        alpha = alpha,
        showDate = showDate,
        dateFormat = dateFormat,
        hour24 = hour24,
        spacing = spacing,
    )

    fun applyChanges() {
        val payload = JSONObject().apply {
            put("style", style)
            put("font", font)
            put("weight", weight)
            put("size", size)
            put("align", align)
            put("color", resolvedColor)
            put("alpha", alpha.toDouble())
            put("show_date", showDate)
            put("date_format", dateFormat)
            put("hour24", hour24)
            put("spacing", spacing)
        }
        ForgeRepo.updateClock(payload)
        onDismiss()
    }

    fun resetToDefault() {
        style = "minimal"
        font = "default"
        weight = 300
        size = 40
        align = "start"
        color = ""
        alpha = 1f
        showDate = true
        dateFormat = "full"
        hour24 = true
        spacing = 4
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text("Customise Clock", color = palette.text, style = MaterialTheme.typography.titleLarge)
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // Live interactive preview card
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(palette.surface)
                        .border(1.dp, palette.border, RoundedCornerShape(16.dp))
                        .padding(16.dp),
                    contentAlignment = when (align) {
                        "center" -> Alignment.Center
                        "end" -> Alignment.CenterEnd
                        else -> Alignment.CenterStart
                    },
                ) {
                    ClockWidget(config = previewConfig)
                }

                // 1. Clock Style Selector (15 modern styles)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "Clock Style",
                        color = palette.text,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ClockStyles.forEach { (key, label) ->
                            FilterChip(
                                selected = style == key,
                                onClick = { style = key },
                                label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                            )
                        }
                    }
                }

                // 2. Font Family
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "Typography Font",
                        color = palette.text,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ClockFonts.forEach { (key, label) ->
                            FilterChip(
                                selected = font == key,
                                onClick = { font = key },
                                label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                            )
                        }
                    }
                }

                // 3. Font Weight Slider
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Font Weight", color = palette.text, style = MaterialTheme.typography.bodySmall)
                        Text(
                            when {
                                weight <= 150 -> "Thin (100)"
                                weight <= 250 -> "Extra Light (200)"
                                weight <= 350 -> "Light (300)"
                                weight <= 450 -> "Normal (400)"
                                weight <= 550 -> "Medium (500)"
                                weight <= 650 -> "Semi Bold (600)"
                                weight <= 750 -> "Bold (700)"
                                weight <= 850 -> "Extra Bold (800)"
                                else -> "Black (900)"
                            },
                            color = palette.textMuted,
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                    Slider(
                        value = weight.toFloat(),
                        onValueChange = { weight = (it / 100).toInt() * 100 },
                        valueRange = 100f..900f,
                        steps = 7,
                        modifier = Modifier.height(28.dp),
                    )
                }

                // 4. Clock Size Slider
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Clock Size", color = palette.text, style = MaterialTheme.typography.bodySmall)
                        Text("${size}sp", color = palette.textMuted, style = MaterialTheme.typography.labelSmall)
                    }
                    Slider(
                        value = size.toFloat(),
                        onValueChange = { size = it.toInt() },
                        valueRange = 20f..72f,
                        steps = 51,
                        modifier = Modifier.height(28.dp),
                    )
                }

                // 5. Alignment
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "Alignment",
                        color = palette.text,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ClockAlignments.forEach { (key, label) ->
                            FilterChip(
                                selected = align == key,
                                onClick = { align = key },
                                label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                            )
                        }
                    }
                }

                // 6. Spacing Between Elements
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Letter & Element Spacing", color = palette.text, style = MaterialTheme.typography.bodySmall)
                        Text("${spacing}sp", color = palette.textMuted, style = MaterialTheme.typography.labelSmall)
                    }
                    Slider(
                        value = spacing.toFloat(),
                        onValueChange = { spacing = it.toInt() },
                        valueRange = 0f..24f,
                        steps = 23,
                        modifier = Modifier.height(28.dp),
                    )
                }

                // 7. Colour Presets
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "Colour",
                        color = palette.text,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ClockColorPresets.forEach { (presetVal, name) ->
                            val selected = color.equals(presetVal, ignoreCase = true)
                            val swatch = when (presetVal) {
                                "" -> palette.text
                                "accent" -> palette.accent
                                else -> parseColor(presetVal, palette.text)
                            }
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.clickable { color = presetVal },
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

                // 8. Transparency / Alpha Slider
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Transparency", color = palette.text, style = MaterialTheme.typography.bodySmall)
                        Text("${(alpha * 100).toInt()}%", color = palette.textMuted, style = MaterialTheme.typography.labelSmall)
                    }
                    Slider(
                        value = alpha,
                        onValueChange = { alpha = it },
                        valueRange = 0.2f..1f,
                        steps = 15,
                        modifier = Modifier.height(28.dp),
                    )
                }

                // 9. 12-Hour or 24-Hour Format
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column {
                        Text("24-Hour Time Format", color = palette.text, style = MaterialTheme.typography.bodyMedium)
                        Text(if (hour24) "14:30" else "2:30 PM", color = palette.textMuted, style = MaterialTheme.typography.labelSmall)
                    }
                    Switch(checked = hour24, onCheckedChange = { hour24 = it })
                }

                // 10. Date Visibility and Format
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Show Date", color = palette.text, style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = showDate, onCheckedChange = { showDate = it })
                }

                if (showDate) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "Date Format",
                            color = palette.text,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            ClockDateFormats.filter { it.first != "none" }.forEach { (key, label) ->
                                FilterChip(
                                    selected = dateFormat == key,
                                    onClick = { dateFormat = key },
                                    label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                                )
                            }
                        }
                    }
                }

                // Reset option
                TextButton(onClick = { resetToDefault() }) {
                    Text("Reset clock to default", color = palette.danger)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { applyChanges() }) {
                Text("Apply", color = palette.accent, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = palette.textMuted)
            }
        },
        containerColor = palette.surfaceHigh,
        titleContentColor = palette.text,
        textContentColor = palette.textMuted,
    )
}
