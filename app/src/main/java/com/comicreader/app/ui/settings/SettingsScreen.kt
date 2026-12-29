package com.comicreader.app.ui.settings

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import com.comicreader.app.data.preferences.PageNavigation
import com.comicreader.app.data.preferences.ReaderExperience
import com.comicreader.app.data.preferences.ZoomGesture
import com.comicreader.app.ui.reader.ReadingDirection
import com.comicreader.app.ui.components.GlassActionIconButton
import com.comicreader.app.ui.components.GlassActionSurface
import com.comicreader.app.ui.components.glassSelectionBrush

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
                title = {
                    Text(
                        "Settings",
                        style = MaterialTheme.typography.headlineMedium.copy(fontSize = 30.sp),
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                },
                navigationIcon = {
                    GlassActionIconButton(
                        modifier = Modifier.padding(start = 8.dp, end = 4.dp),
                        onClick = onBack,
                        enabled = !state.isSaving
                    ) {
                        // A brief write lock must not flash the toolbar icon.
                        Icon(
                            Icons.Default.ArrowBack,
                            contentDescription = "Back",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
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
                // Settings are saved immediately in the background. Do not
                // insert a transient progress row that moves the entire column.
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
                    note = "3D Page Turn requires double tap to zoom.",
                    optionEnabled = { gesture ->
                        settings.experience != ReaderExperience.PAGE_TURN_3D ||
                            gesture == ZoomGesture.DOUBLE_TAP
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
                    SettingsGlassGroup {
                        SettingsActionRow(
                            label = "Manage library",
                            enabled = canManageLibrary,
                            isSaving = state.isSaving,
                            onClick = onManageLibrary
                        )
                        HorizontalDivider(
                            Modifier.padding(horizontal = 16.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                        )
                        SettingsActionRow(
                            label = "Manage Continue Reading",
                            enabled = canManageContinueReading,
                            isSaving = state.isSaving,
                            onClick = onManageContinueReading
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

// Concentric corners: the outer radius is exactly the inner radius
// plus the uniform clearance, including when the first or last row is selected.
private val SETTINGS_SELECTION_RADIUS = 15.dp
private val SETTINGS_SELECTION_INSET = 5.dp

/** A decorative satin panel behind the original interactive settings rows. */
@Composable
private fun SettingsGlassGroup(
    contentModifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(SETTINGS_SELECTION_RADIUS + SETTINGS_SELECTION_INSET)
    Box(Modifier.fillMaxWidth()) {
        GlassActionSurface(
            modifier = Modifier.matchParentSize(),
            shape = shape,
            dockBody = true,
            elevation = 3.dp
        )
        Column(
            modifier = Modifier.fillMaxWidth().clip(shape).then(contentModifier),
            content = content
        )
    }
}

@Composable
private fun SettingsActionRow(
    label: String,
    enabled: Boolean,
    isSaving: Boolean,
    onClick: () -> Unit
) {
    val color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.38f)
    Row(
        modifier = Modifier.fillMaxWidth()
            .clickable(enabled = enabled && !isSaving, role = Role.Button, onClick = onClick)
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
    note: String? = null,
    optionEnabled: (T) -> Boolean = { true }
) {
    val dark = isSystemInDarkTheme()
    val accent = if (dark) MaterialTheme.colorScheme.primary else Color(0xFF315DAB)
    val selectionShape = RoundedCornerShape(SETTINGS_SELECTION_RADIUS)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        SettingsGlassGroup(contentModifier = Modifier.selectableGroup()) {
            options.forEachIndexed { index, (value, label) ->
                val checked = selected == value
                val available = optionEnabled(value)
                val rowEnabled = enabled && available
                Box(Modifier.fillMaxWidth()) {
                    if (checked && available) {
                        Box(
                            Modifier.matchParentSize()
                                .padding(SETTINGS_SELECTION_INSET)
                                .background(glassSelectionBrush(accent, dark), selectionShape)
                                .border(0.75.dp, accent.copy(alpha = 0.16f), selectionShape)
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .selectable(
                                selected = checked,
                                enabled = rowEnabled,
                                role = Role.RadioButton,
                                onClick = { onSelect(value) }
                            )
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            label,
                            modifier = Modifier.weight(1f),
                            color = when {
                                !available -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                                checked -> accent
                                else -> MaterialTheme.colorScheme.onSurface
                            },
                            fontWeight = if (checked) FontWeight.Medium else FontWeight.Normal,
                            style = MaterialTheme.typography.bodyLarge
                        )
                        RadioButton(
                            selected = checked,
                            onClick = null,
                            enabled = rowEnabled,
                            // Preserve normal colors during a background
                            // settings write. Truly unavailable options (pinch
                            // in 3D mode) still use disabled colors.
                            colors = if (available) {
                                RadioButtonDefaults.colors(
                                    selectedColor = accent,
                                    disabledSelectedColor = accent,
                                    disabledUnselectedColor = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                RadioButtonDefaults.colors()
                            }
                        )
                    }
                }
                if (index < options.lastIndex) {
                    HorizontalDivider(
                        Modifier.padding(horizontal = 16.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                    )
                }
            }
        }
        note?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
