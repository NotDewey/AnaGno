package com.comicreader.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.CollectionsBookmark
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import kotlinx.coroutines.delay
import kotlin.math.abs

data class BottomNavItem(
    val route: String,
    val label: String,
    val icon: ImageVector,
    val selectedIcon: ImageVector
)

data class ContextualDockAction(
    val route: String,
    val contentDescription: String,
    val onClick: () -> Unit
)

private const val DOCK_SCALE = 1.15f

val bottomNavItems =
    listOf(
        BottomNavItem(
            "library",
            "Library",
            Icons.Outlined.MenuBook,
            Icons.Filled.MenuBook
        ),
        BottomNavItem(
            "collections",
            "Collections",
            Icons.Outlined.CollectionsBookmark,
            /*
             * Keep the selected state outlined too. The moving selection
             * pill and icon scale already communicate that the
             * tab is active without turning the icon into a heavy solid mass.
             */
            Icons.Outlined.CollectionsBookmark
        ),
        BottomNavItem(
            "ratings",
            "Ratings",
            Icons.Outlined.StarBorder,
            Icons.Filled.Star
        )
    )

@Composable
fun ComicReaderBottomBar(
    navController: NavHostController,
    contextualAction: ContextualDockAction? = null,
    modifier: Modifier = Modifier
) {
    val backStackEntry by
    navController
        .currentBackStackEntryAsState()

    val currentDestination =
        backStackEntry
            ?.destination

    val currentRoute =
        currentDestination
            ?.route

    val selectedIndex =
        bottomNavItems
            .indexOfFirst { item ->
                currentDestination
                    ?.hierarchy
                    ?.any {
                        it.route ==
                                item.route
                    } ==
                        true
            }
            .coerceAtLeast(0)

    val activeContextualAction =
        contextualAction
            ?.takeIf { action ->
                action.route ==
                        currentRoute
            }

    /*
     * Preserve the last action while its bubble retracts, so the exit
     * animation never loses its icon or click callback halfway through.
     */
    var renderedAction by
    remember {
        mutableStateOf<
                ContextualDockAction?
                >(
            null
        )
    }

    var shouldRevealAction by
    remember {
        mutableStateOf(
            false
        )
    }

    LaunchedEffect(
        activeContextualAction
    ) {
        if (
            activeContextualAction !=
            null
        ) {
            renderedAction =
                activeContextualAction
        }
    }

    /*
     * The action remains hidden for five seconds after entering Library or
     * Collections. It then separates from the main pill like a glass droplet.
     */
    LaunchedEffect(
        currentRoute,
        activeContextualAction !=
                null
    ) {
        shouldRevealAction =
            false

        if (
            activeContextualAction !=
            null
        ) {
            delay(
                5_000L
            )

            shouldRevealAction =
                true
        }
    }

    val separationProgress =
        remember {
            Animatable(
                0f
            )
        }

    LaunchedEffect(
        shouldRevealAction,
        activeContextualAction
    ) {
        separationProgress
            .animateTo(
                targetValue =
                    if (
                        shouldRevealAction
                    ) {
                        1f
                    } else {
                        0f
                    },
                animationSpec =
                    tween(
                        durationMillis =
                            if (
                                shouldRevealAction
                            ) {
                                680
                            } else {
                                300
                            },
                        easing =
                            FastOutSlowInEasing
                    )
            )

        if (
            !shouldRevealAction &&
            activeContextualAction ==
            null
        ) {
            renderedAction =
                null
        }
    }

    // Match the detached action to the pill's height and corner radius.
    // The group keeps a fixed height throughout the separation animation.
    val dockHeight = 58.5.dp * DOCK_SCALE
    val actionSize = dockHeight
    val mainY = (actionSize - dockHeight) / 2
    val dockShape = RoundedCornerShape(24.25.dp * DOCK_SCALE)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(
                horizontal = 16.dp
            )
            .padding(
                bottom = 12.dp
            ),
        contentAlignment =
            Alignment.Center
    ) {
        BoxWithConstraints(
            modifier =
                Modifier.fillMaxWidth().height(actionSize)
        ) {
            val progress =
                separationProgress
                    .value
                    .coerceIn(
                        0f,
                        1f
                    )

            val actionGap =
                10.dp * DOCK_SCALE

            // Enlarge the balanced dock proportionally, capping its width
            // on narrow screens to leave room for the contextual action.
            val preferredMinWidth = 56.dp * bottomNavItems.size
            val nominalMainWidth = (maxWidth * 0.65f)
                .coerceAtLeast(minOf(preferredMinWidth, maxWidth))
                .coerceAtMost(maxWidth)
            val preferredSpacing = nominalMainWidth / bottomNavItems.size * DOCK_SCALE
            val baseMainWidth = (dockHeight + preferredSpacing * (bottomNavItems.size - 1))
                .coerceAtMost(maxWidth)
            val separatedMainWidth = minOf(
                baseMainWidth,
                (maxWidth - actionSize - actionGap).coerceAtLeast(0.dp)
            )

            val initialMainX =
                (
                        maxWidth -
                                baseMainWidth
                        ) / 2

            val finalGroupWidth =
                separatedMainWidth +
                        actionGap +
                        actionSize

            val finalGroupX =
                (
                        maxWidth -
                                finalGroupWidth
                        ) / 2

            val mainWidth =
                lerpDockDp(
                    start =
                        baseMainWidth,
                    end =
                        separatedMainWidth,
                    fraction =
                        progress
                )

            val mainX =
                lerpDockDp(
                    start =
                        initialMainX,
                    end =
                        finalGroupX,
                    fraction =
                        progress
                )

            /*
             * The action starts partially inside the main pill, then pulls
             * outward while the main pill slides left.
             */
            val initialActionX =
                initialMainX +
                        baseMainWidth -
                        50.dp * DOCK_SCALE

            val finalActionX =
                finalGroupX +
                        separatedMainWidth +
                        actionGap

            val actionX =
                lerpDockDp(
                    start =
                        initialActionX,
                    end =
                        finalActionX,
                    fraction =
                        progress
                )

            val actionAlpha =
                (
                        (
                                progress -
                                        0.08f
                                ) /
                                0.72f
                        )
                    .coerceIn(
                        0f,
                        1f
                    )

            val actionScale =
                0.34f +
                        0.66f *
                        progress

            /*
             * A temporary bridge makes the split feel like a drop of water
             * stretching away from the larger glass surface.
             */
            val bridgeAlpha =
                (
                        1f -
                                abs(
                                    progress *
                                            2f -
                                            1f
                                )
                        )
                    .coerceIn(
                        0f,
                        1f
                    ) *
                        0.78f

            val mainRight =
                mainX +
                        mainWidth

            val bridgeLeft =
                mainRight -
                        11.dp * DOCK_SCALE

            val bridgeRight =
                actionX +
                        11.dp * DOCK_SCALE

            val bridgeWidth =
                (
                        bridgeRight -
                                bridgeLeft
                        )
                    .coerceAtLeast(
                        0.dp
                    )

            if (
                renderedAction !=
                null &&
                bridgeWidth >
                0.dp
            ) {
                Box(
                    modifier = Modifier
                        .offset(
                            x =
                                bridgeLeft,
                            y =
                                (
                                        actionSize -
                                                28.dp * DOCK_SCALE
                                        ) / 2
                        )
                        .width(
                            bridgeWidth
                        )
                        .height(
                            28.dp * DOCK_SCALE
                        )
                        .graphicsLayer {
                            alpha =
                                bridgeAlpha
                        }
                        .clip(
                            RoundedCornerShape(
                                50
                            )
                        )
                        .background(
                            if (isSystemInDarkTheme()) Color(0xFF292A2D)
                            else comicReaderDockShade().copy(alpha = 0.975f)
                        )
                )
            }

            GlassNavigationSurface(
                // Preserve proportional clearance around the scaled highlight.
                shape = dockShape,
                modifier = Modifier
                    .offset(
                        x = mainX,
                        y = mainY
                    )
                    .width(
                        mainWidth
                    )
                    .height(
                        dockHeight
                    )
            ) {
                BottomNavigationItems(
                    navController =
                        navController,
                    selectedIndex =
                        selectedIndex
                )
            }

            // V3.19.1: the contextual action is decorative until separated.
            // An alpha-zero or disabled pointer-input node can still win hit
            // testing against the underlying Ratings button.
            val actionCanReceiveInput =
                shouldRevealAction &&
                    progress >= 0.999f &&
                    activeContextualAction != null &&
                    renderedAction?.route == activeContextualAction.route &&
                    actionX >= mainRight + 8.dp * DOCK_SCALE

            renderedAction
                ?.takeIf { actionAlpha > 0f }
                ?.let { action ->
                    // The detached bubble uses the same satin glass as
                    // Search and Resume, with no backdrop sampling.
                    GlassNavigationSurface(
                        accented = true,
                        shape = dockShape,
                        modifier = Modifier
                            .offset(x = actionX)
                            .size(actionSize)
                            .then(
                                if (actionCanReceiveInput) {
                                    Modifier.liquidAction(depth = false)
                                } else {
                                    Modifier
                                }
                            )
                            .graphicsLayer {
                                alpha = actionAlpha
                                scaleX = actionScale
                                scaleY = actionScale
                            }
                            .zIndex(20f)
                    ) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            ContextualDockIconButton(
                                interactive = actionCanReceiveInput,
                                onClick = { activeContextualAction?.onClick?.invoke() }
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Add,
                                    contentDescription = action.contentDescription,
                                    tint = Color.White,
                                    modifier = Modifier
                                        .size(30.dp * DOCK_SCALE)
                                        .graphicsLayer {
                                            val iconScale = 0.76f + actionAlpha * 0.24f
                                            scaleX = iconScale
                                            scaleY = iconScale
                                        }
                                )
                            }
                        }
                    }
                }
        }
    }
}

// While the action is entering or retracting, keep its icon visible
// but do not attach an IconButton or pointer-input modifier to its surface.
@Composable
private fun ContextualDockIconButton(
    interactive: Boolean,
    onClick: () -> Unit,
    content: @Composable () -> Unit
) {
    if (interactive) {
        IconButton(onClick = onClick, modifier = Modifier.size(58.dp * DOCK_SCALE)) {
            content()
        }
    } else {
        Box(modifier = Modifier.size(58.dp * DOCK_SCALE), contentAlignment = Alignment.Center) {
            content()
        }
    }
}

@Composable
private fun BottomNavigationItems(
    navController: NavHostController,
    selectedIndex: Int
) {
    BoxWithConstraints(
        modifier =
            Modifier.fillMaxSize()
    ) {
        // Scale the button, highlight and equal margins together.
        val preferredButtonSize = 56.dp * DOCK_SCALE
        val sideInset = ((maxHeight - preferredButtonSize) / 2).coerceAtLeast(0.dp)
        val usableWidth = (maxWidth - sideInset * 2).coerceAtLeast(0.dp)
        val itemWidth = usableWidth / bottomNavItems.size

        val buttonSize = minOf(preferredButtonSize, itemWidth, maxHeight)
        val indicatorSize = minOf(46.dp * DOCK_SCALE, buttonSize)
        val itemSpacing = (usableWidth - buttonSize) / (bottomNavItems.size - 1)

        val indicatorOffset by
        animateDpAsState(
            targetValue =
                sideInset + itemSpacing * selectedIndex + (buttonSize - indicatorSize) / 2,
            animationSpec =
                spring(
                    dampingRatio =
                        0.78f,
                    stiffness =
                        430f
                ),
            label =
                "Bottom dock indicator"
        )

        val indicatorY =
            (
                    maxHeight -
                            indicatorSize
                    ) / 2

        val dark = isSystemInDarkTheme()
        val indicatorShape = RoundedCornerShape(18.dp * DOCK_SCALE)
        val indicatorColor = MaterialTheme.colorScheme.onSurface
        Box(
            modifier = Modifier
                .offset(x = indicatorOffset, y = indicatorY)
                .size(indicatorSize)
                .clip(indicatorShape)
                .background(
                    Brush.verticalGradient(
                        listOf(
                            indicatorColor.copy(alpha = if (dark) 0.18f else 0.055f),
                            indicatorColor.copy(alpha = if (dark) 0.10f else 0.115f)
                        )
                    )
                )
                .border(
                    width = 0.75.dp * DOCK_SCALE,
                    brush = glassRim(dark),
                    shape = indicatorShape
                )
        )

        val buttonY =
            (
                    maxHeight -
                            buttonSize
                    ) / 2

        // Match the Library's monochrome controls at full opacity. The
        // selection pill, icon shape and scale still identify the active tab.
        val iconColor = MaterialTheme.colorScheme.onSurface

        bottomNavItems
            .forEachIndexed {
                    index,
                    item ->

                val selected =
                    index ==
                            selectedIndex

                val buttonX = sideInset + itemSpacing * index

                val iconScale by
                animateFloatAsState(
                    targetValue =
                        if (
                            selected
                        ) {
                            1.10f
                        } else {
                            1f
                        },
                    animationSpec =
                        spring(
                            dampingRatio =
                                0.72f,
                            stiffness =
                                520f
                        ),
                    label =
                        "${item.label} scale"
                )

                IconButton(
                    onClick = {
                        navigateToBottomDestination(
                            navController =
                                navController,
                            route =
                                item.route
                        )
                    },
                    modifier = Modifier
                        .offset(
                            x =
                                buttonX,
                            y =
                                buttonY
                        )
                        .size(
                            buttonSize
                        )
                ) {
                    Icon(
                        imageVector =
                            if (
                                selected
                            ) {
                                item.selectedIcon
                            } else {
                                item.icon
                            },
                        contentDescription =
                            item.label,
                        tint =
                            iconColor,
                        modifier = Modifier
                            .size(
                                24.dp * DOCK_SCALE
                            )
                            .graphicsLayer {
                                scaleX =
                                    iconScale
                                scaleY =
                                    iconScale
                            }
                    )
                }
            }
    }
}

private fun lerpDockDp(
    start: Dp,
    end: Dp,
    fraction: Float
): Dp =
    Dp(
        start.value +
                (
                        end.value -
                                start.value
                        ) *
                fraction
    )

@Composable
fun GlassNavigationSurface(
    modifier: Modifier = Modifier,
    accented: Boolean = false,
    shape: Shape =
        RoundedCornerShape(
            30.dp
        ),
    content:
    @Composable
    BoxScope.() -> Unit
) {
    // Use a controlled satin surface in both themes. The live Haze
    // backdrop could introduce a bright horizontal band when sampling the
    // content/system-bar boundary on some Samsung devices.
    Box(modifier = modifier) {
        GlassActionSurface(
            modifier = Modifier.matchParentSize(),
            accented = accented,
            shape = shape,
            elevation = 6.dp,
            dockBody = !accented
        )
        content()
    }
}

private fun navigateToBottomDestination(
    navController: NavHostController,
    route: String
) {
    android.util.Log.d("AnagnoDock", "tap from=${navController.currentDestination?.route} to=$route")
    navController.navigate(
        route
    ) {
        popUpTo(
            navController
                .graph
                .findStartDestination()
                .id
        ) {
            saveState =
                true
        }

        launchSingleTop =
            true
        restoreState =
            true
    }
    android.util.Log.d("AnagnoDock", "destination=${navController.currentDestination?.route} requested=$route")
}

@Composable
fun ComicReaderNavigationRail(
    navController: NavHostController
) {
    val backStackEntry by
    navController
        .currentBackStackEntryAsState()

    val currentDestination =
        backStackEntry
            ?.destination

    NavigationRail(
        containerColor =
            MaterialTheme
                .colorScheme
                .surface
    ) {
        Spacer(
            Modifier.height(
                12.dp
            )
        )

        bottomNavItems
            .forEach { item ->
                val selected =
                    currentDestination
                        ?.hierarchy
                        ?.any {
                            it.route ==
                                    item.route
                        } ==
                            true

                NavigationRailItem(
                    selected =
                        selected,
                    onClick = {
                        navigateToBottomDestination(
                            navController =
                                navController,
                            route =
                                item.route
                        )
                    },
                    icon = {
                        Icon(
                            imageVector =
                                if (
                                    selected
                                ) {
                                    item.selectedIcon
                                } else {
                                    item.icon
                                },
                            contentDescription =
                                item.label,
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    },
                    label =
                        null,
                    alwaysShowLabel =
                        false
                )
            }
    }
}
