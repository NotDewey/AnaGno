package com.comicreader.app.ui.reader.pagecurl

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.os.SystemClock
import android.graphics.BitmapFactory
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import com.comicreader.app.ui.navigation.LocalOpeningPageTarget
import com.comicreader.app.ui.reader.PageNavigationRequest
import com.comicreader.app.ui.reader.ReaderPage
import com.comicreader.app.ui.reader.ReadingDirection
import com.comicreader.app.data.preferences.PageNavigation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import kotlin.math.min
import kotlin.math.roundToInt

/** Compose adapter around the TextureView-backed OpenGL page-curl surface. */
private const val PAGE_CURL_INPUT_TAG =
    "PageCurlInput"

/*
 * Avoid building the full page-identity diagnostic string during unrelated
 * Compose animations.
 */
private const val PAGE_CURL_INPUT_DIAGNOSTICS =
    false

private const val MAX_DECODED_PAGE_CACHE = 5
private const val PAGE_PRIORITY_WAIT_MS = 750L
private const val DECODE_DIAGNOSTIC_TAG = "AnagnoReaderDecode"

// Diagnostic logging is opt-in; reading normally does not log each decode.
private fun Context.readerDecodeDiagnostics(): Boolean {
    var current: Context = this
    while (true) {
        if (current is Activity) {
            return current.intent?.getBooleanExtra(
                "anagno_diagnostic_reader_decode", false
            ) == true
        }
        if (current !is ContextWrapper) return false
        val next = current.baseContext ?: return false
        if (next === current) return false
        current = next
    }
}

private fun diagnosticPageName(
    path: String?
): String =
    path?.substringAfterLast('/')
        ?: "null"

@Composable
fun OpenGlPageCurlReader(
    pages: List<ReaderPage>,
    startPage: Int,
    readingDirection: ReadingDirection,
    navigationRequest: PageNavigationRequest?,
    onNavigationConsumed: (Long) -> Unit,
    onPageChanged: (Int) -> Unit,
    onPageNeeded: (Int) -> Unit,
    onToggleControls: () -> Unit,
    pageNavigation: PageNavigation = PageNavigation.SWIPE
) {
    val openingTarget = LocalOpeningPageTarget.current
    val context = LocalContext.current
    val decodeDiagnostics = remember(context) { context.readerDecodeDiagnostics() }
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        val density = LocalDensity.current
        val requestedWidth = with(density) {
            maxWidth.toPx().roundToInt()
        }.coerceAtLeast(1)
        val requestedHeight = with(density) {
            maxHeight.toPx().roundToInt()
        }.coerceAtLeast(1)

        var displayedPage by rememberSaveable(pages.size) {
            mutableIntStateOf(
                startPage.coerceIn(0, pages.lastIndex)
            )
        }
        var lastHandledTurnGeneration by remember {
            mutableStateOf(0L)
        }

        // Owned by this reader composition, not shared across comics.
        val decodedBitmapCache = remember { DecodedPageCache() }

        var hasPresentedPage by remember {
            mutableStateOf(false)
        }

        val swipeLeftDelta = if (
            readingDirection == ReadingDirection.LEFT_TO_RIGHT
        ) {
            1
        } else {
            -1
        }
        val swipeRightDelta = -swipeLeftDelta

        val swipeLeftIndex = (displayedPage + swipeLeftDelta)
            .takeIf { it in pages.indices }
        val swipeRightIndex = (displayedPage + swipeRightDelta)
            .takeIf { it in pages.indices }

        val currentPage = pages.getOrNull(displayedPage)
        val swipeLeftPage = swipeLeftIndex?.let { index -> pages.getOrNull(index) }
        val swipeRightPage = swipeRightIndex?.let { index -> pages.getOrNull(index) }

        LaunchedEffect(displayedPage, swipeLeftIndex, swipeRightIndex) {
            onPageNeeded(displayedPage)
            swipeLeftIndex?.let(onPageNeeded)
            swipeRightIndex?.let(onPageNeeded)
        }

        LaunchedEffect(navigationRequest?.id) {
            val request = navigationRequest ?: return@LaunchedEffect
            displayedPage = request.page.coerceIn(0, pages.lastIndex)
            onPageChanged(displayedPage)
            onNavigationConsumed(request.id)
        }

        // One identity per physical page and exact decoding viewport, independent
        // of its temporary current/left/right role.
        val currentDecodeKey = pageDecodeKey(currentPage, displayedPage, requestedWidth, requestedHeight)
        // A page jump, source replacement, or viewport change immediately
        // discards the overlay rather than showing stale artwork.
        var zoomSession by remember(displayedPage, currentDecodeKey, requestedWidth, requestedHeight) {
            mutableStateOf<PageCurlZoomSession?>(null)
        }
        val leftDecodeKey = pageDecodeKey(swipeLeftPage, swipeLeftIndex, requestedWidth, requestedHeight)
        val rightDecodeKey = pageDecodeKey(swipeRightPage, swipeRightIndex, requestedWidth, requestedHeight)
        val activeDecodeKeys = listOfNotNull(currentDecodeKey, leftDecodeKey, rightDecodeKey).distinct()
        val protectedDecodeKeys by rememberUpdatedState(activeDecodeKeys.toSet())

        // Preserve the immediate same-page fallback during texture promotion.
        // In-flight decodes are keyed by the page, not by the slot that happens
        // to contain it. A normal page turn retains the two existing producers.
        val currentDecodedPage = decodedBitmapCache.peek(currentDecodeKey)
        val swipeLeftDecodedPage = decodedBitmapCache.peek(leftDecodeKey)
        val swipeRightDecodedPage = decodedBitmapCache.peek(rightDecodeKey)
        val currentPageBitmap = currentDecodedPage
        val swipeLeftPageBitmap = swipeLeftDecodedPage
        val swipeRightPageBitmap = swipeRightDecodedPage

        // Let the visible page get the first decode opportunity. Do not hold
        // every neighbor forever if the visible file is slow or damaged.
        val currentReady = currentPageBitmap != null
        if (decodeDiagnostics) {
            LaunchedEffect(displayedPage) {
                Log.i(DECODE_DIAGNOSTIC_TAG,
                    "event=visible_page page=$displayedPage cached=$currentReady")
            }
        }
        var priorityWindowExpired by remember(displayedPage, currentDecodeKey) { mutableStateOf(false) }
        LaunchedEffect(displayedPage, currentDecodeKey, currentReady) {
            if (!currentReady) {
                delay(PAGE_PRIORITY_WAIT_MS)
                priorityWindowExpired = true
            }
        }
        val latestOnPageNeeded by rememberUpdatedState(onPageNeeded)

        // A movable keyed group follows the page as it moves between slots.
        // Only a new page identity, viewport, or admission change restarts work.
        activeDecodeKeys.forEach { decodeKey ->
            key(decodeKey) {
                val mayDecode = decodeKey == currentDecodeKey || currentReady || priorityWindowExpired
                LaunchedEffect(decodeKey, mayDecode) {
                    if (!mayDecode) return@LaunchedEffect
                    val cached = decodedBitmapCache.peek(decodeKey)
                    if (cached != null) {
                        // File metadata is checked on IO, not on the UI thread.
                        val intact = withContext(Dispatchers.IO) {
                            readPageFileStamp(decodeKey.path) == cached.stamp
                        }
                        if (intact && !cached.bitmap.isRecycled) {
                            decodedBitmapCache.store(cached, protectedDecodeKeys)
                            if (decodeDiagnostics) {
                                Log.i(DECODE_DIAGNOSTIC_TAG,
                                    "event=cache_hit page=${decodeKey.pageIndex}")
                            }
                            return@LaunchedEffect
                        }
                        decodedBitmapCache.removeIfSame(cached)
                    }

                    var reloadRequested = false
                    repeat(14) { attempt ->
                        val startMs = if (decodeDiagnostics) SystemClock.elapsedRealtime() else 0L
                        val decoded = withContext(Dispatchers.IO) {
                            decodeVerifiedPage(decodeKey)
                        }
                        if (decoded != null) {
                            // Publish the cache entry BEFORE the renderer can see
                            // it, so rapid promotion never misses the cached page.
                            decodedBitmapCache.store(decoded, protectedDecodeKeys)
                            if (decodeDiagnostics) {
                                Log.i(DECODE_DIAGNOSTIC_TAG,
                                    "event=decoded page=${decodeKey.pageIndex} " +
                                        "ms=${SystemClock.elapsedRealtime() - startMs} " +
                                        "attempt=${attempt + 1} size=${decoded.bitmap.width}x${decoded.bitmap.height}")
                            }
                            return@LaunchedEffect
                        }
                        if (!reloadRequested) {
                            reloadRequested = true
                            latestOnPageNeeded(decodeKey.pageIndex)
                        }
                        delay(if (attempt < 4) 70L else 150L)
                    }
                    if (decodeDiagnostics) {
                        Log.i(DECODE_DIAGNOSTIC_TAG,
                            "event=decode_exhausted page=${decodeKey.pageIndex}")
                    }
                }
            }
        }

        LaunchedEffect(currentPageBitmap?.path) {
            if (currentPageBitmap != null) {
                hasPresentedPage = true
            }
        }

        AndroidView(
            factory = { context ->
                PageCurlSurfaceView(context)
            },
            update = { view ->
                view.setCallbacks(
                    onTurnCommitted = { targetToken, generation ->
                        if (
                            generation > lastHandledTurnGeneration &&
                            targetToken in pages.indices
                        ) {
                            lastHandledTurnGeneration = generation
                            displayedPage = targetToken
                            onPageChanged(targetToken)
                        }
                    },
                    onMiddleTap = onToggleControls,
                    onDoubleTap = { page, x, y ->
                        if (page.token == displayedPage &&
                            page.key == currentPage?.localPath &&
                            currentPage?.ref?.index == displayedPage &&
                            !page.bitmap.isRecycled
                        ) {
                            zoomSession = PageCurlZoomSession(page, Offset(x, y))
                            true
                        } else {
                            false
                        }
                    },
                    zoomInputBlocked = zoomSession != null,
                    tapPageNavigation = pageNavigation == PageNavigation.TAP_EDGES
                )

                /*
                 * Build the exact PageBitmap values first, then log that exact
                 * tuple immediately before PageCurlSurfaceView receives it.
                 *
                 * All identities must agree:
                 * - displayed/list index
                 * - ReaderPage.ref.index
                 * - decoded page index
                 * - localPath
                 */
                val outgoingCurrent =
                    currentPageBitmap
                        ?.takeIf { decoded ->
                            decoded.pageIndex ==
                                    displayedPage &&
                                    currentPage?.ref?.index ==
                                    displayedPage &&
                                    decoded.path ==
                                    currentPage?.localPath
                        }
                        ?.let { decoded ->
                            PageBitmap(
                                token =
                                    displayedPage,
                                key =
                                    decoded.path,
                                bitmap =
                                    decoded.bitmap
                            )
                        }

                val outgoingSwipeLeft =
                    swipeLeftPageBitmap
                        ?.takeIf { decoded ->
                            decoded.pageIndex ==
                                    swipeLeftIndex &&
                                    swipeLeftPage?.ref?.index ==
                                    swipeLeftIndex &&
                                    decoded.path ==
                                    swipeLeftPage?.localPath
                        }
                        ?.let { decoded ->
                            PageBitmap(
                                token =
                                    requireNotNull(
                                        swipeLeftIndex
                                    ),
                                key =
                                    decoded.path,
                                bitmap =
                                    decoded.bitmap
                            )
                        }

                val outgoingSwipeRight =
                    swipeRightPageBitmap
                        ?.takeIf { decoded ->
                            decoded.pageIndex ==
                                    swipeRightIndex &&
                                    swipeRightPage?.ref?.index ==
                                    swipeRightIndex &&
                                    decoded.path ==
                                    swipeRightPage?.localPath
                        }
                        ?.let { decoded ->
                            PageBitmap(
                                token =
                                    requireNotNull(
                                        swipeRightIndex
                                    ),
                                key =
                                    decoded.path,
                                bitmap =
                                    decoded.bitmap
                            )
                        }

                if (PAGE_CURL_INPUT_DIAGNOSTICS) {
                    Log.d(
                        PAGE_CURL_INPUT_TAG,
                        buildString {
                            append(
                                "compose current-construction "
                            )
                            append(
                                "displayedPage=$displayedPage "
                            )
                            append(
                                "currentRef=${currentPage?.ref?.index} "
                            )
                            append(
                                "currentPath=${diagnosticPageName(currentPage?.localPath)} "
                            )
                            append(
                                "decodedIndex=${currentDecodedPage?.pageIndex} "
                            )
                            append(
                                "decodedPath=${diagnosticPageName(currentDecodedPage?.path)} "
                            )
                            append(
                                "validatedIndex=${currentPageBitmap?.pageIndex} "
                            )
                            append(
                                "validatedPath=${diagnosticPageName(currentPageBitmap?.path)} "
                            )
                            append(
                                "outToken=${outgoingCurrent?.token} "
                            )
                            append(
                                "outKey=${diagnosticPageName(outgoingCurrent?.key)} "
                            )
                            append(
                                "leftIndex=$swipeLeftIndex "
                            )
                            append(
                                "leftRef=${swipeLeftPage?.ref?.index} "
                            )
                            append(
                                "leftPath=${diagnosticPageName(swipeLeftPage?.localPath)} "
                            )
                            append(
                                "leftDecodedIndex=${swipeLeftDecodedPage?.pageIndex} "
                            )
                            append(
                                "leftDecodedPath=${diagnosticPageName(swipeLeftDecodedPage?.path)} "
                            )
                            append(
                                "rightIndex=$swipeRightIndex "
                            )
                            append(
                                "rightRef=${swipeRightPage?.ref?.index} "
                            )
                            append(
                                "rightPath=${diagnosticPageName(swipeRightPage?.localPath)} "
                            )
                            append(
                                "rightDecodedIndex=${swipeRightDecodedPage?.pageIndex} "
                            )
                            append(
                                "rightDecodedPath=${diagnosticPageName(swipeRightDecodedPage?.path)} "
                            )
                            append(
                                "pagesSize=${pages.size} "
                            )
                            append(
                                "pagesIdentity=${System.identityHashCode(pages)}"
                            )
                        }
                    )
                }
                view.setPages(
                    currentToken =
                        displayedPage,
                    current =
                        outgoingCurrent,
                    swipeLeftToken =
                        swipeLeftIndex,
                    swipeLeft =
                        outgoingSwipeLeft,
                    swipeRightToken =
                        swipeRightIndex,
                    swipeRight =
                        outgoingSwipeRight
                )
                if (openingTarget != null && openingTarget.handoff.reason == null &&
                    outgoingCurrent != null && outgoingCurrent.token == openingTarget.index
                ) {
                    view.watchOpeningFrame(outgoingCurrent.token, outgoingCurrent.key) {
                        openingTarget.handoff.complete("gl_texture_updated")
                    }
                } else {
                    view.clearOpeningFrameWatch()
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        zoomSession?.let { session ->
            PageCurlZoomOverlay(
                session = session,
                viewportWidth = requestedWidth,
                viewportHeight = requestedHeight,
                onSourceMissing = { latestOnPageNeeded(session.page.token) },
                onDismiss = { zoomSession = null }
            )
        }

        if (
            currentPageBitmap == null &&
            !hasPresentedPage
        ) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator()
            }
        }
    }
}

private data class PageDecodeKey(
    val path: String,
    val pageIndex: Int,
    val requestedWidth: Int,
    val requestedHeight: Int
)

private data class PageFileStamp(val length: Long, val modifiedMillis: Long)

private data class DecodedPageBitmap(
    val key: PageDecodeKey,
    val stamp: PageFileStamp,
    val bitmap: Bitmap
) {
    val pageIndex: Int get() = key.pageIndex
    val path: String get() = key.path
}

private fun pageDecodeKey(
    page: ReaderPage?,
    index: Int?,
    width: Int,
    height: Int
): PageDecodeKey? {
    val candidate = page ?: return null
    val expected = index ?: return null
    if (candidate.ref.index != expected) return null
    val path = candidate.localPath ?: return null
    return PageDecodeKey(path, expected, width, height)
}

// All cache bookkeeping stays on the main thread. The state map exposes only
// completed bitmaps to Compose; the non-observable list tracks real recency.
private class DecodedPageCache {
    private val entries = mutableStateMapOf<PageDecodeKey, DecodedPageBitmap>()
    private val recent = LinkedHashSet<PageDecodeKey>()

    fun peek(key: PageDecodeKey?): DecodedPageBitmap? =
        key?.let { entries[it] }?.takeUnless { it.bitmap.isRecycled }

    fun store(decoded: DecodedPageBitmap, protectedKeys: Set<PageDecodeKey>) {
        if (decoded.bitmap.isRecycled) return
        entries[decoded.key] = decoded
        recent.remove(decoded.key)
        recent.add(decoded.key)
        while (entries.size > MAX_DECODED_PAGE_CACHE) {
            val victim = recent.firstOrNull { it !in protectedKeys } ?: break
            recent.remove(victim)
            entries.remove(victim)
            // Do not recycle: GL may still own this same Bitmap instance.
        }
    }

    fun removeIfSame(decoded: DecodedPageBitmap) {
        if (entries[decoded.key] === decoded) {
            entries.remove(decoded.key)
            recent.remove(decoded.key)
        }
    }
}

// Executed only on Dispatchers.IO. Do not reuse a cache entry if the source
// file disappeared or its last modified time/length changed.
private fun readPageFileStamp(path: String): PageFileStamp? = try {
    val file = File(path)
    val length = file.length()
    if (!file.isFile || length <= 0L) null
    else PageFileStamp(length, file.lastModified())
} catch (_: SecurityException) {
    null
}

private fun decodeVerifiedPage(key: PageDecodeKey): DecodedPageBitmap? {
    val before = readPageFileStamp(key.path) ?: return null
    val bitmap = decodeSampledBitmapSafely(
        path = key.path,
        requestedWidth = key.requestedWidth,
        requestedHeight = key.requestedHeight
    ) ?: return null
    val after = readPageFileStamp(key.path)
    if (before != after) {
        // This new bitmap was never published to Compose or GL.
        bitmap.recycle()
        return null
    }
    return DecodedPageBitmap(key, before, bitmap)
}

private fun decodeSampledBitmapSafely(
    path: String,
    requestedWidth: Int,
    requestedHeight: Int
): Bitmap? {
    val file = File(path)

    if (!file.isFile) {
        return null
    }

    return try {
        val bounds =
            BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }

        /*
         * Streams avoid the noisy ENOENT logging produced by decodeFile when
         * a cache file disappears during the call.
         */
        FileInputStream(file).use { stream ->
            BitmapFactory.decodeStream(
                stream,
                null,
                bounds
            )
        }

        if (
            bounds.outWidth <= 0 ||
            bounds.outHeight <= 0
        ) {
            return null
        }

        var sampleSize = 1

        while (
            bounds.outWidth /
            (sampleSize * 2) >=
            requestedWidth &&
            bounds.outHeight /
            (sampleSize * 2) >=
            requestedHeight
        ) {
            sampleSize *= 2
        }

        val options =
            BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig =
                    Bitmap.Config.ARGB_8888
            }

        /*
         * Reopen because the bounds pass consumed the first stream. If the
         * cache file vanishes here, the exception becomes a retryable miss.
         */
        val sampled =
            FileInputStream(file).use { stream ->
                BitmapFactory.decodeStream(
                    stream,
                    null,
                    options
                )
            }
                ?: return null

        /*
         * inSampleSize works in powers of two and can still return a bitmap
         * substantially larger than the actual on-screen page. Uploading that
         * excess size costs memory bandwidth, texture memory and GL time.
         *
         * Scale once on the IO dispatcher to the exact bounding box used by
         * the reader. The aspect ratio is preserved.
         */
        val scale =
            min(
                requestedWidth.toFloat() /
                        sampled.width
                            .coerceAtLeast(1),
                requestedHeight.toFloat() /
                        sampled.height
                            .coerceAtLeast(1)
            )
                .coerceAtMost(1f)

        if (scale >= 0.97f) {
            sampled
        } else {
            val scaledWidth =
                (
                        sampled.width *
                                scale
                        )
                    .roundToInt()
                    .coerceAtLeast(1)
            val scaledHeight =
                (
                        sampled.height *
                                scale
                        )
                    .roundToInt()
                    .coerceAtLeast(1)

            Bitmap.createScaledBitmap(
                sampled,
                scaledWidth,
                scaledHeight,
                true
            ).also {
                if (
                    it !== sampled &&
                    !sampled.isRecycled
                ) {
                    sampled.recycle()
                }
            }
        }
    } catch (_: FileNotFoundException) {
        null
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    } catch (_: RuntimeException) {
        /*
         * Also handles a partially replaced/truncated image while Skia is
         * decoding. The ViewModel regenerates it and the caller retries.
         */
        null
    }
}