package dev.forge.launcher.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.forge.launcher.platform.IconCategories

/**
 * The launcher icon library: pick a glyph and a rendering style.
 *
 * Styles are genuinely different vector renderings generated ahead of time; the
 * grid shows the current style applied to every glyph so the choice is obvious.
 * The list is local and searchable, and covers every icon the generator produced.
 */
@Composable
fun IconLibraryPicker(
    selectedKey: String,
    selectedStyle: String,
    onPickKey: (String) -> Unit,
    onPickStyle: (String) -> Unit,
    modifier: Modifier = Modifier,
    gridHeight: Dp = 250.dp,
) {
    val palette = LocalForgePalette.current
    var query by remember { mutableStateOf("") }
    val previewStyle = if (selectedStyle == "original") "linear" else selectedStyle
    val keys = remember(query) {
        val all = ForgeIconResources.keys
        if (query.isBlank()) all else all.filter {
            it.contains(query.trim(), ignoreCase = true) ||
                IconCategories.displayName(it).contains(query.trim(), ignoreCase = true)
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            IconStyles.forEach { (key, label) ->
                FilterChip(
                    selected = selectedStyle == key,
                    onClick = { onPickStyle(key) },
                    label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                )
            }
        }

        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text("Search icons", color = palette.textMuted, style = MaterialTheme.typography.bodySmall) },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = palette.textMuted) },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
        )

        if (keys.isEmpty()) {
            Box(modifier = Modifier.fillMaxWidth().height(gridHeight), contentAlignment = Alignment.Center) {
                Text("No matching icons", color = palette.textMuted, style = MaterialTheme.typography.bodySmall)
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(5),
                modifier = Modifier.fillMaxWidth().height(gridHeight),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(keys, key = { it }) { key ->
                    val selected = key == selectedKey
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onPickKey(key) }
                            .padding(vertical = 6.dp),
                    ) {
                        CategoryGlyph(
                            category = key,
                            tint = if (selected) palette.accent else palette.iconStroke,
                            size = 28.dp,
                            style = previewStyle,
                        )
                        Text(
                            text = IconCategories.displayName(key),
                            color = if (selected) palette.accent else palette.textMuted,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = 4.dp, start = 1.dp, end = 1.dp),
                        )
                    }
                }
            }
        }
    }
}
