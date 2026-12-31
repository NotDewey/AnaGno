package com.comicreader.app.ui.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.media.ExifInterface
import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt

private const val DETAIL_TAG = "AnaGnoZoomDetail"
private const val DETAIL_MIN_ZOOM = 1.02f
private const val DETAIL_SETTLE_MS = 100L
private const val DETAIL_OVERSCAN = 0.15f
private const val DETAIL_MAX_ATTEMPTS = 5
private const val DETAIL_RETRY_MS = 250L

// Bound the output allocation to about 24 MB (ARGB_8888) per detail region.
// Do not put these bitmaps in the normal page cache or preload adjacent pages.
private const val DETAIL_MAX_PIXELS = 6_000_000L
private val detailDecodeMutex = Mutex()

private data class ZoomTransform(val scale: Float, val pan: Offset)

private data class SourceSize(val width: Int, val height: Int)

private data class PagePlacement(
    val left: Float,
    val top: Float,
    val pixelsPerSourcePixel: Float
)

private data class DetailRequest(
    val visible: Rect,
    val region: Rect,
    val sample: Int
)

private data class DetailTile(
    val image: ImageBitmap,
    val source: SourceSize,
    val region: Rect,
    val sample: Int
)

/**
 * Optional sharp detail drawn over the existing, screen-sized Coil page.
 * Decode only the portion of the original image relevant to the viewport.
 * The existing page and gesture transform stay active while detail loads.
 */
@Composable
internal fun AdaptiveZoomDetail(
    pageIndex: Int,
    loadedPath: String,
    viewportWidth: Int,
    viewportHeight: Int,
    zoomScale: () -> Float,
    panOffset: () -> Offset,
    modifier: Modifier = Modifier,
    onSourceMissing: () -> Unit = {}
) {
    val currentScale by rememberUpdatedState(zoomScale)
    val currentPan by rememberUpdatedState(panOffset)
    val currentOnSourceMissing by rememberUpdatedState(onSourceMissing)
    var detail by remember(pageIndex, loadedPath, viewportWidth, viewportHeight) {
        mutableStateOf<DetailTile?>(null)
    }

    LaunchedEffect(pageIndex, loadedPath, viewportWidth, viewportHeight) {
        if (viewportWidth <= 0 || viewportHeight <= 0) return@LaunchedEffect

        // Metadata is read only on the first actual zoom, not at normal scale.
        var source: SourceSize? = null
        snapshotFlow { ZoomTransform(currentScale(), currentPan()) }
            .collectLatest { transform ->
                if (transform.scale <= DETAIL_MIN_ZOOM) {
                    detail = null
                    return@collectLatest
                }

                // A rapidly changing pinch/pan stays on the fast base layer.
                // collectLatest cancels obsolete retry/decode work on movement.
                delay(DETAIL_SETTLE_MS)
                repeat(DETAIL_MAX_ATTEMPTS) { attempt ->
                    val dimensions = source ?: withContext(Dispatchers.IO) {
                        readSourceSize(loadedPath)
                    }?.also { source = it }

                    if (dimensions != null) {
                        val request = detailRequest(
                            dimensions, viewportWidth, viewportHeight, transform
                        ) ?: return@collectLatest
                        val previous = detail
                        if (previous != null &&
                            previous.sample <= request.sample &&
                            previous.region.contains(request.visible)
                        ) {
                            return@collectLatest
                        }

                        val next = withContext(Dispatchers.IO) {
                            detailDecodeMutex.withLock {
                                decodeDetail(loadedPath, dimensions, request)
                            }
                        }
                        if (next != null) {
                            detail = next
                            Log.d(
                                DETAIL_TAG,
                                "page=$pageIndex source=${dimensions.width}x${dimensions.height} " +
                                    "region=${next.region.width()}x${next.region.height()} " +
                                    "decoded=${next.image.width}x${next.image.height} " +
                                    "sample=${next.sample} zoom=${transform.scale} attempt=${attempt + 1}"
                            )
                            return@collectLatest
                        }
                    }

                    // A page bitmap can remain in memory even after its original
                    // extraction was evicted. Ask the reader to restore only a
                    // missing file, using its existing integrity-checked loader.
                    // Keep the base image (and any valid detail) visible.
                    source = null
                    val missing = withContext(Dispatchers.IO) {
                        !File(loadedPath).isFile
                    }
                    if (missing && attempt < DETAIL_MAX_ATTEMPTS - 1) {
                        currentOnSourceMissing()
                    }
                    Log.d(
                        DETAIL_TAG,
                        "page=$pageIndex detail_retry attempt=${attempt + 1} missing=$missing " +
                            "stage=${if (dimensions == null) "metadata" else "region"}"
                    )
                    if (attempt < DETAIL_MAX_ATTEMPTS - 1) {
                        delay(DETAIL_RETRY_MS * (1L shl attempt))
                    }
                }
                // Do not blacklist a page: another settled transform can retry.
            }
    }

    val tile = detail ?: return
    Canvas(modifier = modifier) {
        val transform = ZoomTransform(currentScale(), currentPan())
        if (transform.scale <= DETAIL_MIN_ZOOM) return@Canvas

        // Identical centered ContentScale.Fit + centered graphicsLayer zoom
        // and translation used by the base reader. Panning never moves the
        // detail independently of the page, even before a new decode finishes.
        val placement = pagePlacement(tile.source, size.width, size.height, transform)
        val s = placement.pixelsPerSourcePixel
        val left = (placement.left + tile.region.left * s).roundToInt()
        val top = (placement.top + tile.region.top * s).roundToInt()
        val right = (placement.left + tile.region.right * s).roundToInt()
        val bottom = (placement.top + tile.region.bottom * s).roundToInt()
        if (right > left && bottom > top) {
            drawImage(
                image = tile.image,
                dstOffset = IntOffset(left, top),
                dstSize = IntSize(right - left, bottom - top),
                filterQuality = FilterQuality.High
            )
        }
    }
}

private fun pagePlacement(
    source: SourceSize,
    viewportWidth: Float,
    viewportHeight: Float,
    transform: ZoomTransform
): PagePlacement {
    val fit = min(viewportWidth / source.width, viewportHeight / source.height)
    val s = fit * transform.scale
    return PagePlacement(
        left = (viewportWidth - source.width * s) / 2f + transform.pan.x,
        top = (viewportHeight - source.height * s) / 2f + transform.pan.y,
        pixelsPerSourcePixel = s
    )
}

private fun detailRequest(
    source: SourceSize,
    width: Int,
    height: Int,
    transform: ZoomTransform
): DetailRequest? {
    val placement = pagePlacement(source, width.toFloat(), height.toFloat(), transform)
    val s = placement.pixelsPerSourcePixel
    if (!s.isFinite() || s <= 0f) return null

    // Convert viewport coordinates into original image pixels. Include some
    // overscan so small pans can reuse the decoded bitmap.
    fun sourceRect(padX: Float, padY: Float): Rect {
        return Rect(
            floor((-padX - placement.left) / s).toInt().coerceIn(0, source.width),
            floor((-padY - placement.top) / s).toInt().coerceIn(0, source.height),
            ceil((width + padX - placement.left) / s).toInt().coerceIn(0, source.width),
            ceil((height + padY - placement.top) / s).toInt().coerceIn(0, source.height)
        )
    }

    val visible = sourceRect(0f, 0f)
    if (visible.isEmpty) return null
    var region = sourceRect(width * DETAIL_OVERSCAN, height * DETAIL_OVERSCAN)

    // Decode at the closest suitable power-of-two sample. Never upscale a
    // source bitmap artificially; use native pixels at high zoom (sample=1).
    var sample = 1
    while (sample < 1024 && s * (sample * 2) <= 1f) {
        sample *= 2
    }
    fun decodedPixels(atSample: Int): Long =
        ((region.width().toLong() + atSample - 1) / atSample) *
            ((region.height().toLong() + atSample - 1) / atSample)

    // Drop optional overscan before sacrificing the visible region's quality.
    if (decodedPixels(sample) > DETAIL_MAX_PIXELS) {
        region = visible
    }

    // Exceptional very large regions/devices may require a coarser sample to
    // keep memory bounded, rather than decoding a massive full-page bitmap.
    while (decodedPixels(sample) > DETAIL_MAX_PIXELS) {
        sample *= 2
    }

    return DetailRequest(visible, region, sample)
}

private fun readSourceSize(path: String): SourceSize? {
    return try {
        // RegionDecoder works in raw source coordinates, whereas Coil can
        // apply EXIF rotation/mirroring. Keep the base layer for these rare
        // pages rather than overlaying mismatched artwork.
        val orientation = try {
            ExifInterface(path).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        } catch (_: IOException) {
            ExifInterface.ORIENTATION_UNDEFINED
        }
        if (orientation != ExifInterface.ORIENTATION_NORMAL &&
            orientation != ExifInterface.ORIENTATION_UNDEFINED
        ) {
            return null
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth > 0 && bounds.outHeight > 0) {
            SourceSize(bounds.outWidth, bounds.outHeight)
        } else {
            null
        }
    } catch (_: IOException) {
        null
    } catch (_: RuntimeException) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }
}

@Suppress("DEPRECATION")
private fun decodeDetail(
    path: String,
    source: SourceSize,
    request: DetailRequest
): DetailTile? {
    return try {
        // The legacy overload is supported down to the app's minSdk 26.
        val decoder = BitmapRegionDecoder.newInstance(path, false) ?: return null
        try {
            if (decoder.width != source.width || decoder.height != source.height) {
                return null
            }
            val bitmap = decoder.decodeRegion(
                request.region,
                BitmapFactory.Options().apply {
                    inSampleSize = request.sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
            ) ?: return null
            DetailTile(bitmap.asImageBitmap(), source, Rect(request.region), request.sample)
        } finally {
            decoder.recycle()
        }
    } catch (_: IOException) {
        null
    } catch (_: RuntimeException) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }
}
