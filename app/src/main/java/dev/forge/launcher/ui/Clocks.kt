package dev.forge.launcher.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Text
import dev.forge.launcher.core.ClockConfig
import dev.forge.launcher.core.parseColor
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The fifteen clock style identifiers, mirroring the Rust engine. */
val ClockStyles: List<Pair<String, String>> = listOf(
    "minimal" to "Minimal digital",
    "large" to "Large typography",
    "thin" to "Thin modern",
    "bold" to "Bold modern",
    "stacked" to "Stacked",
    "editorial" to "Editorial",
    "analog_minimal" to "Minimal analog",
    "analog_geometric" to "Geometric analog",
    "split" to "Split",
    "compact" to "Ultra compact",
    "vertical" to "Vertical",
    "modern" to "Modern expressive",
    "mono" to "Monospaced",
    "serif" to "Minimalist serif",
    "amoled" to "AMOLED minimal",
)

val ClockDateFormats: List<Pair<String, String>> = listOf(
    "full" to "Monday, 1 January",
    "medium" to "Mon, 1 Jan",
    "short" to "1 Jan",
    "numeric" to "01/01/2026",
    "day" to "Monday",
    "none" to "Hidden",
)

/**
 * A live clock rendered in the user's chosen style.
 *
 * The clock ticks once a second; everything else is plain text or a small
 * Canvas drawing, so it stays cheap to render and kind to the battery.
 */
@Composable
fun ClockWidget(config: ClockConfig, modifier: Modifier = Modifier) {
    val now by produceState(initialValue = LocalDateTime.now()) {
        while (true) {
            value = LocalDateTime.now()
            delay(1000L)
        }
    }
    val palette = LocalForgePalette.current
    val base = if (config.color.isNotBlank()) parseColor(config.color, palette.text) else palette.text
    val color = base.copy(alpha = config.alpha.coerceIn(0.2f, 1f))
    val muted = color.copy(alpha = (config.alpha * 0.62f).coerceIn(0.15f, 1f))
    val family = clockFontFamily(config.font)
    val weight = clockFontWeight(config.weight)
    val textAlign = when (config.align) {
        "center" -> TextAlign.Center
        "end" -> TextAlign.End
        else -> TextAlign.Start
    }
    val horizontal = when (config.align) {
        "center" -> Alignment.CenterHorizontally
        "end" -> Alignment.End
        else -> Alignment.Start
    }
    val size = config.size.sp
    val date = formatClockDate(now.toLocalDate(), config.dateFormat)
    val hour = if (config.hour24) now.hour else ((now.hour + 11) % 12) + 1
    val hh = "%02d".format(hour)
    val mm = "%02d".format(now.minute)
    val ss = "%02d".format(now.second)
    val ampm = if (now.hour < 12) "AM" else "PM"
    val gap = config.spacing.dp

    when (config.style) {
        "large" -> Column(modifier, horizontalAlignment = horizontal) {
            ClockText("$hh:$mm", size * 1.9f, weight, family, color, config.spacing, textAlign)
            DateLine(date, muted, family)
        }
        "thin" -> Column(modifier, horizontalAlignment = horizontal) {
            ClockText("$hh:$mm", size * 1.25f, FontWeight.ExtraLight, family, color, config.spacing + 2, textAlign)
            DateLine(date, muted, family)
        }
        "bold" -> Column(modifier, horizontalAlignment = horizontal) {
            ClockText("$hh:$mm", size * 1.5f, FontWeight.Bold, family, color, config.spacing, textAlign)
            DateLine(date, muted, family)
        }
        "stacked" -> Column(modifier, horizontalAlignment = horizontal) {
            ClockText(hh, size * 1.8f, weight, family, color, config.spacing, textAlign)
            ClockText(mm, size * 1.8f, weight, family, muted, config.spacing, textAlign)
            DateLine(date, muted, family)
        }
        "editorial" -> Column(modifier, horizontalAlignment = horizontal) {
            Row(verticalAlignment = Alignment.Bottom) {
                ClockText(hh, size * 2.1f, FontWeight.Light, FontFamily.Serif, color, 0, textAlign)
                Spacer(Modifier.width(4.dp))
                ClockText(mm, size * 1.2f, FontWeight.Normal, FontFamily.Serif, muted, 0, textAlign)
            }
            DateLine(date, muted, FontFamily.Serif)
        }
        "split" -> Column(modifier, horizontalAlignment = horizontal) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ClockText(hh, size * 1.6f, weight, family, color, 0, textAlign)
                Text(":", color = muted, fontSize = size * 1.2f, fontFamily = family)
                ClockText(mm, size * 1.6f, weight, family, color, 0, textAlign)
            }
            DateLine(date, muted, family)
        }
        "compact" -> Row(modifier, verticalAlignment = Alignment.CenterVertically) {
            ClockText("$hh:$mm", size, weight, family, color, 0, textAlign)
            if (date.isNotEmpty()) {
                Spacer(Modifier.width(10.dp))
                Text(date, color = muted, fontSize = (config.size * 0.42f).sp, fontFamily = family)
            }
        }
        "vertical" -> Column(modifier, horizontalAlignment = horizontal) {
            ClockText(hh, size * 1.4f, weight, family, color, config.spacing, textAlign)
            Box(
                Modifier
                    .padding(vertical = 2.dp)
                    .width((config.size * 1.6f).dp)
                    .height(1.dp)
                    .background(muted),
            )
            ClockText(mm, size * 1.4f, weight, family, color, config.spacing, textAlign)
            DateLine(date, muted, family)
        }
        "modern" -> Column(modifier, horizontalAlignment = horizontal) {
            Row(verticalAlignment = Alignment.Bottom) {
                ClockText("$hh:$mm", size * 1.55f, FontWeight.SemiBold, family, color, 0, textAlign)
                Spacer(Modifier.width(6.dp))
                Text(ss, color = palette.accent, fontSize = (config.size * 0.7f).sp, fontWeight = weight, fontFamily = family)
            }
            DateLine(date, muted, family)
        }
        "mono" -> Column(modifier, horizontalAlignment = horizontal) {
            ClockText("$hh:$mm", size * 1.4f, weight, FontFamily.Monospace, color, config.spacing, textAlign)
            DateLine(date, muted, FontFamily.Monospace)
        }
        "serif" -> Column(modifier, horizontalAlignment = horizontal) {
            ClockText("$hh:$mm", size * 1.45f, weight, FontFamily.Serif, color, config.spacing, textAlign)
            DateLine(date, muted, FontFamily.Serif)
        }
        "amoled" -> Box(
            modifier
                .clip(RoundedCornerShape(16.dp))
                .background(Color.Black)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Column(horizontalAlignment = horizontal) {
                ClockText("$hh:$mm", size * 1.4f, FontWeight.Light, family, color, config.spacing, textAlign)
                DateLine(date, muted, family)
            }
        }
        "analog_minimal" -> AnalogClock(now, color, muted, palette.accent, size.value, false, modifier)
        "analog_geometric" -> AnalogClock(now, color, muted, palette.accent, size.value, true, modifier)
        else -> Column(modifier, horizontalAlignment = horizontal) {
            ClockText("$hh:$mm", size * 1.3f, weight, family, color, config.spacing, textAlign)
            if (!config.hour24) {
                Text(ampm, color = muted, fontSize = (config.size * 0.4f).sp, fontFamily = family)
            }
            DateLine(date, muted, family)
        }
    }
}

@Composable
private fun ClockText(
    text: String,
    fontSize: androidx.compose.ui.unit.TextUnit,
    weight: FontWeight,
    family: FontFamily,
    color: Color,
    spacing: Int,
    align: TextAlign,
) {
    Text(
        text = text,
        color = color,
        fontSize = fontSize,
        fontWeight = weight,
        fontFamily = family,
        letterSpacing = spacing.sp,
        textAlign = align,
        maxLines = 1,
    )
}

@Composable
private fun DateLine(date: String, color: Color, family: FontFamily) {
    if (date.isEmpty()) return
    Text(date, color = color, fontSize = 13.sp, fontFamily = family)
}

@Composable
private fun AnalogClock(
    now: LocalDateTime,
    color: Color,
    muted: Color,
    accent: Color,
    baseSize: Float,
    geometric: Boolean,
    modifier: Modifier = Modifier,
) {
    val diameter = (baseSize * 2.2f).dp
    Box(modifier) {
        Canvas(modifier = Modifier.size(diameter)) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val radius = size.minDimension / 2f
            drawCircle(color = color.copy(alpha = 0.08f), radius = radius, center = center)
            drawCircle(
                color = color.copy(alpha = 0.35f),
                radius = radius,
                center = center,
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = if (geometric) 3f else 1.5f),
            )
            val tickCount = 12
            for (i in 0 until tickCount) {
                val angle = Math.toRadians((i * 30 - 90).toDouble())
                val outer = Offset(
                    (center.x + radius * 0.88f * Math.cos(angle)).toFloat(),
                    (center.y + radius * 0.88f * Math.sin(angle)).toFloat(),
                )
                val inner = Offset(
                    (center.x + radius * (if (geometric) 0.72f else 0.78f) * Math.cos(angle)).toFloat(),
                    (center.y + radius * (if (geometric) 0.72f else 0.78f) * Math.sin(angle)).toFloat(),
                )
                drawLine(
                    color = if (i % 3 == 0) color else muted,
                    start = inner,
                    end = outer,
                    strokeWidth = if (geometric) 2.5f else 1.2f,
                    cap = if (geometric) StrokeCap.Square else StrokeCap.Round,
                )
            }
            val minuteAngle = Math.toRadians((now.minute * 6 - 90).toDouble())
            val hourAngle = Math.toRadians(((now.hour % 12) * 30 + now.minute * 0.5 - 90).toDouble())
            val secondAngle = Math.toRadians((now.second * 6 - 90).toDouble())
            drawHand(center, radius * 0.5f, hourAngle, color, if (geometric) 5f else 3f)
            drawHand(center, radius * 0.74f, minuteAngle, color, if (geometric) 3.5f else 2f)
            drawHand(center, radius * 0.82f, secondAngle, accent, 1f)
            drawCircle(color = accent, radius = if (geometric) 4f else 2.5f, center = center)
        }
    }
}

private fun DrawScope.drawHand(center: Offset, length: Float, angle: Double, color: Color, width: Float) {
    val end = Offset(
        (center.x + length * Math.cos(angle)).toFloat(),
        (center.y + length * Math.sin(angle)).toFloat(),
    )
    drawLine(color = color, start = center, end = end, strokeWidth = width, cap = StrokeCap.Round)
}

private fun clockFontFamily(font: String): FontFamily = when (font) {
    "sans" -> FontFamily.SansSerif
    "serif" -> FontFamily.Serif
    "mono" -> FontFamily.Monospace
    else -> FontFamily.Default
}

internal fun clockFontWeight(value: Int): FontWeight = when {
    value <= 150 -> FontWeight.Thin
    value <= 250 -> FontWeight.ExtraLight
    value <= 350 -> FontWeight.Light
    value <= 450 -> FontWeight.Normal
    value <= 550 -> FontWeight.Medium
    value <= 650 -> FontWeight.SemiBold
    value <= 750 -> FontWeight.Bold
    value <= 850 -> FontWeight.ExtraBold
    else -> FontWeight.Black
}

internal fun formatClockDate(date: LocalDate, format: String): String {
    val pattern = when (format) {
        "medium" -> "EEE, d MMM"
        "short" -> "d MMM"
        "numeric" -> "dd/MM/yyyy"
        "day" -> "EEEE"
        "none" -> return ""
        else -> "EEEE, d MMMM"
    }
    return date.format(DateTimeFormatter.ofPattern(pattern, Locale.getDefault()))
}
