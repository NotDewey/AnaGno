package com.comicreader.app.ui.navigation

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.animation.EnterTransition
import androidx.compose.ui.platform.LocalContext
import com.comicreader.app.ui.library.LocalLibraryGridOptimization
import com.comicreader.app.data.repository.ComicRepository
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

import com.comicreader.app.ui.components.liquidAction
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.comicreader.app.ui.collections.CollectionsScreen
import com.comicreader.app.ui.components.ComicReaderBottomBar
import com.comicreader.app.ui.components.ComicReaderNavigationRail
import com.comicreader.app.ui.components.ContextualDockAction
import com.comicreader.app.ui.haptics.AppHaptics
import com.comicreader.app.ui.layout.AdaptiveContentFrame
import com.comicreader.app.ui.layout.ProvideAppLayoutInfo
import com.comicreader.app.ui.library.LibraryScreen
import com.comicreader.app.ui.library.LibraryManagementAction
import com.comicreader.app.ui.library.LibraryViewModel
import com.comicreader.app.ui.ratings.RatingsScreen
import com.comicreader.app.ui.reader.ReaderScreen
import com.comicreader.app.ui.settings.SettingsScreen
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.haze

// V3.7 compares the library grid with the original 24 dp glass in BOTH modes.
private const val GRID_MODE_EXTRA = "anagno_diagnostic_grid_mode"

private fun Context.libraryGridOptimizationForLaunch(): Boolean {
    var current: Context = this
    while (true) {
        if (current is Activity) {
            return current.intent?.getStringExtra(GRID_MODE_EXTRA) != "baseline"
        }
        if (current !is ContextWrapper) return true
        val next = current.baseContext ?: return true
        if (next === current) return true
        current = next
    }
}

// Resolve the existing singleton lazily, only after an accepted cover tap.
@EntryPoint
@InstallIn(SingletonComponent::class)
interface ReaderOpeningRepositoryEntryPoint {
    fun openingRepository(): ComicRepository
}

private fun Context.openingModeForLaunch(): String? {
    var current: Context = this
    while (true) {
        if (current is Activity) {
            return current.intent?.getStringExtra("anagno_diagnostic_reader_open_mode")
                ?.takeIf { it == "baseline" || it == "optimized" }
        }
        if (current !is ContextWrapper) return null
        val next = current.baseContext ?: return null
        if (next === current) return null
        current = next
    }
}

private const val LIBRARY_MANAGEMENT_REQUEST = "library_management_request"

private object Routes {
    const val LIBRARY =
        "library"
    const val COLLECTIONS =
        "collections"
    const val RATINGS =
        "ratings"
    const val READER =
        "reader/{comicId}"
    const val SETTINGS = "settings"

    fun reader(
        comicId: Long
    ) =
        "reader/$comicId"

    val bottomNavRoutes =
        setOf(
            LIBRARY,
            COLLECTIONS,
            RATINGS
        )
}

@OptIn(
    ExperimentalLayoutApi::class
)
@Composable
fun ComicReaderNavHost(
    navController:
    NavHostController =
        rememberNavController()
) {
    val backStackEntry by
    navController
        .currentBackStackEntryAsState()

    val currentRoute =
        backStackEntry
            ?.destination
            ?.route

    val showAppNavigation =
        currentRoute in
                Routes.bottomNavRoutes

    val context = LocalContext.current
    val optimizeLibraryGrid = remember(context) { context.libraryGridOptimizationForLaunch() }
    val darkTheme = isSystemInDarkTheme()
    LaunchedEffect(optimizeLibraryGrid, darkTheme) {
        val mode = if (optimizeLibraryGrid) "optimized" else "baseline"
        Log.i("AnagnoGridDiag", "version=3.7 mode=$mode radiusDp=24 dark=$darkTheme")
    }

    val hapticView =
        LocalView.current

    val openingMode = remember(context) { context.openingModeForLaunch() }
    // Host lifetime, not Dialog lifetime. Cancels normally when NavHost leaves composition.
    val openingScope = rememberCoroutineScope()
    val appContext = context.applicationContext
    val opening = remember(hapticView, openingMode, openingScope, appContext, navController) {
        ComicOpeningController(
            openingMode,
            openingScope,
            loadRefs = { comic ->
                EntryPointAccessors.fromApplication(
                    appContext,
                    ReaderOpeningRepositoryEntryPoint::class.java
                ).openingRepository().getPageRefs(comic)
            },
            onDismissAfterNavigation = { comicId ->
                val entry = navController.currentBackStackEntry
                if (entry?.destination?.route == Routes.READER &&
                    entry.arguments?.getLong("comicId") == comicId
                ) {
                    navController.popBackStack()
                }
            }
        ) { AppHaptics.comicOpen(hapticView) }
    }
    val openComic:
                (Long) -> Unit =
        remember(
            navController,
            hapticView,
            opening
        ) {
            { comicId ->
                if (navController.currentDestination?.route in Routes.bottomNavRoutes) {
                if (!opening.acceptedHaptic) {
                    AppHaptics.comicOpen(hapticView)
                    opening.markNavigationHaptic()
                }

                navController.navigate(
                    Routes.reader(
                        comicId
                    )
                )
                }
            }
        }

    var contextualDockAction by
    remember {
        mutableStateOf<
                ContextualDockAction?
                >(
            null
        )
    }

    val updateContextualDockAction:
                (ContextualDockAction?) -> Unit =
        remember {
            {
                    action ->
                contextualDockAction =
                    action
            }
        }

    val activeContextualDockAction =
        contextualDockAction
            ?.takeIf { action ->
                action.route ==
                        currentRoute
            }

    CompositionLocalProvider(
        LocalComicOpening provides opening,
        LocalLibraryGridOptimization provides optimizeLibraryGrid
    ) {
    ProvideAppLayoutInfo {
            layoutInfo ->

        val showNavigationRail =
            showAppNavigation &&
                    layoutInfo
                        .useNavigationRail

        val showBottomDock =
            showAppNavigation &&
                    !layoutInfo
                        .useNavigationRail

        val navigationRailWidth =
            if (
                showNavigationRail
            ) {
                80.dp
            } else {
                0.dp
            }

        val hazeState =
            remember {
                HazeState()
            }

        val sourceModifier =
            if (
                showBottomDock
            ) {
                Modifier.haze(
                    state =
                        hazeState,
                    style =
                        HazeStyle(
                            tint =
                                MaterialTheme
                                    .colorScheme
                                    .surface
                                    .copy(
                                        alpha =
                                            0.58f
                                    ),
                            blurRadius =
                                24.dp,
                            noiseFactor =
                                0.035f
                        )
                )
            } else {
                Modifier
            }

        Box(
            modifier =
                Modifier.fillMaxSize()
        ) {
            if (
                showNavigationRail
            ) {
                Box(
                    modifier = Modifier
                        .align(
                            Alignment.CenterStart
                        )
                        .fillMaxSize()
                ) {
                    ComicReaderNavigationRail(
                        navController =
                            navController
                    )
                }
            }

            /*
             * The Haze source is restricted to the actual app-content area
             * above the system navigation bar. This prevents the light
             * navigation-bar boundary from being sampled into the glass dock.
             *
             * The floating dock remains a sibling outside this source, so its
             * icons and selection animation stay sharp.
             */
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(
                        WindowInsets
                            .navigationBars
                            .only(
                                WindowInsetsSides
                                    .Bottom
                            )
                    )
                    .then(
                        sourceModifier
                    )
            ) {
                Scaffold(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(
                            start =
                                navigationRailWidth
                        ),
                    contentWindowInsets =
                        WindowInsets(
                            0,
                            0,
                            0,
                            0
                        )
                ) { contentPadding ->
                    NavHost(
                        navController =
                            navController,
                        startDestination =
                            Routes.LIBRARY,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(
                                contentPadding
                            )
                            .consumeWindowInsets(
                                contentPadding
                            )
                    ) {
                        composable(
                            Routes.LIBRARY
                        ) { libraryEntry ->
                            val managementRequest by libraryEntry.savedStateHandle
                                .getStateFlow<String?>(LIBRARY_MANAGEMENT_REQUEST, null)
                                .collectAsState()
                            AdaptiveContentFrame {
                                LibraryScreen(
                                    onComicClick = {
                                            comic ->
                                        openComic(
                                            comic.id
                                        )
                                    },
                                    onContextualActionChanged =
                                        updateContextualDockAction,
                                    onOpenSettings = {
                                        if (navController.currentDestination?.route == Routes.LIBRARY) {
                                            navController.navigate(Routes.SETTINGS) {
                                                launchSingleTop = true
                                            }
                                        }
                                    },
                                    managementRequest = LibraryManagementAction.values()
                                        .firstOrNull { it.name == managementRequest },
                                    onManagementRequestHandled = {
                                        libraryEntry.savedStateHandle.set<String?>(LIBRARY_MANAGEMENT_REQUEST, null)
                                    }
                                )
                            }
                        }

                        composable(Routes.SETTINGS) {
                            val libraryEntry = remember(navController) {
                                navController.getBackStackEntry(Routes.LIBRARY)
                            }
                            val libraryViewModel: LibraryViewModel = hiltViewModel(libraryEntry)
                            val libraryState by libraryViewModel.uiState.collectAsState()
                            fun returnToManage(action: LibraryManagementAction) {
                                if (navController.currentDestination?.route != Routes.SETTINGS) return
                                libraryEntry.savedStateHandle[LIBRARY_MANAGEMENT_REQUEST] = action.name
                                navController.popBackStack()
                            }
                            AdaptiveContentFrame {
                                SettingsScreen(
                                    onBack = { navController.popBackStack() },
                                    canManageLibrary = libraryState.totalLibraryCount > 0,
                                    canManageContinueReading = libraryState.totalReadingCount > 0,
                                    onManageLibrary = { returnToManage(LibraryManagementAction.LIBRARY) },
                                    onManageContinueReading = { returnToManage(LibraryManagementAction.CONTINUE_READING) }
                                )
                            }
                        }

                        composable(
                            Routes.COLLECTIONS
                        ) {
                            AdaptiveContentFrame {
                                CollectionsScreen(
                                    onComicClick = {
                                            comic ->
                                        openComic(
                                            comic.id
                                        )
                                    },
                                    onContextualActionChanged =
                                        updateContextualDockAction
                                )
                            }
                        }

                        composable(
                            Routes.RATINGS
                        ) {
                            AdaptiveContentFrame {
                                RatingsScreen(
                                    onComicClick = {
                                            comic ->
                                        opening.start(comic, null) { openComic(comic.id) }
                                    }
                                )
                            }
                        }

                        composable(
                            route =
                                Routes.READER,
                            // The opening overlay owns the transition; don't
                            // crossfade the Library a second time underneath it.
                            enterTransition = {
                                if (opening.request?.motion?.continuous == true)
                                    EnterTransition.None else null
                            },
                            arguments =
                                listOf(
                                    navArgument(
                                        "comicId"
                                    ) {
                                        type =
                                            NavType
                                                .LongType
                                    }
                                )
                        ) { entry ->
                            val handoff = opening.request?.takeIf {
                                it.comic.id == entry.arguments?.getLong("comicId")
                            }?.motion?.takeIf { it.continuous }?.handoff
                            CompositionLocalProvider(LocalReaderOpeningHandoff provides handoff) {
                                // The animated cover is owned by the overlay only.
                                // Even after a timeout, never create a second cover.
                                ReaderScreen(
                                    onBack = { navController.popBackStack() }
                                )
                            }
                        }
                    }
                }
            }

            if (
                showBottomDock
            ) {
                ComicReaderBottomBar(
                    navController =
                        navController,
                    hazeState =
                        hazeState,
                    contextualAction =
                        activeContextualDockAction,
                    modifier =
                        Modifier.align(
                            Alignment.BottomCenter
                        )
                )
            }

            if (
                showNavigationRail &&
                activeContextualDockAction !=
                null
            ) {
                FloatingActionButton(
                    containerColor = if (isSystemInDarkTheme()) MaterialTheme.colorScheme.primaryContainer else Color(0xFF315DAB),
                    contentColor = if (isSystemInDarkTheme()) MaterialTheme.colorScheme.onPrimaryContainer else Color.White,
                    onClick =
                        activeContextualDockAction
                            .onClick,
                    modifier = Modifier
                        .align(
                            Alignment.BottomEnd
                        )
                        .navigationBarsPadding()
                        .padding(
                            24.dp
                        )
                        .liquidAction()
                ) {
                    Icon(
                        imageVector =
                            Icons.Default.Add,
                        contentDescription =
                            activeContextualDockAction
                                .contentDescription
                    )
                }
            }
        }
    }
    ComicOpeningOverlay(opening)
    }
}
