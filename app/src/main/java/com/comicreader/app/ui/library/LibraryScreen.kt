package com.comicreader.app.ui.library

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.view.HapticFeedbackConstants
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import android.os.Process
import android.os.SystemClock
import android.util.Log
import coil.ImageLoader
import coil.imageLoader
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

import com.comicreader.app.ui.navigation.rememberComicOpeningSource
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import coil.compose.AsyncImage
import com.comicreader.app.domain.model.Comic
import com.comicreader.app.domain.model.PanelAnalysisProgress
import com.comicreader.app.ui.components.ContextualDockAction
import com.comicreader.app.ui.components.GlassActionIconButton
import com.comicreader.app.ui.components.GlassActionTextButton
import com.comicreader.app.ui.components.GlassSearchHeader
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Settings as OutlinedSettings
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.ViewList
import com.comicreader.app.ui.components.comicReaderDockShade
import com.comicreader.app.ui.components.glassRim
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

// Keep the original rendering path available for same-APK comparisons.
internal val LocalLibraryGridOptimization = staticCompositionLocalOf { true }

// Keep V3.11 baseline scroll logging available; clipping is always original.
private const val SCROLL_CLIP_MODE_EXTRA = "anagno_diagnostic_scroll_mode"

private fun Context.scrollClipModeForLaunch(): String? {
    var current: Context = this
    while (true) {
        if (current is Activity) {
            return current.intent?.getStringExtra(SCROLL_CLIP_MODE_EXTRA)
        }
        if (current !is ContextWrapper) return null
        val next = current.baseContext ?: return null
        if (next === current) return null
        current = next
    }
}

private object CoverPipelineProbe {
    private val modeRecorded = AtomicBoolean(false)
    private val loaderRecorded = AtomicBoolean(false)
    private val probeCount = AtomicInteger(0)

    fun elapsedMs(): Long =
        SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()

    fun log(event: String, details: String = "") {
        Log.i("AnagnoCoverDiag", "version=3.9 event=$event elapsed_ms=${elapsedMs()} $details")
    }

    fun recordMode(enabled: Boolean) {
        if (modeRecorded.compareAndSet(false, true)) {
            val mode = if (enabled) "optimized" else "baseline"
            log("mode", "mode=$mode")
        }
    }

    // Measure the actual singleton lookup that feeds the first library cover.
    // Later items still use the same default lookup, without logging.
    fun loader(context: Context): ImageLoader {
        if (!loaderRecorded.compareAndSet(false, true)) return context.imageLoader
        val start = SystemClock.elapsedRealtime()
        val loader = context.imageLoader
        log("loader_acquired", "duration_ms=${SystemClock.elapsedRealtime() - start}")
        return loader
    }

    // Only the first dozen requests in the startup window are sampled.
    // No cover paths, titles, URIs or pixel contents are recorded.
    fun nextProbeId(): Int {
        if (elapsedMs() > 10_000L) return -1
        val id = probeCount.incrementAndGet()
        return if (id <= 12) id else -1
    }
}

private class CoverRequestProbe(private val slot: String) {
    private var id = -2 // -2 = not yet sampled; -1 = skip
    private var loadingAt = -1L
    private var finished = false

    private fun beginIfNeeded() {
        if (id == -2) id = CoverPipelineProbe.nextProbeId()
    }

    fun loading() {
        if (finished) return
        beginIfNeeded()
        if (id < 0 || loadingAt >= 0) return
        loadingAt = SystemClock.elapsedRealtime()
        CoverPipelineProbe.log("cover_loading", "id=$id slot=$slot")
    }

    fun success(source: String, width: Int, height: Int) {
        // Keep the exact V3.8 startup milestone.
        LibraryStartupMetrics.coverReady()
        if (finished) return
        finished = true
        beginIfNeeded()
        if (id < 0) return
        val duration = if (loadingAt >= 0) SystemClock.elapsedRealtime() - loadingAt else -1L
        // Size is drawable intrinsic size, not a claim about source resolution.
        CoverPipelineProbe.log("cover_success", "id=$id slot=$slot source=$source drawable_w=$width drawable_h=$height loading_to_success_ms=$duration")
    }

    fun error(type: String) {
        if (finished) return
        finished = true
        beginIfNeeded()
        if (id >= 0) CoverPipelineProbe.log("cover_error", "id=$id slot=$slot type=$type")
    }
}

@Composable
private fun libraryCoverLoader(): ImageLoader =
    CoverPipelineProbe.loader(LocalContext.current)

enum class LibraryManagementAction { LIBRARY, CONTINUE_READING }

private const val EDIT_NONE = "none"
private const val EDIT_LIBRARY = "library"
private const val EDIT_CONTINUE_READING = "continue_reading"

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun LibraryScreen(
    onComicClick: (Comic) -> Unit,
    onContextualActionChanged: (ContextualDockAction?) -> Unit,
    viewModel: LibraryViewModel = hiltViewModel(),
    onOpenSettings: () -> Unit = {},
    managementRequest: LibraryManagementAction? = null,
    onManagementRequestHandled: () -> Unit = {}
) {
    val state by viewModel.uiState.collectAsState()
    val duplicateImport by viewModel.pendingDuplicateImport.collectAsState()
    val importFailures by viewModel.importFailures.collectAsState()
    SideEffect {
        if (state.hasLoadedLibrary) {
            LibraryStartupMetrics.mark("data_composed", "comics=${state.totalLibraryCount}")
        }
    }
    val sortOption by viewModel.sortOption.collectAsState()
    val sortDescending by viewModel.sortDescending.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }

    var editMode by rememberSaveable { mutableStateOf(EDIT_NONE) }
    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var detailsId by rememberSaveable { mutableStateOf<Long?>(null) }
    var singleActionTarget by remember { mutableStateOf<Comic?>(null) }
    val detailsComic = state.comics.firstOrNull { it.id == detailsId }
        ?: state.currentlyReading.firstOrNull { it.id == detailsId }
    var renameTarget by remember { mutableStateOf<Comic?>(null) }
    var renameText by remember { mutableStateOf("") }
    var showDeleteConfirmation by remember { mutableStateOf(false) }
    var showRemoveFromContinueConfirmation by remember { mutableStateOf(false) }
    var showFinishConfirmation by remember { mutableStateOf(false) }

    var searchExpanded by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val scrollDiagnosticMode = remember(context) { context.scrollClipModeForLaunch() }
    LaunchedEffect(viewModel) {
        // Keep cover prewarm off; defer optional indexing while the first
        // library frames or an immediate comic opening are being rendered.
        CoverPipelineProbe.recordMode(false)
        viewModel.startStartupIndexResume(deferred = true)
    }
    val layoutPrefs = remember(context) {
        context.getSharedPreferences("anagno_library_layout", android.content.Context.MODE_PRIVATE)
    }
    var listView by rememberSaveable { mutableStateOf(layoutPrefs.getBoolean("list_view", false)) }
    var gridColumns by rememberSaveable { mutableStateOf(layoutPrefs.getInt("columns", 3).coerceIn(2, 4)) }
    // Re-read the authoritative layout preferences after returning from Settings.
    // Also observe writes while the Library is still composed during navigation.
    DisposableEffect(layoutPrefs) {
        fun syncLayout() {
            listView = layoutPrefs.getBoolean("list_view", false)
            gridColumns = layoutPrefs.getInt("columns", 3).coerceIn(2, 4)
        }
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "list_view" || key == "columns") syncLayout()
        }
        layoutPrefs.registerOnSharedPreferenceChangeListener(listener)
        syncLayout()
        onDispose { layoutPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val animatedColumns = animateFloatAsState(
        targetValue = gridColumns.toFloat(),
        animationSpec = tween(durationMillis = 320, easing = FastOutSlowInEasing),
        label = "Library cover resize"
    )
    val gridState = rememberLazyGridState()
    val optimizeGrid = LocalLibraryGridOptimization.current
    val scrollDarkTheme = isSystemInDarkTheme()
    // Log configuration changes only, never per frame. No titles or paths.
    LaunchedEffect(optimizeGrid, listView, gridColumns, sortOption,
        sortDescending, scrollDarkTheme, state.hasLoadedLibrary, state.totalLibraryCount,
        state.totalReadingCount, state.searchQuery.isBlank()) {
        if (scrollDiagnosticMode == null) return@LaunchedEffect
        val mode = "baseline"
        Log.i("AnagnoScrollDiag", "version=3.11 event=config mode=$mode grid=${!listView} columns=$gridColumns sort=${sortOption.name} descending=$sortDescending dark=$scrollDarkTheme loaded=${state.hasLoadedLibrary} comics=${state.totalLibraryCount} reading=${state.totalReadingCount} query_empty=${state.searchQuery.isBlank()}")
    }
    // For the scripted test, record only settled positions, not every scroll frame.
    LaunchedEffect(gridState, state.hasLoadedLibrary, scrollDiagnosticMode) {
        if (scrollDiagnosticMode != null && state.hasLoadedLibrary) {
            snapshotFlow {
                if (gridState.isScrollInProgress || gridState.layoutInfo.totalItemsCount == 0) null
                else gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset
            }.collect { position ->
                if (position != null) {
                    Log.i("AnagnoScrollDiag", "version=3.11 event=settled index=${position.first} offset=${position.second}")
                }
            }
        }
    }
    // Observe only transitions between identity and an active resize, not every
    // intermediate scale in composition. The animation value stays in the layer.
    val resizeLayerNeeded = remember(animatedColumns, gridColumns) {
        derivedStateOf { animatedColumns.value != gridColumns.toFloat() }
    }
    val clipColumns = if (listView) 1 else gridColumns
    val gridClipShape = if (optimizeGrid) {
        remember(clipColumns) {
            ComicGridBottomCurveShape(horizontalPadding = 12.dp, minimumCellWidth = 108.dp, horizontalSpacing = 10.dp, cornerRadius = 12.dp, fixedColumns = clipColumns)
        }
    } else {
        ComicGridBottomCurveShape(horizontalPadding = 12.dp, minimumCellWidth = 108.dp, horizontalSpacing = 10.dp, cornerRadius = 12.dp, fixedColumns = clipColumns)
    }
    val haptics = LocalHapticFeedback.current
    val updateColumns: (Int) -> Unit = { requested ->
        val next = requested.coerceIn(2, 4)
        if (next != gridColumns) {
            gridColumns = next
            layoutPrefs.edit().putInt("columns", next).apply()
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }
    val latestUpdateColumns by rememberUpdatedState(updateColumns)
    val latestColumns by rememberUpdatedState(gridColumns)

    val isLibraryEditing = editMode == EDIT_LIBRARY
    val isContinueReadingEditing = editMode == EDIT_CONTINUE_READING
    val isEditing = editMode != EDIT_NONE

    val selectedLibraryComics = singleActionTarget?.let { listOf(it) } ?: state.comics.filter { it.id in selectedIds }
    val selectedContinueReadingComics = singleActionTarget?.let { listOf(it) } ?: state.currentlyReading.filter { it.id in selectedIds }

    fun leaveEditMode() {
        editMode = EDIT_NONE
        selectedIds = emptySet()
        singleActionTarget = null
    }

    fun enterLibraryEditMode(comicId: Long? = null) {
        editMode = EDIT_LIBRARY
        selectedIds = comicId?.let(::setOf) ?: emptySet()
    }

    fun enterContinueReadingEditMode(comicId: Long) {
        editMode = EDIT_CONTINUE_READING
        selectedIds = setOf(comicId)
    }

    // Settings returns to this same Library entry to start the existing
    // bulk selection modes. Wait for the unfiltered library to be ready.
    LaunchedEffect(
        managementRequest, state.hasLoadedLibrary, state.searchQuery,
        state.comics.size, state.currentlyReading.size,
        state.totalLibraryCount, state.totalReadingCount
    ) {
        val request = managementRequest ?: return@LaunchedEffect
        searchExpanded = false
        if (state.searchQuery.isNotBlank()) {
            viewModel.onSearchQueryChanged("")
            return@LaunchedEffect
        }
        if (!state.hasLoadedLibrary) return@LaunchedEffect
        when (request) {
            LibraryManagementAction.LIBRARY -> {
                if (state.comics.size != state.totalLibraryCount) return@LaunchedEffect
                if (state.comics.isNotEmpty()) enterLibraryEditMode()
            }
            LibraryManagementAction.CONTINUE_READING -> {
                if (state.currentlyReading.size != state.totalReadingCount) return@LaunchedEffect
                if (state.currentlyReading.isNotEmpty()) {
                    editMode = EDIT_CONTINUE_READING
                    selectedIds = emptySet()
                }
            }
        }
        onManagementRequestHandled()
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> viewModel.importComicFiles(uris) }

    val canShowContextualAction =
        !isEditing &&
                !state.isImporting &&
                detailsId == null &&
                renameTarget == null &&
                !showDeleteConfirmation &&
                !showRemoveFromContinueConfirmation &&
                !showFinishConfirmation

    LaunchedEffect(canShowContextualAction, onContextualActionChanged) {
        onContextualActionChanged(
            if (canShowContextualAction) {
                ContextualDockAction(
                    route = "library",
                    contentDescription = "Import comic",
                    onClick = {
                        importLauncher.launch(
                            arrayOf(
                                "application/vnd.comicbook+zip",
                                "application/vnd.comicbook-rar",
                                "application/x-cbr",
                                "application/zip",
                                "application/vnd.rar",
                                "application/x-rar-compressed",
                                "application/pdf",
                                "*/*"
                            )
                        )
                    }
                )
            } else {
                null
            }
        )
    }

    // The ViewModel survives tab switches, so clear a stale search on a fresh entry.
    LaunchedEffect(Unit) {
        viewModel.onSearchQueryChanged("")
    }

    LaunchedEffect(state.errorMessage) {
        state.errorMessage?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.dismissError()
        }
    }

    LaunchedEffect(
        state.comics.map(Comic::id),
        state.currentlyReading.map(Comic::id),
        editMode
    ) {
        val availableIds = when (editMode) {
            EDIT_LIBRARY -> state.comics.map(Comic::id).toSet()
            EDIT_CONTINUE_READING -> state.currentlyReading.map(Comic::id).toSet()
            else -> emptySet()
        }

        selectedIds = selectedIds.intersect(availableIds)

        if (isEditing && availableIds.isEmpty()) {
            leaveEditMode()
        }
    }

    duplicateImport?.let { duplicate ->
        AlertDialog(
            onDismissRequest = { viewModel.resolveDuplicateImport(duplicate, false) },
            title = { Text("Comic already in your library") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(duplicate.existingComic.title, fontWeight = FontWeight.SemiBold)
                    Text(
                        if (duplicate.sameSource) {
                            "You've already imported this file. Would you like to add another copy to your Library? The new entry will have its own reading progress."
                        } else {
                            "The selected file has the same content as this comic. Import it again as a separate entry?"
                        }
                    )
                    if (!duplicate.sameSource) {
                        Text(
                            duplicate.fileName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.resolveDuplicateImport(duplicate, true) }) {
                    Text("Import again")
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.resolveDuplicateImport(duplicate, false) }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (importFailures.isNotEmpty()) {
        val dark = isSystemInDarkTheme()
        AlertDialog(
            onDismissRequest = viewModel::dismissImportFailures,
            title = {
                Text(
                    if (importFailures.size == 1) "Couldn't import this comic"
                    else "Couldn't import ${importFailures.size} comics"
                )
            },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("These files were left out of your library. Check or replace them and try again.")
                    importFailures.forEach { failure ->
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(failure.fileName, fontWeight = FontWeight.SemiBold)
                            Text(
                                failure.reason,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            },
            shape = RoundedCornerShape(24.dp),
            containerColor = if (dark) Color(0xFF292A2D) else Color(0xFFF0F1F3),
            confirmButton = {
                GlassActionTextButton(onClick = viewModel::dismissImportFailures) {
                    Text("Done")
                }
            }
        )
    }

    renameTarget?.let { comic ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename comic") },
            text = {
                Column {
                    OutlinedTextField(
                        value = renameText,
                        onValueChange = { renameText = it },
                        label = { Text("Library title") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "This changes only the title inside the app. The original file is not renamed.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.renameComic(comic, renameText)
                        renameTarget = null
                        leaveEditMode()
                    },
                    enabled = renameText.trim().isNotEmpty()
                ) { Text("Rename") }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("Cancel") }
            }
        )
    }

    if (showDeleteConfirmation) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirmation = false; singleActionTarget = null },
            title = {
                Text(if (selectedLibraryComics.size == 1) "Remove comic?" else "Remove comics?")
            },
            text = {
                Text(
                    "Remove ${selectedLibraryComics.size} selected item${if (selectedLibraryComics.size == 1) "" else "s"} " +
                            "from the library? Saved progress, bookmarks, panels, and cached pages will be removed. " +
                            "The original CBZ, CBR, or PDF file will not be deleted."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteComics(selectedLibraryComics)
                        showDeleteConfirmation = false
                        leaveEditMode()
                    }
                ) { Text("Remove") }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirmation = false; singleActionTarget = null }) { Text("Cancel") }
            }
        )
    }

    if (showRemoveFromContinueConfirmation) {
        val itemCount = selectedContinueReadingComics.size

        AlertDialog(
            onDismissRequest = { showRemoveFromContinueConfirmation = false; singleActionTarget = null },
            title = { Text("Remove from Continue Reading?") },
            text = {
                Text(
                    if (itemCount == 1) {
                        "This comic will leave Continue Reading, but it will stay in your Library and keep its saved page. Opening it again will return it to Continue Reading."
                    } else {
                        "These $itemCount comics will leave Continue Reading, but they will stay in your Library and keep their saved pages. Opening them again will return them to Continue Reading."
                    }
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.removeFromContinueReading(selectedContinueReadingComics)
                        showRemoveFromContinueConfirmation = false
                        leaveEditMode()
                    },
                    enabled = selectedContinueReadingComics.isNotEmpty()
                ) { Text("Remove") }
            },
            dismissButton = {
                TextButton(onClick = { showRemoveFromContinueConfirmation = false; singleActionTarget = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showFinishConfirmation) {
        val itemCount = selectedContinueReadingComics.size
        val markUnfinished = singleActionTarget?.isFinished == true

        AlertDialog(
            onDismissRequest = { showFinishConfirmation = false; singleActionTarget = null },
            title = {
                Text(when {
                    markUnfinished -> "Mark comic as unfinished?"
                    itemCount == 1 -> "Mark comic as finished?"
                    else -> "Mark comics as finished?"
                })
            },
            text = {
                Text(
                    if (markUnfinished) {
                        "Its Library cover will return to color. Your saved reading progress and rating will be kept."
                    } else if (itemCount == 1) {
                        "It will leave Continue Reading and its Library cover will become black and white. You can rate it later."
                    } else {
                        "These $itemCount comics will leave Continue Reading and their Library covers will become black and white. You can rate them later."
                    }
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (markUnfinished) {
                            viewModel.markUnfinished(selectedContinueReadingComics)
                        } else {
                            viewModel.markFinished(selectedContinueReadingComics)
                        }
                        showFinishConfirmation = false
                        leaveEditMode()
                    },
                    enabled = selectedContinueReadingComics.isNotEmpty()
                ) { Text(if (markUnfinished) "Mark unfinished" else "Mark finished") }
            },
            dismissButton = {
                TextButton(onClick = { showFinishConfirmation = false; singleActionTarget = null }) { Text("Cancel") }
            }
        )
    }

    detailsComic?.let { comic ->
        ComicDetailsSheet(
            comic = comic,
            inContinueReading = state.currentlyReading.any { it.id == comic.id },
            onDismiss = { detailsId = null },
            onRead = { detailsId = null; onComicClick(comic) },
            onFavorite = { viewModel.toggleFavorite(comic) },
            onRename = {
                detailsId = null
                renameTarget = comic
                renameText = comic.title
            },
            onToggleFinished = {
                detailsId = null
                singleActionTarget = comic
                showFinishConfirmation = true
            },
            onRemoveFromContinue = {
                detailsId = null
                singleActionTarget = comic
                showRemoveFromContinueConfirmation = true
            },
            onDelete = {
                detailsId = null
                singleActionTarget = comic
                showDeleteConfirmation = true
            }
        )
    }

    Scaffold(
        topBar = {
            if (isEditing) {
                TopAppBar(
                    title = { Text("${selectedIds.size} selected") },
                    navigationIcon = {
                        IconButton(onClick = { leaveEditMode() }) {
                            Icon(Icons.Default.Close, contentDescription = "Leave edit mode")
                        }
                    },
                    actions = {
                        if (isContinueReadingEditing) {
                            IconButton(
                                onClick = { showFinishConfirmation = true },
                                enabled = selectedContinueReadingComics.isNotEmpty()
                            ) {
                                Icon(
                                    Icons.Default.CheckCircle,
                                    contentDescription = "Mark selected comics as finished"
                                )
                            }

                            IconButton(
                                onClick = { showRemoveFromContinueConfirmation = true },
                                enabled = selectedContinueReadingComics.isNotEmpty()
                            ) {
                                Icon(
                                    Icons.Default.RemoveCircleOutline,
                                    contentDescription = "Remove selected comics from Continue Reading"
                                )
                            }
                        } else {
                            IconButton(
                                onClick = {
                                    selectedLibraryComics.singleOrNull()?.let {
                                        renameTarget = it
                                        renameText = it.title
                                    }
                                },
                                enabled = selectedLibraryComics.size == 1
                            ) {
                                Icon(Icons.Default.Edit, contentDescription = "Rename selected comic")
                            }

                            IconButton(
                                onClick = { showDeleteConfirmation = true },
                                enabled = selectedLibraryComics.isNotEmpty()
                            ) {
                                Icon(Icons.Default.Delete, contentDescription = "Remove selected comics")
                            }
                        }
                    }
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
        ) {
            if (!isEditing) {
                GlassSearchHeader(
                    title = "Library",
                    query = state.searchQuery,
                    onQueryChange = viewModel::onSearchQueryChanged,
                    searchExpanded = searchExpanded,
                    onSearchExpandedChange = { searchExpanded = it },
                    placeholder = "Search by title or series",
                    searchDescription = "Search library",
                    trailing = { SettingsGearButton(onClick = onOpenSettings) }
                )
            }

            if (state.isImporting) {
                LinearProgressIndicator(
                    progress = { state.importProgress ?: 0f },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = "Checking & importing ${((state.importProgress ?: 0f) * 100).toInt()}%",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                )
            }

            if (!state.hasLoadedLibrary && !state.isImporting) {
                // Initial shell is already interactive. Do not briefly tell a
                // returning user that their populated library is empty.
                Spacer(Modifier.weight(1f))
            } else if (state.totalLibraryCount == 0 && !state.isImporting) {
                EmptyLibraryMessage()
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(if (listView) 1 else gridColumns),
                    state = gridState,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(gridClipShape)
                        .then(if (!listView && !isEditing) Modifier.pointerInput(Unit) {
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                var zoom = 1f
                                var multiTouch = false
                                var changed = false
                                do {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    if (event.changes.count { it.pressed } >= 2) {
                                        multiTouch = true
                                        zoom *= event.calculateZoom()
                                        if (!changed && (zoom > 1.20f || zoom < 0.83f)) {
                                            latestUpdateColumns(latestColumns + if (zoom > 1.20f) -1 else 1)
                                            changed = true
                                        }
                                    }
                                    if (multiTouch) event.changes.forEach { it.consume() }
                                } while (event.changes.any { it.pressed })
                            }
                        } else Modifier),
                    contentPadding = PaddingValues(
                        start = 12.dp,
                        top = 6.dp,
                        end = 12.dp,
                        bottom = 112.dp
                    ),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (state.currentlyReading.isNotEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            SectionHeader(
                                title = "Continue Reading",
                                count = if (state.searchQuery.isBlank()) {
                                    state.totalReadingCount
                                } else {
                                    state.currentlyReading.size
                                }
                            )
                        }

                        item(span = { GridItemSpan(maxLineSpan) }) {
                            ContinueReadingRow(
                                comics = state.currentlyReading,
                                isEditing = isContinueReadingEditing,
                                enabled = !isLibraryEditing,
                                selectedIds = selectedIds,
                                onComicClick = onComicClick,
                                onToggleSelection = { comicId ->
                                    selectedIds = if (comicId in selectedIds) {
                                        selectedIds - comicId
                                    } else {
                                        selectedIds + comicId
                                    }
                                },
                                onLongPress = { comicId ->
                                    if (isContinueReadingEditing) enterContinueReadingEditMode(comicId)
                                    else detailsId = comicId
                                }
                            )
                        }
                    }

                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Row(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("All Comics", style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold)
                                Text("${if (state.searchQuery.isBlank()) state.totalLibraryCount else state.comics.size} comics",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            LibrarySortDropdown(
                                sortOption = sortOption,
                                sortDescending = sortDescending,
                                onSortOption = viewModel::setSortOption,
                                onSortDescending = viewModel::setSortDescending
                            )
                            Spacer(Modifier.width(4.dp))
                            GlassActionIconButton(
                                onClick = {
                                    listView = !listView
                                    layoutPrefs.edit().putBoolean("list_view", listView).apply()
                                }
                            ) {
                                Icon(if (listView) Icons.Default.GridView else Icons.Default.ViewList,
                                    contentDescription = if (listView) "Grid view" else "List view",
                                    tint = MaterialTheme.colorScheme.onSurface)
                            }
                        }
                    }

                    if (state.comics.isEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 24.dp, vertical = 36.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    "No comics match your search.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    } else {
                        gridItems(
                            state.comics,
                            key = { it.id },
                            contentType = { if (optimizeGrid && !listView) "comic-grid" else null }
                        ) { comic ->
                            val coverModifier = if (listView) Modifier else {
                                val placement = Modifier.animateItemPlacement(tween(durationMillis = 320, easing = FastOutSlowInEasing))
                                if (!optimizeGrid || resizeLayerNeeded.value) {
                                    placement.graphicsLayer {
                                        val scale = gridColumns / animatedColumns.value
                                        scaleX = scale
                                        scaleY = scale
                                        transformOrigin = TransformOrigin(0f, 0f)
                                    }
                                } else {
                                    placement
                                }
                            }
                            ComicGridItem(
                                modifier = coverModifier,
                                comic = comic,
                                listView = listView,
                                optimizeGrid = optimizeGrid && !listView,
                                // This card does not render panel progress. Keep the old
                                // parameter in baseline mode but avoid the lookup/allocation
                                // during the optimized grid test.
                                panelProgress = if (optimizeGrid && !listView) null else
                                    state.panelProgress[comic.id] ?: PanelAnalysisProgress(comicId = comic.id),
                                isEditing = isLibraryEditing,
                                isSelected = comic.id in selectedIds,
                                enabled = !isContinueReadingEditing,
                                onClick = { onComicClick(comic) },
                                onToggleSelection = {
                                    selectedIds = if (comic.id in selectedIds) {
                                        selectedIds - comic.id
                                    } else {
                                        selectedIds + comic.id
                                    }
                                },
                                onLongPress = {
                                    if (isLibraryEditing) enterLibraryEditMode(comic.id)
                                    else detailsId = comic.id
                                },
                                onToggleFavorite = { viewModel.toggleFavorite(comic) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsGearButton(onClick: () -> Unit) {
    val scope = rememberCoroutineScope()
    val currentOnClick by rememberUpdatedState(onClick)
    val view = LocalView.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    var opening by remember { mutableStateOf(false) }
    val rotation = remember { Animatable(0f) }
    val active = pressed || opening
    val fillProgress = animateFloatAsState(
        targetValue = if (active) 1f else 0f,
        animationSpec = tween(durationMillis = 125),
        label = "Settings gear fill"
    )
    val background by animateColorAsState(
        targetValue = if (active) {
            (if (isSystemInDarkTheme()) Color(0xFFA5ABB4) else Color(0xFFB8BDC5))
                .copy(alpha = 0.85f)
        } else Color.Transparent,
        animationSpec = tween(durationMillis = 125),
        label = "Settings pressed background"
    )
    val gearTint by animateColorAsState(
        targetValue = if (active) Color.Black else MaterialTheme.colorScheme.onSurface,
        animationSpec = tween(durationMillis = 125),
        label = "Settings pressed tint"
    )

    GlassActionIconButton(
        interactionSource = interactionSource,
        overlayColor = background,
        enabled = !opening,
        onClick = {
            // Accept one tap, finish the turn, then enter Settings.
            if (!opening) {
                opening = true
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                scope.launch {
                    try {
                        rotation.animateTo(
                            targetValue = rotation.value + 90f,
                            animationSpec = tween(
                                durationMillis = 375,
                                easing = FastOutSlowInEasing
                            )
                        )
                        currentOnClick()
                    } finally {
                        opening = false
                    }
                }
            }
        }
    ) {
        // Rotate both variants together and crossfade the fill in on press.
        Box(
            modifier = Modifier.size(24.dp)
                .graphicsLayer { rotationZ = rotation.value }
        ) {
            Icon(
                imageVector = Icons.Outlined.OutlinedSettings,
                contentDescription = "Settings",
                tint = gearTint,
                modifier = Modifier.matchParentSize()
                    .graphicsLayer { alpha = 1f - fillProgress.value }
            )
            Icon(
                imageVector = Icons.Default.Settings,
                contentDescription = null,
                tint = gearTint,
                modifier = Modifier.matchParentSize()
                    .graphicsLayer { alpha = fillProgress.value }
            )
        }
    }
}

@Composable
private fun SectionHeader(
    title: String,
    count: Int,
    topPadding: androidx.compose.ui.unit.Dp = 10.dp
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 4.dp, end = 4.dp, top = topPadding, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold
        )

        Spacer(Modifier.weight(1f))

        Text(
            text = count.toString(),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ContinueReadingRow(
    comics: List<Comic>,
    isEditing: Boolean,
    enabled: Boolean,
    selectedIds: Set<Long>,
    onComicClick: (Comic) -> Unit,
    onToggleSelection: (Long) -> Unit,
    onLongPress: (Long) -> Unit
) {
    if (comics.isEmpty()) return
    val comicIds = comics.map { it.id }
    // Reset to the most recently opened comic when the ordered list changes.
    key(comicIds) {
        val pagerState = rememberPagerState(pageCount = { comics.size })
        Column(Modifier.fillMaxWidth()) {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 4.dp),
                pageSpacing = 10.dp,
                key = { comics[it].id }
            ) { page ->
                val comic = comics[page]
                ContinueReadingCard(
                    comic = comic,
                    isEditing = isEditing,
                    isSelected = comic.id in selectedIds,
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth(),
                    onResume = { onComicClick(comic) },
                    onToggleSelection = { onToggleSelection(comic.id) },
                    onLongPress = { onLongPress(comic.id) }
                )
            }
            if (comics.size > 1) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${pagerState.currentPage + 1} / ${comics.size}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/** The same satin finish on Continue Reading and Comic details. */
private fun Modifier.comicCardGlass(shape: Shape, dark: Boolean): Modifier {
    val fill = if (dark) {
        Brush.linearGradient(
            colors = listOf(Color(0xFF323337), Color(0xFF2B2C30), Color(0xFF242529))
        )
    } else {
        Brush.linearGradient(
            colors = listOf(Color(0xFFFAFAFA), Color(0xFFE1E3E6), Color(0xFFD6D8DE))
        )
    }
    val rim = if (dark) glassRim(dark = true) else Brush.linearGradient(
        colors = listOf(Color.White.copy(alpha = 0.85f), Color(0xFFD2D3D7))
    )
    return this
        .shadow(3.dp, shape, clip = false)
        .background(fill, shape)
        .border(1.dp, rim, shape)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ContinueReadingCard(
    comic: Comic,
    isEditing: Boolean,
    isSelected: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onResume: () -> Unit,
    onToggleSelection: () -> Unit,
    onLongPress: () -> Unit
) {
    val opening = rememberComicOpeningSource(comic)
    val editInteraction = remember { MutableInteractionSource() }
    val editPressed by editInteraction.collectIsPressedAsState()
    val editScale by animateFloatAsState(
        targetValue = if (editPressed) 0.97f else 1f,
        animationSpec = androidx.compose.animation.core.spring(),
        label = "Edit press feedback"
    )
    val editHaptics = LocalHapticFeedback.current
    val latestLongPress by rememberUpdatedState(onLongPress)
    // In normal reading, the card itself has no click/open action. Let
    // Resume own its own tap; a hold on the rest of the card opens details.
    // Edit mode retains the original full-card selection behavior.
    val cardInput = when {
        isEditing -> Modifier.combinedClickable(
            interactionSource = editInteraction,
            indication = androidx.compose.foundation.LocalIndication.current,
            enabled = enabled,
            onClick = onToggleSelection,
            onLongClick = {
                editHaptics.performHapticFeedback(HapticFeedbackType.LongPress)
                latestLongPress()
            }
        )
        enabled -> Modifier
            .pointerInput(comic.id, editHaptics) {
                detectTapGestures(
                    onLongPress = {
                        editHaptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        latestLongPress()
                    }
                )
            }
            .semantics {
                onLongClick(label = "Comic details") {
                    latestLongPress()
                    true
                }
            }
        else -> Modifier
    }

    val progress = comic.readingProgress()
    val currentPage = if (comic.pageCount > 0) {
        comic.lastReadPage.coerceIn(0, comic.pageCount - 1) + 1
    } else {
        0
    }
    val cardShape = RoundedCornerShape(18.dp)
    val coverShape = RoundedCornerShape(12.dp)
    val colors = MaterialTheme.colorScheme
    val darkTheme = isSystemInDarkTheme()

    Card(
        modifier = modifier
            .graphicsLayer {
                // Never transform the Resume hit target by pressing its parent.
                val scale = if (isEditing) editScale else 1f
                scaleX = scale
                scaleY = scale
            }
            .heightIn(min = 144.dp)
            .comicCardGlass(cardShape, darkTheme)
            .then(cardInput)
            .then(
                if (isSelected) {
                    Modifier.border(
                        width = 2.dp,
                        color = MaterialTheme.colorScheme.primary,
                        shape = cardShape
                    )
                } else {
                    Modifier
                }
            ),
        shape = cardShape,
        colors = CardDefaults.cardColors(
            containerColor = Color.Transparent,
            contentColor = colors.onSurface
        ),
        border = null
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .width(76.dp)
                    .aspectRatio(2f / 3f)
            ) {
                val coverProbe = remember(comic.coverPagePath) { CoverRequestProbe("continue") }
                AsyncImage(
                    model = comic.coverPagePath,
                    imageLoader = libraryCoverLoader(),
                    contentDescription = comic.title,
                    contentScale = ContentScale.Crop,
                    onLoading = { coverProbe.loading() },
                    onSuccess = { state ->
                        opening.recordCover(state.result.memoryCacheKey)
                        val drawable = state.result.drawable
                        coverProbe.success(state.result.dataSource.name, drawable.intrinsicWidth, drawable.intrinsicHeight)
                    },
                    onError = { coverProbe.error(it.result.throwable.javaClass.simpleName) },
                    modifier = Modifier
                        .fillMaxSize()
                        .then(opening.modifier)
                        .clip(coverShape)
                        .background(MaterialTheme.colorScheme.surface)
                )

                if (isEditing) {
                    Checkbox(
                        checked = isSelected,
                        onCheckedChange = { onToggleSelection() },
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(0.dp)
                    )
                }
            }

            Spacer(Modifier.width(12.dp))

            Column(
                modifier = Modifier
                    .weight(1f),
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = comic.libraryDisplayTitle(),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                Spacer(Modifier.height(8.dp))

                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(50))
                )

                Spacer(Modifier.height(7.dp))

                Text(
                    text = when {
                        comic.pageCount <= 0 -> "Reading progress unavailable"
                        else -> "Page $currentPage of ${comic.pageCount} · ${(progress * 100).roundToInt()}%"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!isEditing) {
                    val resumeInteraction = remember { MutableInteractionSource() }
                    GlassActionTextButton(
                        onClick = { opening.open(onResume) },
                        enabled = enabled,
                        interactionSource = resumeInteraction,
                        modifier = Modifier.align(Alignment.End),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Resume")
                    }
                }
            }
        }
    }
}

@Composable
private fun ReadingProgressBadge(
    progress: Float,
    modifier: Modifier = Modifier
) {
    val animatedProgress by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = spring(
            dampingRatio = 0.82f,
            stiffness = 420f
        ),
        label = "Reading progress donut"
    )

    val progressColor = MaterialTheme.colorScheme.primary

    Surface(
        modifier = modifier.size(38.dp),
        shape = CircleShape,
        color = Color.Black.copy(alpha = 0.70f),
        shadowElevation = 4.dp
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(4.dp),
            contentAlignment = Alignment.Center
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val strokeWidth = 3.dp.toPx()
                val radius = size.minDimension / 2f - strokeWidth / 2f

                drawCircle(
                    color = Color.White.copy(alpha = 0.28f),
                    radius = radius,
                    center = Offset(
                        size.width / 2f,
                        size.height / 2f
                    ),
                    style = Stroke(width = strokeWidth)
                )

                drawArc(
                    color = progressColor,
                    startAngle = -90f,
                    sweepAngle = 360f * animatedProgress,
                    useCenter = false,
                    style = Stroke(
                        width = strokeWidth,
                        cap = StrokeCap.Round
                    )
                )
            }

            Text(
                text = "${(animatedProgress * 100f).roundToInt()}%",
                style = MaterialTheme.typography.labelSmall,
                color = Color.White,
                maxLines = 1
            )
        }
    }
}

// Display-only cleanup of common release tags; the stored title stays intact.
private fun Comic.libraryDisplayTitle(): String = title
    .replace(Regex("""\s*\(Digital\).*${'$'}""", RegexOption.IGNORE_CASE), "")
    .trim()
    .ifBlank { title }

private fun Comic.readingProgress(): Float {
    if (pageCount <= 0) return 0f

    return (lastReadPage.coerceIn(0, pageCount - 1) + 1).toFloat() / pageCount.toFloat()
}

/**
 * Clips the bottom of the scrolling grid as a row of comic-card curves.
 *
 * The column calculation mirrors GridCells.Adaptive(minSize = 120.dp) with
 * 8.dp horizontal content padding and 8.dp spacing. The curve radius matches
 * the comic cards much more closely than one oversized viewport corner.
 */
private class ComicGridBottomCurveShape(
    private val horizontalPadding: androidx.compose.ui.unit.Dp = 8.dp,
    private val minimumCellWidth: androidx.compose.ui.unit.Dp = 120.dp,
    private val horizontalSpacing: androidx.compose.ui.unit.Dp = 8.dp,
    private val cornerRadius: androidx.compose.ui.unit.Dp = 16.dp,
    private val fixedColumns: Int? = null
) : Shape {

    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density
    ): Outline {
        val horizontalPaddingPx =
            with(density) {
                horizontalPadding.toPx()
            }

        val minimumCellWidthPx =
            with(density) {
                minimumCellWidth.toPx()
            }

        val horizontalSpacingPx =
            with(density) {
                horizontalSpacing.toPx()
            }

        val requestedRadiusPx =
            with(density) {
                cornerRadius.toPx()
            }

        val availableWidth =
            (
                    size.width -
                            horizontalPaddingPx *
                            2f
                    )
                .coerceAtLeast(
                    0f
                )

        val columnCount = fixedColumns ?:
            max(
                1,
                floor(
                    (
                            availableWidth +
                                    horizontalSpacingPx
                            ) /
                            (
                                    minimumCellWidthPx +
                                            horizontalSpacingPx
                                    )
                ).toInt()
            )

        val totalSpacing =
            horizontalSpacingPx *
                    (
                            columnCount -
                                    1
                            )

        val cellWidth =
            (
                    availableWidth -
                            totalSpacing
                    ) /
                    columnCount

        val radius =
            requestedRadiusPx
                .coerceAtMost(
                    cellWidth /
                            2f
                )
                .coerceAtMost(
                    size.height
                )

        val path =
            Path()

        /*
         * Everything above the final corner radius remains fully visible.
         */
        path.addRect(
            Rect(
                left = 0f,
                top = 0f,
                right = size.width,
                bottom =
                    (
                            size.height -
                                    radius
                            )
                        .coerceAtLeast(
                            0f
                        )
            )
        )

        /*
         * Each column gets its own rounded lower corners. The spaces between
         * columns reveal the screen background and visually continue the
         * natural curve already used by every comic cover.
         */
        repeat(
            columnCount
        ) {
                columnIndex ->

            val left =
                horizontalPaddingPx +
                        columnIndex *
                        (
                                cellWidth +
                                        horizontalSpacingPx
                                )

            val right =
                left +
                        cellWidth

            path.addRoundRect(
                RoundRect(
                    left = left,
                    top = 0f,
                    right = right,
                    bottom = size.height,
                    topLeftCornerRadius =
                        CornerRadius.Zero,
                    topRightCornerRadius =
                        CornerRadius.Zero,
                    bottomRightCornerRadius =
                        CornerRadius(
                            radius,
                            radius
                        ),
                    bottomLeftCornerRadius =
                        CornerRadius(
                            radius,
                            radius
                        )
                )
            )
        }

        return Outline.Generic(
            path
        )
    }
}

@Composable
private fun EmptyLibraryMessage() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Your library is empty", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text("Tap + to import a CBZ, CBR, or PDF", style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ComicGridItem(
    modifier: Modifier = Modifier,
    comic: Comic,
    panelProgress: PanelAnalysisProgress?,
    listView: Boolean = false,
    optimizeGrid: Boolean = false,
    isEditing: Boolean,
    isSelected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
    onToggleSelection: () -> Unit,
    onLongPress: () -> Unit,
    onToggleFavorite: () -> Unit
) {
    val opening = rememberComicOpeningSource(comic, deferBounds = optimizeGrid)
    val editInteraction = remember { MutableInteractionSource() }
    val editPressed by editInteraction.collectIsPressedAsState()
    val editScale by animateFloatAsState(
        targetValue = if (editPressed) 0.97f else 1f,
        animationSpec = androidx.compose.animation.core.spring(),
        label = "Edit press feedback"
    )
    val editHaptics = LocalHapticFeedback.current

    if (listView) {
        Row(modifier.graphicsLayer { scaleX = editScale; scaleY = editScale }.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(comicReaderDockShade()).combinedClickable(interactionSource = editInteraction, indication = androidx.compose.foundation.LocalIndication.current, enabled = enabled,
                onClick = { if (isEditing) onToggleSelection() else opening.open(onClick) }, onLongClick = { editHaptics.performHapticFeedback(HapticFeedbackType.LongPress); onLongPress() })
            .padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            val coverProbe = remember(comic.coverPagePath) { CoverRequestProbe("list") }
            AsyncImage(model = comic.coverPagePath, imageLoader = libraryCoverLoader(), contentDescription = comic.title,
                onLoading = { coverProbe.loading() },
                onSuccess = { state ->
                    opening.recordCover(state.result.memoryCacheKey)
                    val drawable = state.result.drawable
                    coverProbe.success(state.result.dataSource.name, drawable.intrinsicWidth, drawable.intrinsicHeight)
                },
                onError = { coverProbe.error(it.result.throwable.javaClass.simpleName) },
                contentScale = ContentScale.Crop, modifier = Modifier.width(56.dp).aspectRatio(2f / 3f).then(opening.modifier)
                    .clip(RoundedCornerShape(6.dp)))
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(comic.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleSmall)
                Text(if (comic.isFinished) "Finished" else "${comic.pageCount} pages",
                    style = MaterialTheme.typography.bodySmall)
            }
            if (isEditing) Checkbox(checked = isSelected, onCheckedChange = { onToggleSelection() })
            else IconButton(onClick = onToggleFavorite, enabled = enabled) {
                Icon(if (comic.isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                    contentDescription = "Toggle favorite", tint = MaterialTheme.colorScheme.primary)
            }
        }
        return
    }
    val finishedColorFilter =
        remember(comic.isFinished) {
            if (comic.isFinished) {
                ColorFilter.colorMatrix(
                    ColorMatrix().apply {
                        setToSaturation(0f)
                    }
                )
            } else {
                null
            }
        }

    val tileShape = MaterialTheme.shapes.medium
    // The two original transforms are consecutive and have identical bounds.
    // Combine the press scale with its existing clip into one graphics layer.
    val pressAndClip = if (optimizeGrid) {
        Modifier.graphicsLayer {
            scaleX = editScale
            scaleY = editScale
            shape = tileShape
            clip = true
        }
    } else {
        Modifier.graphicsLayer { scaleX = editScale; scaleY = editScale }.clip(tileShape)
    }
    Column(
        modifier = modifier
            .then(pressAndClip)
            .combinedClickable(interactionSource = editInteraction, indication = androidx.compose.foundation.LocalIndication.current,
                enabled = enabled,
                onClick = { if (isEditing) onToggleSelection() else opening.open(onClick) },
                onLongClick = { editHaptics.performHapticFeedback(HapticFeedbackType.LongPress); onLongPress() }
            )
    ) {
        Box {
            val coverProbe = remember(comic.coverPagePath) { CoverRequestProbe("grid") }
            AsyncImage(
                model = comic.coverPagePath,
                imageLoader = libraryCoverLoader(),
                contentDescription = comic.title,
                contentScale = ContentScale.Crop,
                colorFilter = finishedColorFilter,
                onLoading = { coverProbe.loading() },
                onSuccess = { state ->
                    opening.recordCover(state.result.memoryCacheKey)
                    val drawable = state.result.drawable
                    coverProbe.success(state.result.dataSource.name, drawable.intrinsicWidth, drawable.intrinsicHeight)
                },
                onError = { coverProbe.error(it.result.throwable.javaClass.simpleName) },
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(2f / 3f)
                    .then(opening.modifier)
                    .clip(RoundedCornerShape(12.dp))
                    .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                    .then(
                        if (isSelected) Modifier.border(
                            3.dp,
                            MaterialTheme.colorScheme.primary,
                            MaterialTheme.shapes.medium
                        ) else Modifier
                    )
            )
            if (!comic.isFinished && !isEditing && comic.pageCount > 1 && comic.lastReadPage > 0) {
                val progress = comic.readingProgress()
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .clip(RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.BottomStart
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .background(Color.Black.copy(alpha = 0.65f))
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(progress)
                                .fillMaxHeight()
                                .background(MaterialTheme.colorScheme.primary)
                        )
                    }
                }
            }
            if (comic.isFinished) {
                Icon(
                    imageVector = Icons.Default.CheckCircle,
                    contentDescription = "Finished",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(8.dp)
                        .size(30.dp)
                        .background(
                            color = MaterialTheme.colorScheme.surface,
                            shape = androidx.compose.foundation.shape.CircleShape
                        )
                )
            }

            if (isEditing) {
                Checkbox(
                    checked = isSelected,
                    onCheckedChange = { onToggleSelection() },
                    modifier = Modifier.align(Alignment.TopStart)
                )
            } else {
                IconButton(
                    onClick = onToggleFavorite,
                    enabled = enabled,
                    modifier = Modifier.align(Alignment.TopEnd).padding(2.dp)
                ) {
                    Icon(
                        imageVector = if (comic.isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                        contentDescription = if (comic.isFavorite) "Remove favorite" else "Add favorite",
                        modifier = Modifier.size(30.dp).background(Color.Black.copy(alpha = 0.76f), CircleShape).padding(6.dp),
                        tint = if (comic.isFavorite) MaterialTheme.colorScheme.primary else Color.White
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ComicDetailsSheet(
    comic: Comic,
    inContinueReading: Boolean,
    onDismiss: () -> Unit,
    onRead: () -> Unit,
    onFavorite: () -> Unit,
    onRename: () -> Unit,
    onToggleFinished: () -> Unit,
    onRemoveFromContinue: () -> Unit,
    onDelete: () -> Unit
) {
    val opening = rememberComicOpeningSource(comic)
    val colors = MaterialTheme.colorScheme
    val dark = isSystemInDarkTheme()
    val shape = RoundedCornerShape(20.dp)
    val sheetShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    val progress = if (comic.isFinished) 1f else if (comic.dateLastOpened == null && comic.lastReadPage == 0) 0f else comic.readingProgress()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        // Do not draw a rim on the modal modifier: it can be positioned
        // outside the sliding sheet and leave a horizontal line on screen.
        shape = sheetShape,
        containerColor = if (dark) Color(0xFF26272A) else Color(0xFFF0F1F3),
        contentColor = colors.onSurface,
        tonalElevation = 0.dp,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = 20.dp)) {
            Text("Comic details", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(16.dp))
            Row(
                Modifier.fillMaxWidth()
                    .comicCardGlass(shape, dark)
                    .clip(shape)
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AsyncImage(model = comic.coverPagePath, contentDescription = comic.title,
                    contentScale = ContentScale.Fit,
                    onSuccess = { opening.recordCover(it.result.memoryCacheKey) },
                    modifier = Modifier.width(96.dp).aspectRatio(2f / 3f).then(opening.modifier).clip(RoundedCornerShape(10.dp)))
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(comic.libraryDisplayTitle(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    Text("${comic.pageCount} pages · ${if (comic.isFinished) "Finished" else if (progress == 0f) "Unread" else "${(progress * 100).roundToInt()}% read"}",
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    Spacer(Modifier.height(10.dp))
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape))
                    Spacer(Modifier.height(10.dp))
                    GlassActionTextButton(onClick = { opening.open(onRead) }) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (progress == 0f) "Read" else if (comic.isFinished) "Open" else "Resume")
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            ComicDetailsAction(if (comic.isFavorite) "Remove from favorites" else "Add to favorites",
                if (comic.isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder, onFavorite)
            ComicDetailsAction("Rename comic", Icons.Default.Edit, onRename)
            ComicDetailsAction(
                if (comic.isFinished) "Mark as unfinished" else "Mark as finished",
                if (comic.isFinished) Icons.Outlined.CheckCircle else Icons.Default.CheckCircle,
                onToggleFinished
            )
            if (inContinueReading) ComicDetailsAction("Remove from Continue Reading", Icons.Default.RemoveCircleOutline, onRemoveFromContinue)
            HorizontalDivider(
                Modifier.padding(vertical = 8.dp),
                color = colors.onSurface.copy(alpha = 0.12f)
            )
            ComicDetailsAction("Remove from library", Icons.Default.Delete, onDelete, colors.error)
        }
    }
}

@Composable
private fun ComicDetailsAction(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    tint: Color = MaterialTheme.colorScheme.onSurface
) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick)
        .heightIn(min = 52.dp).padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(16.dp))
        Text(label, color = tint, style = MaterialTheme.typography.bodyLarge)
    }
}
