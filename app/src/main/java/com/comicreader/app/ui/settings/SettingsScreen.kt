package com.comicreader.app.ui.settings

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.comicreader.app.data.preferences.PageNavigation
import com.comicreader.app.data.preferences.ReaderExperience
import com.comicreader.app.data.preferences.ZoomGesture
import com.comicreader.app.ui.reader.ReadingDirection

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    canManageLibrary: Boolean,
    canManageContinueReading: Boolean,
    onManageLibrary: () -> Unit,
    onManageContinueReading: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsState()
    val settings = state.settings
    val context = LocalContext.current
    val layoutPrefs = remember(context) {
        context.getSharedPreferences("anagno_library_layout", Context.MODE_PRIVATE)
    }
    var libraryLayout by remember(layoutPrefs) {
        mutableStateOf(
            if (layoutPrefs.getBoolean("list_view", false)) 0
            else layoutPrefs.getInt("columns", 3).coerceIn(2, 4)
        )
    }
    // The write normally completes within a frame or two. Prevent a back
    // action from cancelling it while the preference is being committed.
    BackHandler(enabled = state.isSaving) { }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("Settings", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack, enabled = !state.isSaving) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        }
    ) { padding ->
        if (settings == null) {
            Box(
                Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center
            ) {
                if (state.error == null) {
                    CircularProgressIndicator()
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(state.error.orEmpty(), color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = viewModel::reload) { Text("Retry") }
                    }
                }
            }
        } else {
            Column(
                Modifier.fillMaxSize().padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                Text(
                    "Reading preferences",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (state.isSaving) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                state.error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }

                SettingsOptionGroup(
                    title = "Page navigation",
                    selected = settings.pageNavigation,
                    options = listOf(
                        PageNavigation.SWIPE to "Swipe",
                        PageNavigation.TAP_EDGES to "Tap screen edges"
                    ),
                    enabled = !state.isSaving,
                    onSelect = { viewModel.update(settings.copy(pageNavigation = it)) }
                )
                SettingsOptionGroup(
                    title = "Reading direction",
                    selected = settings.readingDirection,
                    options = listOf(
                        ReadingDirection.LEFT_TO_RIGHT to "Left to right",
                        ReadingDirection.RIGHT_TO_LEFT to "Right to left"
                    ),
                    enabled = !state.isSaving,
                    onSelect = { viewModel.update(settings.copy(readingDirection = it)) }
                )
                SettingsOptionGroup(
                    title = "Zoom gesture",
                    selected = settings.zoomGesture,
                    options = listOf(
                        ZoomGesture.PINCH to "Pinch to zoom",
                        ZoomGesture.DOUBLE_TAP to "Double tap to zoom"
                    ),
                    enabled = !state.isSaving,
                    note = if (settings.zoomGesture == ZoomGesture.DOUBLE_TAP) {
                        "Standard reader only. Double tap again to zoom out."
                    } else {
                        "Manual zoom is available in the standard reader."
                    },
                    onSelect = { viewModel.update(settings.copy(zoomGesture = it)) }
                )
                SettingsOptionGroup(
                    title = "Reader mode",
                    selected = settings.experience,
                    options = listOf(
                        ReaderExperience.STANDARD to "Standard",
                        ReaderExperience.PAGE_TURN_3D to "3D Page Turn",
                        ReaderExperience.BUBBLE_ZOOM to "Bubble Zoom"
                    ),
                    enabled = !state.isSaving,
                    note = "3D Page Turn and Bubble Zoom use horizontal reading.",
                    onSelect = { viewModel.update(settings.copy(experience = it)) }
                )
                HorizontalDivider()
                Text(
                    "Library preferences",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                SettingsOptionGroup(
                    title = "Library layout",
                    selected = libraryLayout,
                    options = listOf(
                        0 to "List view",
                        2 to "2 columns",
                        3 to "3 columns",
                        4 to "4 columns"
                    ),
                    enabled = !state.isSaving,
                    onSelect = { count ->
                        val editor = layoutPrefs.edit().putBoolean("list_view", count == 0)
                        if (count != 0) editor.putInt("columns", count)
                        editor.apply()
                        libraryLayout = count
                    }
                )
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Library management",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(22.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                    ) {
                        Column {
                            SettingsActionRow(
                                label = "Manage library",
                                enabled = canManageLibrary && !state.isSaving,
                                onClick = onManageLibrary
                            )
                            HorizontalDivider(
                                Modifier.padding(horizontal = 16.dp),
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                            )
                            SettingsActionRow(
                                label = "Manage Continue Reading",
                                enabled = canManageContinueReading && !state.isSaving,
                                onClick = onManageContinueReading
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

@Composable
private fun SettingsActionRow(label: String, enabled: Boolean, onClick: () -> Unit) {
    val color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.38f)
    Row(
        modifier = Modifier.fillMaxWidth()
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, modifier = Modifier.weight(1f), color = color, style = MaterialTheme.typography.bodyLarge)
        Icon(Icons.Default.KeyboardArrowRight, contentDescription = null, tint = color)
    }
}

@Composable
private fun <T> SettingsOptionGroup(
    title: String,
    selected: T,
    options: List<Pair<T, String>>,
    enabled: Boolean,
    onSelect: (T) -> Unit,
    note: String? = null
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
        ) {
            Column(Modifier.selectableGroup()) {
                options.forEachIndexed { index, (value, label) ->
                    val checked = selected == value
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .selectable(
                                selected = checked,
                                enabled = enabled,
                                role = Role.RadioButton,
                                onClick = { onSelect(value) }
                            )
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            label,
                            modifier = Modifier.weight(1f),
                            color = if (checked) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurface,
                            fontWeight = if (checked) FontWeight.Medium else FontWeight.Normal,
                            style = MaterialTheme.typography.bodyLarge
                        )
                        RadioButton(selected = checked, onClick = null, enabled = enabled)
                    }
                    if (index < options.lastIndex) {
                        HorizontalDivider(
                            Modifier.padding(horizontal = 16.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                        )
                    }
                }
            }
        }
        note?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
