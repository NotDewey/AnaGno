package com.comicreader.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties

/**
 * The Library sort panel's satin glass, anchoring and fade, shared by
 * compact menus. Call from the same Box as the trigger. The actual popup
 * remains focusable, dismisses on outside taps/back and has no scrim.
 */
@Composable
internal fun GlassMenuPopup(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    menuWidth: Dp = 220.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    if (!expanded) return

    val shape = RoundedCornerShape(20.dp)
    val density = LocalDensity.current
    val gapPx = with(density) { 4.dp.roundToPx() }
    val shadowPad = 8.dp
    val shadowPadPx = with(density) { shadowPad.roundToPx() }
    val positioner = remember(gapPx, shadowPadPx) {
        GlassMenuPositionProvider(gapPx, shadowPadPx)
    }
    val maxMenuHeight = (LocalConfiguration.current.screenHeightDp.dp - 32.dp)
        .coerceAtLeast(120.dp)

    Popup(
        popupPositionProvider = positioner,
        onDismissRequest = onDismissRequest,
        properties = PopupProperties(focusable = true)
    ) {
        val appear = remember { Animatable(0f) }
        LaunchedEffect(Unit) {
            appear.animateTo(1f, tween(140, easing = FastOutSlowInEasing))
        }

        Box(Modifier.padding(shadowPad)) {
            Box(
                Modifier.width(menuWidth)
                    .heightIn(max = maxMenuHeight)
                    .graphicsLayer { alpha = appear.value }
            ) {
                GlassActionSurface(
                    modifier = Modifier.matchParentSize(),
                    shape = shape,
                    elevation = 8.dp,
                    dockBody = true
                )
                Column(
                    Modifier.fillMaxWidth()
                        .clip(shape)
                        .verticalScroll(rememberScrollState())
                        .padding(6.dp),
                    content = content
                )
            }
        }
    }
}

/**
 * Align the visible menu edge with the trigger. Prefer immediately underneath,
 * then above on compact screens; always keep the popup inside the window.
 * Padding around the content provides room for its shadow.
 */
private class GlassMenuPositionProvider(
    private val gap: Int,
    private val shadowPad: Int
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize
    ): IntOffset {
        val desiredX = if (layoutDirection == LayoutDirection.Ltr) {
            anchorBounds.right - popupContentSize.width + shadowPad
        } else {
            anchorBounds.left - shadowPad
        }
        val below = anchorBounds.bottom + gap - shadowPad
        val above = anchorBounds.top - gap - popupContentSize.height + shadowPad
        val maxY = (windowSize.height - popupContentSize.height).coerceAtLeast(0)
        val desiredY = when {
            below in 0..maxY -> below
            above in 0..maxY -> above
            windowSize.height - anchorBounds.bottom >= anchorBounds.top -> below
            else -> above
        }
        return IntOffset(
            desiredX.coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)),
            desiredY.coerceIn(0, maxY)
        )
    }
}
