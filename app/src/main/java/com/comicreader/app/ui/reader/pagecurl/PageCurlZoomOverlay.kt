package com.comicreader.app.ui.reader.pagecurl

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.comicreader.app.ui.reader.AdaptiveZoomDetail
import kotlin.math.min
import kotlin.math.roundToInt

private const val CURL_ZOOM_SCALE = 1.75f
private const val CURL_ZOOM_ANIMATION_MS = 240

internal data class PageCurlZoomSession(val page: PageBitmap, val focus: Offset)

private data class CurlZoomTransform(val scale: Float, val pan: Offset)

private fun clampPagePan(
    pan: Offset,
    scale: Float,
    pageWidth: Float,
    pageHeight: Float,
    viewportWidth: Float,
    viewportHeight: Float
): Offset {
    // Clamp to actual artwork bounds, not the surrounding letterbox.
    val maxX = ((pageWidth * scale - viewportWidth) / 2f).coerceAtLeast(0f)
    val maxY = ((pageHeight * scale - viewportHeight) / 2f).coerceAtLeast(0f)
    return Offset(pan.x.coerceIn(-maxX, maxX), pan.y.coerceIn(-maxY, maxY))
}

/**
 * While zoomed, draw the current flat-page bitmap over the existing
 * TextureView and reuse the normal reader's original-image detail decoder.
 * The underlying page-curl surface, textures, and committed page stay alive.
 * No extra page bitmap or texture is allocated for the zoom animation.
 */
@Composable
internal fun PageCurlZoomOverlay(
    session: PageCurlZoomSession,
    viewportWidth: Int,
    viewportHeight: Int,
    onSourceMissing: () -> Unit,
    onDismiss: () -> Unit
) {
    val page = session.page
    val image = remember(page.bitmap) { page.bitmap.asImageBitmap() }
    val dismiss by rememberUpdatedState(onDismiss)
    val width = viewportWidth.coerceAtLeast(1).toFloat()
    val height = viewportHeight.coerceAtLeast(1).toFloat()
    val fit = min(width / image.width, height / image.height)
    val pageWidth = image.width * fit
    val pageHeight = image.height * fit
    val center = Offset(width / 2f, height / 2f)

    var transform by remember(session) { mutableStateOf(CurlZoomTransform(1f, Offset.Zero)) }
    var zoomIn by remember(session) { mutableStateOf(true) }
    var focus by remember(session) { mutableStateOf(session.focus) }
    var animating by remember(session) { mutableStateOf(true) }

    LaunchedEffect(session, zoomIn) {
        animating = true
        val animateIn = zoomIn
        val start = transform
        val targetScale = if (animateIn) CURL_ZOOM_SCALE else 1f
        val targetPan = if (animateIn) {
            clampPagePan(
                (center - focus) * targetScale,
                targetScale, pageWidth, pageHeight, width, height
            )
        } else Offset.Zero
        animate(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = tween(CURL_ZOOM_ANIMATION_MS, easing = FastOutSlowInEasing)
        ) { progress, _ ->
            val nextScale = start.scale + (targetScale - start.scale) * progress
            transform = CurlZoomTransform(
                nextScale,
                clampPagePan(
                    start.pan + (targetPan - start.pan) * progress,
                    nextScale, pageWidth, pageHeight, width, height
                )
            )
        }
        transform = CurlZoomTransform(targetScale, targetPan)
        animating = false
        if (!animateIn && !zoomIn) dismiss()
    }

    Box(
        Modifier.fillMaxSize()
            .background(Color.Black)
            .clipToBounds()
            .pointerInput(session) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var accumulatedPan = Offset.Zero
                    var dragging = false
                    var multiTouch = false
                    var pointersRemainDown: Boolean
                    do {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.count { it.pressed }
                        if (pressed >= 2) multiTouch = true
                        if (multiTouch) {
                            // The overlay exists only after double tap. Enlarge
                            // with an outward pinch; never shrink or turn pages.
                            if (pressed >= 2 && !animating && zoomIn) {
                                val old = transform
                                val nextScale = (old.scale * event.calculateZoom().coerceAtLeast(1f))
                                    .coerceIn(old.scale, 5f)
                                val centroid = event.calculateCentroid(useCurrent = false)
                                val anchorShift = if (centroid.x.isFinite() && centroid.y.isFinite()) {
                                    (centroid - center - old.pan) * (1f - nextScale / old.scale)
                                } else Offset.Zero
                                transform = CurlZoomTransform(
                                    nextScale,
                                    clampPagePan(
                                        old.pan + event.calculatePan() + anchorShift,
                                        nextScale, pageWidth, pageHeight, width, height
                                    )
                                )
                            }
                            event.changes.forEach { it.consume() }
                        } else if (pressed == 1) {
                            val delta = event.calculatePan()
                            accumulatedPan += delta
                            if (accumulatedPan.getDistance() > viewConfiguration.touchSlop) {
                                dragging = true
                            }
                            if (dragging) {
                                event.changes.forEach { it.consume() }
                                if (!animating && zoomIn) {
                                    transform = transform.copy(
                                        pan = clampPagePan(
                                            transform.pan + delta,
                                            transform.scale, pageWidth, pageHeight, width, height
                                        )
                                    )
                                }
                            }
                        }
                        pointersRemainDown = event.changes.any { it.pressed }
                    } while (pointersRemainDown)
                }
            }
            .pointerInput(session) {
                detectTapGestures(
                    onDoubleTap = { tap ->
                        if (!zoomIn) focus = tap
                        animating = true
                        zoomIn = !zoomIn
                    },
                    onTap = { /* No page turns or controls while zoomed. */ }
                )
            }
    ) {
        Canvas(Modifier.matchParentSize()) {
            val current = transform
            val drawWidth = pageWidth * current.scale
            val drawHeight = pageHeight * current.scale
            val left = (size.width - drawWidth) / 2f + current.pan.x
            val top = (size.height - drawHeight) / 2f + current.pan.y
            val x = left.roundToInt()
            val y = top.roundToInt()
            drawImage(
                image = image,
                dstOffset = IntOffset(x, y),
                dstSize = IntSize(
                    ((left + drawWidth).roundToInt() - x).coerceAtLeast(1),
                    ((top + drawHeight).roundToInt() - y).coerceAtLeast(1)
                ),
                filterQuality = FilterQuality.High
            )
        }
        AdaptiveZoomDetail(
            pageIndex = page.token,
            loadedPath = page.key,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            zoomScale = { transform.scale },
            panOffset = { transform.pan },
            modifier = Modifier.matchParentSize(),
            onSourceMissing = onSourceMissing
        )
    }
}
