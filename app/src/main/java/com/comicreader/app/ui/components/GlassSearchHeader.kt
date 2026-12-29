package com.comicreader.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Shared main-tab header, using the established Library layout. The parent
 * owns expanded state so screen-specific actions can also close search.
 * The optional trailing slot preserves each tab's own meaningful actions.
 */
@Composable
internal fun GlassSearchHeader(
    title: String,
    query: String,
    onQueryChange: (String) -> Unit,
    searchExpanded: Boolean,
    onSearchExpandedChange: (Boolean) -> Unit,
    placeholder: String,
    searchDescription: String,
    trailing: @Composable (() -> Unit)? = null
) {
    val searchFocus = remember { FocusRequester() }

    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineMedium.copy(fontSize = 30.sp),
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        GlassActionIconButton(
            accented = true,
            haptic = true,
            onClick = {
                val next = !searchExpanded
                onSearchExpandedChange(next)
                if (!next) onQueryChange("")
            }
        ) {
            Icon(
                imageVector = if (searchExpanded) Icons.Default.Close else Icons.Default.Search,
                contentDescription = if (searchExpanded) "Close search" else searchDescription
            )
        }
        trailing?.invoke()
    }

    if (searchExpanded) {
        SearchPill(
            query = query,
            onQueryChange = onQueryChange,
            placeholder = placeholder,
            modifier = Modifier.fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .focusRequester(searchFocus)
        )
        LaunchedEffect(Unit) { searchFocus.requestFocus() }
    }
}
