package com.comicreader.app.ui.navigation

import android.view.View
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import coil.compose.AsyncImage
import coil.memory.MemoryCache
import coil.request.ImageRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filterNotNull
import com.comicreader.app.domain.model.Comic
import com.comicreader.app.data.comic.ComicPageRef
import com.comicreader.app.data.repository.ReaderOpeningPriority

// Diagnostics are opt-in; only one request can own a session at a time.
// Elapsed time starts at the accepted click, not physical touch-down.
internal class OpeningSession(val comicId: Long, val mode: String, private val serial: Long) {
    private val acceptedAt = SystemClock.elapsedRealtime()
    fun mark(event: String, detail: String = "") {
        Log.i("AnagnoOpenDiag", "version=3.15 mode=$mode session=$serial comic=$comicId event=$event elapsed_ms=${SystemClock.elapsedRealtime() - acceptedAt} $detail")
    }
}
internal object OpeningDiagnostics {
    private var serial = 0L
    private var current: OpeningSession? = null
    fun begin(comicId: Long, mode: String?): OpeningSession? {
        current = mode?.let { OpeningSession(comicId, it, ++serial) }
        return current
    }
    // A VM consumes a session once, so an old or restored VM cannot claim it.
    fun take(comicId: Long): OpeningSession? {
        val session = current?.takeIf { it.comicId == comicId }
        if (session != null) current = null
        return session
    }
    fun cancel(session: OpeningSession?) {
        if (current === session) current = null
    }
}
// Only the selected comic's page references; no bitmap, file extraction, or
// persistent cache. All handoff bookkeeping is confined to the main thread.
internal class OpeningRefPreparation(
    val comic: Comic,
    val result: Deferred<List<ComicPageRef>?>
)

internal object OpeningReadAhead {
    private var pending: OpeningRefPreparation? = null

    fun clear() {
        val stale = pending
        pending = null
        stale?.result?.cancel()
    }

    fun publish(preparation: OpeningRefPreparation) {
        clear()
        pending = preparation
    }

    fun discardIfPending(preparation: OpeningRefPreparation) {
        if (pending === preparation) clear()
    }

    fun take(comicId: Long): OpeningRefPreparation? {
        val preparation = pending ?: return null
        pending = null
        if (preparation.comic.id != comicId || preparation.result.isCancelled) {
            preparation.result.cancel()
            return null
        }
        return preparation
    }
}

// One continuous 800 ms clock for position, scale and fade. The visual
// windows overlap to avoid a zero-velocity stop/restart at the center.
// Baseline (diagnostic only) uses the exact V3.13 three-step trajectory.
private const val FLOW_DURATION_MS = 800
private const val FLOW_NAVIGATE_AT = .31f
private const val COLD_OPEN_WINDOW_MS = 8_000L
private const val FLOW_CENTER_END = .60f
private const val FLOW_FADE_START = FLOW_CENTER_END
private const val HANDOFF_FADE_MS = 320
private const val HANDOFF_TIMEOUT_MS = 10_000L

// One gate per accepted open. Only the matching reader destination receives it.
// All completion calls are on the main thread, never from a GL worker.
internal class OpeningHandoff(private val session: OpeningSession?) {
    var reason by mutableStateOf<String?>(null)
        private set
    fun complete(reason: String) {
        if (this.reason != null) return
        this.reason = reason
        session?.mark("reader_surface_ready", "source=$reason")
    }
}

internal data class OpeningPageTarget(val handoff: OpeningHandoff, val index: Int)
internal val LocalReaderOpeningHandoff = compositionLocalOf<OpeningHandoff?> { null }
internal val LocalOpeningPageTarget = compositionLocalOf<OpeningPageTarget?> { null }

private fun easedWindow(progress: Float, start: Float, end: Float): Float {
    val t = ((progress - start) / (end - start)).coerceIn(0f, 1f)
    // Continuous first derivative at both ends, no abrupt velocity change.
    return t * t * (3f - 2f * t)
}

// The timeline belongs to the request/controller, not the Dialog composition.
internal class OpeningMotion(
    val continuous: Boolean,
    session: OpeningSession?,
    val navigateAt: Float = FLOW_NAVIGATE_AT
) {
    val progress = Animatable(0f)
    val fade = Animatable(0f)
    val handoff = OpeningHandoff(session)
    val origin = mutableStateOf<Pair<Float, Float>?>(null)
    var job: Job? = null
}

internal data class ComicOpeningRequest(
    val comic: Comic,
    val bounds: Rect?,
    val navigate: () -> Unit,
    val placeholderKey: MemoryCache.Key?,
    val session: OpeningSession?,
    val motion: OpeningMotion?
)
internal class ComicOpeningController(
    private val diagnosticMode: String?,
    private val animationScope: CoroutineScope,
    private val loadRefs: suspend (Comic) -> List<ComicPageRef>,
    private val onDismissAfterNavigation: (Long) -> Unit = {},
    private val onAccepted: () -> Unit = {}
) {
    // Both A/B arms use the V3.13 early page-reference preparation and
    // immediate haptic. Compare only the motion; normal launches use the flow.
    val optimized = true
    private val continuousMotion = diagnosticMode != "baseline"
    private val prepareRefs = true
    private var readAhead: OpeningRefPreparation? = null
    private var indexPauseToken: Long? = null
    private var hasAcceptedOpen = false

    private fun releaseForegroundPriority() {
        indexPauseToken?.let(ReaderOpeningPriority::endOpening)
        indexPauseToken = null
    }
    // Navigation can use the preceding haptic instead of dispatching a second one.
    val acceptedHaptic: Boolean get() = optimized && request != null
    fun markNavigationHaptic() { request?.session?.mark("haptic_dispatched") }
    var request by mutableStateOf<ComicOpeningRequest?>(null)
        private set
    var lastComic by mutableStateOf<Comic?>(null)
        private set
    fun start(comic: Comic, bounds: Rect?, placeholderKey: MemoryCache.Key?, navigate: () -> Unit) {
        if (request != null) return
        val session = OpeningDiagnostics.begin(comic.id, diagnosticMode)
        val firstColdOpen = !hasAcceptedOpen &&
            SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime() < COLD_OPEN_WINDOW_MS
        hasAcceptedOpen = true
        // Page reference I/O still starts immediately. Only first reader
        // composition is delayed until the moving cover reaches its center.
        val navigateAt = if (firstColdOpen) FLOW_CENTER_END else FLOW_NAVIGATE_AT
        indexPauseToken = ReaderOpeningPriority.beginOpening()
        session?.mark("accepted", "placeholder_key=${optimized && placeholderKey != null} bounds=${bounds != null} cold=$firstColdOpen navigate_at=$navigateAt")
        lastComic = comic
        request = ComicOpeningRequest(comic, bounds, navigate,
            if (optimized) placeholderKey else null, session,
            if (optimized) OpeningMotion(continuousMotion, session, navigateAt) else null)
        if (optimized) {
            onAccepted()
            session?.mark("haptic_dispatched")
        }
        OpeningReadAhead.clear()
        if (prepareRefs) {
            // Start only on an accepted open, never on scroll or composition.
            // A repository failure is optional here: the reader keeps its
            // original loading/error path. Cancellation remains cancellation.
            val result = animationScope.async(Dispatchers.IO) {
                session?.mark("page_refs_prefetch_start")
                try {
                    val refs = loadRefs(comic)
                    session?.mark("page_refs_prefetch_ready", "count=${refs.size}")
                    refs
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    session?.mark("page_refs_prefetch_error")
                    null
                }
            }
            readAhead = OpeningRefPreparation(comic, result)
        }
    }
    // Keep the original three-positional-argument call sites source-compatible.
    fun start(comic: Comic, bounds: Rect?, navigate: () -> Unit) =
        start(comic, bounds, null, navigate)
    private var navigated: ComicOpeningRequest? = null
    fun prepare(active: ComicOpeningRequest) {
        if (request !== active || navigated === active) return
        navigated = active
        // Publish only once navigation is requested. If the destination never
        // claims the result, expire it; never cancel a result already claimed.
        readAhead?.let { preparation ->
            OpeningReadAhead.publish(preparation)
            animationScope.launch {
                delay(10_000)
                OpeningReadAhead.discardIfPending(preparation)
            }
        }
        active.session?.mark("navigate")
        active.navigate()
    }
    // Called by the Dialog's layout callback. All accesses are on the UI thread.
    // Retain the job even if it completes; a second callback must never start it.
    fun startMotion(active: ComicOpeningRequest) {
        val motion = active.motion ?: return
        if (request !== active || motion.origin.value == null || motion.job != null) return
        val job = animationScope.launch(start = CoroutineStart.LAZY) {
            active.session?.mark("animation_start")
            if (motion.continuous) {
                coroutineScope {
                    // Keep the V3.14 center/lift clock moving independently of readiness.
                    // If the first page is late, hold the SAME lifted cover at full
                    // opacity; do not reveal the underlying loading screens.
                    val fadeJob = launch {
                        snapshotFlow { motion.progress.value }.first { it >= FLOW_FADE_START }
                        val ready = withTimeoutOrNull(HANDOFF_TIMEOUT_MS) {
                            snapshotFlow { motion.handoff.reason }.filterNotNull().first()
                        }
                        active.session?.mark(
                            if (ready == null) "handoff_timeout" else "handoff_fade_start"
                        )
                        motion.fade.animateTo(
                            1f, tween(HANDOFF_FADE_MS, easing = { easedWindow(it, 0f, 1f) })
                        )
                    }
                    var centerReported = false
                    motion.progress.animateTo(
                        1f, tween(FLOW_DURATION_MS, easing = LinearEasing)
                    ) {
                        val t = motion.progress.value
                        if (t >= motion.navigateAt && navigated !== active) prepare(active)
                        if (!centerReported && t >= FLOW_CENTER_END) {
                            centerReported = true
                            active.session?.mark("center_complete")
                        }
                    }
                    fadeJob.join()
                }
            } else {
                motion.progress.animateTo(1f, tween(480, easing = FastOutSlowInEasing))
                active.session?.mark("center_complete")
                prepare(active)
                motion.progress.animateTo(2f, tween(320, easing = FastOutSlowInEasing))
            }
            finish(active)
        }
        motion.job = job
        job.start()
    }
    fun cancel() {
        val dismissedComicId = request?.takeIf { navigated === it }?.comic?.id
        readAhead?.let { preparation ->
            if (navigated == null) preparation.result.cancel()
            else OpeningReadAhead.discardIfPending(preparation)
        }
        readAhead = null
        request?.motion?.job?.cancel()
        request?.session?.mark("cancelled")
        OpeningDiagnostics.cancel(request?.session)
        releaseForegroundPriority()
        request = null
        navigated = null
        dismissedComicId?.let(onDismissAfterNavigation)
    }
    fun finish(active: ComicOpeningRequest) {
        if (request !== active) return
        prepare(active)
        active.session?.mark("overlay_finished")
        releaseForegroundPriority()
        readAhead = null
        request = null
        navigated = null
    }
}
internal val LocalComicOpening = staticCompositionLocalOf<ComicOpeningController?> { null }
internal class ComicOpeningSource(private val controller: ComicOpeningController?, private val comic: Comic) {
    var bounds: Rect? = null
    var modifier: Modifier = Modifier
    private var deferredCoordinates: LayoutCoordinates? = null
    private var deferredView: View? = null
    // Store only a key, not a Bitmap or Drawable. The singleton cache owns the pixels.
    private var coverKey: MemoryCache.Key? = null
    fun recordCover(key: MemoryCache.Key?) { coverKey = key }

    // Optimized grid tiles record the layout handle, not screen coordinates.
    fun recordCoordinates(coordinates: LayoutCoordinates, view: View) {
        deferredCoordinates = coordinates
        deferredView = view
    }

    private fun boundsForOpen(): Rect? {
        val coordinates = deferredCoordinates ?: return bounds
        val view = deferredView ?: return null
        if (!coordinates.isAttached || !view.isAttachedToWindow) return null
        val screen = IntArray(2); val window = IntArray(2)
        view.getLocationOnScreen(screen); view.getLocationInWindow(window)
        val b = coordinates.boundsInWindow()
        if (b.width <= 0f || b.height <= 0f) return null
        val dx = (screen[0] - window[0]).toFloat(); val dy = (screen[1] - window[1]).toFloat()
        return Rect(b.left + dx, b.top + dy, b.right + dx, b.bottom + dy)
    }

    fun open(navigate: () -> Unit) {
        if (controller == null) navigate() else controller.start(comic, boundsForOpen(), coverKey, navigate)
    }
}
@Composable
internal fun rememberComicOpeningSource(comic: Comic, deferBounds: Boolean = false): ComicOpeningSource {
    val controller = LocalComicOpening.current
    val view = LocalView.current
    val source = remember(controller, comic, view, deferBounds) { ComicOpeningSource(controller, comic) }
    source.modifier = if (deferBounds) {
        remember(source, view) {
            Modifier.onGloballyPositioned { coordinates -> source.recordCoordinates(coordinates, view) }
        }
    } else {
        Modifier.onGloballyPositioned { coordinates ->
            val screen = IntArray(2); val window = IntArray(2)
            view.getLocationOnScreen(screen); view.getLocationInWindow(window)
            val b = coordinates.boundsInWindow()
            val dx = (screen[0] - window[0]).toFloat(); val dy = (screen[1] - window[1]).toFloat()
            source.bounds = Rect(b.left + dx, b.top + dy, b.right + dx, b.bottom + dy)
        }
    }
    return source
}
@Composable
internal fun ComicOpeningOverlay(controller: ComicOpeningController) {
    val request = controller.request ?: return
    Dialog(onDismissRequest = controller::cancel, properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false, decorFitsSystemWindows = false)) {
        val progress = request.motion?.progress ?: remember(request) { Animatable(0f) }
        val view = LocalView.current
        // The animated black scrim supplies all dimming. Avoid a platform
        // dim layer lingering after the final fade and causing a brightness cut.
        val window = (view.parent as? DialogWindowProvider)?.window
        if (request.motion?.continuous == true) {
            SideEffect { window?.setDimAmount(0f) }
        }
        var showWaitingIndicator by remember(request) { mutableStateOf(false) }
        LaunchedEffect(request) {
            delay(1_200L)
            showWaitingIndicator = request.motion?.handoff?.reason == null
        }
        val density = LocalDensity.current
        val originState = request.motion?.origin
            ?: remember(request) { mutableStateOf<Pair<Float, Float>?>(null) }
        var origin by originState
        // Legacy fallback retained; both normal and diagnostic modes use
        // the request-owned job above. Null motion uses the old 0..3 clock.
        if (request.motion == null) {
            LaunchedEffect(request, origin) {
                if (origin == null) return@LaunchedEffect
                request.session?.mark("animation_start")
                progress.animateTo(1f, tween(480, easing = FastOutSlowInEasing))
                request.session?.mark("center_complete")
                controller.prepare(request)
                progress.animateTo(2f, tween(320, easing = FastOutSlowInEasing))
                controller.finish(request)
            }
        }
        BoxWithConstraints(Modifier.fillMaxSize().onGloballyPositioned { coordinates ->
            val screen = IntArray(2); val window = IntArray(2)
            view.getLocationOnScreen(screen); view.getLocationInWindow(window)
            val b = coordinates.boundsInWindow()
            // Reject invalid first layout only in optimized mode. Subsequent layout
            // callbacks update the geometry but do not replace the progress or job.
            if (request.motion == null || (b.width > 0f && b.height > 0f)) {
                origin = (b.left + screen[0] - window[0]) to (b.top + screen[1] - window[1])
                controller.startMotion(request)
            }
        }) {
            val start = request.bounds
            val o = origin
            val w = if (start != null && start.width > 0f) with(density) { start.width.toDp() } else maxWidth * .45f
            val h = if (start != null && start.height > 0f) with(density) { start.height.toDp() } else w * 1.5f
            val x = if (start != null && o != null) with(density) { (start.left - o.first).toDp() } else (maxWidth - w) / 2
            val y = if (start != null && o != null) with(density) { (start.top - o.second).toDp() } else (maxHeight - h) / 2
            // Preserve the original geometry: center, +6.5% scale, 58 dp lift.
            // The continuous clock overlaps the phases rather than pausing.
            val targetW = (maxWidth * .68f).coerceAtMost(290.dp).coerceAtMost(maxHeight * .48f)
            val targetH = targetW * (h.value / w.value)
            val targetX = (maxWidth - targetW) / 2f
            val targetY = (maxHeight - targetH) / 2f
            Box(Modifier.fillMaxSize().graphicsLayer {
                val t = progress.value
                val flow = request.motion?.continuous == true
                val center = if (flow) easedWindow(t, 0f, FLOW_CENTER_END) else t.coerceIn(0f, 1f)
                val fade = if (flow) request.motion!!.fade.value else (t - 1f).coerceIn(0f, 1f)
                alpha = center * (1f - fade)
            }.background(Color.Black))
            val context = LocalContext.current
            val coverModel: Any? = remember(request, context) {
                if (request.placeholderKey != null) {
                    // Show an existing cached cover while Coil resolves the same target-size request.
                    // No custom target size or quality change. Cache miss safely falls back.
                    ImageRequest.Builder(context)
                        .data(request.comic.coverPagePath)
                        .placeholderMemoryCacheKey(request.placeholderKey)
                        .build()
                } else request.comic.coverPagePath
            }
            if (o != null) AsyncImage(model = coverModel,
                onSuccess = { request.session?.mark("cover_target_ready", "source=${it.result.dataSource.name}") },
                onError = { request.session?.mark("cover_error") },
                contentDescription = request.comic.title, contentScale = ContentScale.Crop,
                modifier = Modifier.size(targetW, targetH).graphicsLayer {
                    val t = progress.value
                    val flow = request.motion?.continuous == true
                    val center = if (flow) easedWindow(t, 0f, FLOW_CENTER_END) else t.coerceIn(0f, 1f)
                    val fade = if (flow) request.motion!!.fade.value else (t - 1f).coerceIn(0f, 1f)
                    val initialScale = w.value / targetW.value
                    val scale = initialScale + (1f - initialScale) * center
                    scaleX = scale
                    scaleY = scale
                    transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0f)
                    translationX = (x + (targetX - x) * center).toPx()
                    translationY = (y + (targetY - y) * center).toPx()
                    alpha = 1f - fade
                }.clip(RoundedCornerShape(12.dp)))
            // No second cover or decode. A tiny indicator only appears if the
            // lift has taken longer than the normal animation budget.
            if (showWaitingIndicator && request.motion?.continuous == true) {
                CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.BottomCenter)
                        .padding(bottom = 44.dp).size(20.dp)
                        .graphicsLayer { alpha = 1f - request.motion.fade.value },
                    color = Color.White.copy(alpha = .65f),
                    strokeWidth = 2.dp
                )
            }
        }
    }
}
