package com.comicreader.app.ui.library

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.comicreader.app.ui.components.GlassActionTextButton
import com.comicreader.app.ui.components.GlassMenuPopup
import com.comicreader.app.ui.components.glassSelectionBrush

/**
 * An actual anchored dropdown, not a bottom sheet. The popup owns focus and
 * dismisses on outside taps/back, without adding a scrim to the library.
 */
@Composable
internal fun LibrarySortDropdown(
    sortOption: LibrarySortOption,
    sortDescending: Boolean,
    onSortOption: (LibrarySortOption) -> Unit,
    onSortDescending: (Boolean) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val dark = isSystemInDarkTheme()
    val rowShape = RoundedCornerShape(12.dp)
    val accent = if (dark) colors.primary else Color(0xFF315DAB)
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(250, easing = FastOutSlowInEasing),
        label = "Sort dropdown chevron"
    )
    // Keep the popup in the button's own Box so the anchor follows library
    // scrolling and responsive layouts. It is disposed when the header leaves.
    Box {
        GlassActionTextButton(
            onClick = { expanded = !expanded },
            accented = false,
            overlayColor = if (expanded) {
                colors.onSurface.copy(alpha = if (dark) 0.07f else 0.055f)
            } else Color.Transparent
        ) {
            Text(sortOption.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = Icons.Default.KeyboardArrowDown,
                contentDescription = if (expanded) "Close sort menu" else "Open sort menu",
                tint = colors.onSurface,
                modifier = Modifier.size(18.dp).graphicsLayer { rotationZ = chevronRotation }
            )
        }

        GlassMenuPopup(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            Column(Modifier.selectableGroup()) {
                listOf(
                    LibrarySortOption.DATE_ADDED,
                    LibrarySortOption.TITLE,
                    LibrarySortOption.PAGE_COUNT,
                    LibrarySortOption.FILE_SIZE,
                    LibrarySortOption.RATING
                ).forEach { option ->
                    val selected = option == sortOption
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .heightIn(min = 44.dp)
                            .clip(rowShape)
                            .then(
                                if (selected) Modifier
                                    .background(glassSelectionBrush(accent, dark))
                                    .border(0.75.dp, accent.copy(alpha = 0.16f), rowShape)
                                else Modifier
                            )
                            .selectable(
                                selected = selected,
                                role = Role.RadioButton,
                                onClick = {
                                    onSortOption(option)
                                    expanded = false
                                }
                            )
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = option.label,
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (selected) accent else colors.onSurface,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                            if (selected) {
                                Icon(
                                    Icons.Default.Check,
                                    contentDescription = null,
                                    tint = accent,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(
                Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                color = colors.onSurface.copy(alpha = 0.12f)
            )
            Text(
                "Order",
                style = MaterialTheme.typography.labelMedium,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp, bottom = 5.dp)
            )
            val labels = sortOrderLabels(sortOption)
            Row(
                Modifier.fillMaxWidth().selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                listOf(false to labels.first, true to labels.second).forEach { (descending, label) ->
                    val selected = sortDescending == descending
                    Box(
                        modifier = Modifier.weight(1f)
                            .heightIn(min = 40.dp)
                            .clip(rowShape)
                            .then(
                                if (selected) Modifier
                                    .background(glassSelectionBrush(accent, dark))
                                    .border(0.75.dp, accent.copy(alpha = 0.16f), rowShape)
                                else Modifier.background(colors.onSurface.copy(alpha = 0.045f))
                            )
                            .selectable(
                                selected = selected,
                                role = Role.RadioButton,
                                onClick = {
                                    onSortDescending(descending)
                                    expanded = false
                                }
                            )
                            .padding(horizontal = 5.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (selected) accent else colors.onSurface,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                        )
                    }
                }
            }
        }
    }
}

private fun sortOrderLabels(option: LibrarySortOption): Pair<String, String> =
    when (option) {
        LibrarySortOption.DATE_ADDED -> "Oldest first" to "Newest first"
        LibrarySortOption.TITLE -> "A → Z" to "Z → A"
        LibrarySortOption.LAST_OPENED -> "Least recent" to "Most recent"
        LibrarySortOption.READING_PROGRESS -> "Least progress" to "Most progress"
        LibrarySortOption.PAGE_COUNT -> "Fewest pages" to "Most pages"
        LibrarySortOption.FILE_SIZE -> "Smallest first" to "Largest first"
        LibrarySortOption.RATING -> "Lowest rated" to "Highest rated"
    }
