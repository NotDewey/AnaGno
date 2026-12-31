package com.comicreader.app.data.repository

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.comicreader.app.data.bubble.BubbleDetectionContract
import com.comicreader.app.data.bubble.BubbleDetectionScheduler
import com.comicreader.app.data.bubble.BubbleDetector
import com.comicreader.app.data.bubble.BubblePageStatus
import com.comicreader.app.data.cbz.CbzExtractor
import com.comicreader.app.data.comic.ComicContentManager
import com.comicreader.app.data.comic.ComicDuplicateDetector
import com.comicreader.app.data.comic.ComicImportFailure
import com.comicreader.app.data.comic.DuplicateComicImport
import com.comicreader.app.data.comic.ComicPageRef
import com.comicreader.app.data.inference.IdleModelResource
import com.comicreader.app.data.local.dao.BookmarkDao
import com.comicreader.app.data.local.dao.BubbleDao
import com.comicreader.app.data.local.dao.ComicDao
import com.comicreader.app.data.local.dao.PanelDao
import com.comicreader.app.data.local.entities.toDomain
import com.comicreader.app.data.local.entities.toEntity
import com.comicreader.app.data.local.entities.PanelPageStateEntity
import com.comicreader.app.data.local.entities.BubblePageStateEntity
import com.comicreader.app.data.panel.PanelDetectionScheduler
import com.comicreader.app.data.panel.PanelDetector
import com.comicreader.app.domain.model.Bookmark
import com.comicreader.app.domain.model.Bubble
import com.comicreader.app.domain.model.Comic
import com.comicreader.app.domain.model.Panel
import com.comicreader.app.domain.model.PanelAnalysisProgress
import com.comicreader.app.domain.model.PanelPageStatus
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

// Not a detection error: the worker must enqueue a delayed continuation.
internal class BackgroundAnalysisDeferred(val delaySeconds: Long) : Exception("Background indexing temporarily paused")

// Process-local foreground priority. The deadline bounds the pause even if
// the opening UI disappears without finishing. Existing model work is allowed
// to finish its current page; the next page/batch yields to the reader.
internal object ReaderOpeningPriority {
    private val startupUntil = AtomicLong(0L)
    private val openingUntil = AtomicLong(0L)

    fun beginStartupGrace() {
        startupUntil.set(SystemClock.elapsedRealtime() + 2_500L)
    }

    fun beginOpening(): Long {
        val deadline = SystemClock.elapsedRealtime() + 12_000L
        openingUntil.set(deadline)
        return deadline
    }

    fun endOpening(deadline: Long) {
        openingUntil.compareAndSet(deadline, 0L)
    }

    fun remainingMillis(): Long =
        (maxOf(startupUntil.get(), openingUntil.get()) - SystemClock.elapsedRealtime())
            .coerceAtLeast(0L)

    suspend fun awaitForegroundSettled() {
        while (true) {
            val remaining = remainingMillis()
            if (remaining <= 0L) return
            delay(minOf(remaining, 250L))
        }
    }
}

@Singleton
class ComicRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val comicDao: ComicDao,
    private val bookmarkDao: BookmarkDao,
    private val bubbleDao: BubbleDao,
    private val panelDao: PanelDao,
    private val extractor: CbzExtractor
) {

    private val content = ComicContentManager(context, extractor)
    // Multiple library entries may refer to one source/cache. Serialize
    // mutations of those references so cleanup never races an import/relink.
    private val sourceMutationMutex = Mutex()
    private val bubbleDetectionLocks = ConcurrentHashMap<String, Mutex>()
    // Startup maintenance belongs to this singleton, not a library tab.
    // It must survive navigation, and run at most once in the app process.
    private val startupIndexScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val startupIndexRequested = AtomicBoolean(false)
    private val panelScheduleMutex = Mutex()
    private val bubbleScheduleMutex = Mutex()
    // Accessed only under the respective scheduling lock. A successful
    // reader activation supersedes any still-pending startup resumption.
    private var panelActivatedByReader = false
    private var bubbleActivatedByReader = false
    private val backgroundAnalysisMutex = Mutex()
    // Accessed only under backgroundAnalysisMutex; shared by both indexers.
    private var nextBackgroundAnalysisAtMs = 0L
    private var backgroundMemoryPauseUntilMs = 0L

    // Only automatic indexing participates. Foreground on-demand inference
    // does not wait for an entire background batch to finish.
    private val backgroundModelBatchMutex = Mutex()
    private val constrainedBackgroundModelDevice: Boolean by lazy {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        if (manager == null) {
            false
        } else {
            val info = ActivityManager.MemoryInfo()
            manager.getMemoryInfo(info)
            info.totalMem in 1L..(4096L * 1024L * 1024L)
        }
    }

    private suspend fun <T> withBackgroundModelBatch(
        modelName: String,
        block: suspend () -> T
    ): T {
        // Preserve V3.18 per-page scheduling on higher-memory devices.
        if (!constrainedBackgroundModelDevice) return block()

        return backgroundModelBatchMutex.withLock {
            // Always acquire the batch lock before the existing page lock.
            // Existing pacedBackgroundAnalysis still checks memory before
            // every page and releases the page lock after each analysis.
            backgroundAnalysisMutex.withLock {
                requireBackgroundMemoryBudget()
                val released = IdleModelResource.trimIdleModels(keepName = modelName)
                Log.i(
                    "AnagnoIndexMemory",
                    "event=batch_start model=$modelName released_models=$released"
                )
            }
            block()
        }
    }

    private fun requireBackgroundOpeningBudget() {
        val foregroundPause = ReaderOpeningPriority.remainingMillis()
        if (foregroundPause > 0L) {
            Log.d("AnagnoIndexDiag", "event=foreground_open_deferred remain_ms=$foregroundPause")
            throw BackgroundAnalysisDeferred((foregroundPause + 999L) / 1000L)
        }
    }

    // Only accessed under backgroundAnalysisMutex. The detector algorithms,
    // saved page statuses and interactive detection paths are unchanged.
    private fun requireBackgroundMemoryBudget() {
        requireBackgroundOpeningBudget()
        val now = SystemClock.elapsedRealtime()
        val cooldown = backgroundMemoryPauseUntilMs - now
        if (cooldown > 0L) {
            throw BackgroundAnalysisDeferred((cooldown + 999L) / 1000L)
        }

        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return
        val info = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(info)
        val mib = 1024L * 1024L
        // Conservative experimental floor for devices with <= 4 GiB usable RAM.
        // On larger devices use Android's own memory-pressure indication.
        val constrained = info.totalMem in 1L..(4096L * mib)
        val floor = if (constrained) maxOf(info.threshold, 768L * mib) else info.threshold
        if (!info.lowMemory && info.availMem >= floor) return

        // Both indexers share this cooldown. Let idle models go now instead of
        // repeatedly resetting their 60s timers. Active leases are never closed.
        backgroundMemoryPauseUntilMs = now + 60_000L
        val released = IdleModelResource.trimIdleModels()
        Log.i(
            "AnagnoIndexMemory",
            "event=deferred available_mib=${info.availMem / mib} " +
                    "floor_mib=${floor / mib} os_low=${info.lowMemory} " +
                    "released_models=$released retry_s=60"
        )
        throw BackgroundAnalysisDeferred(60L)
    }

    private suspend fun <T> pacedBackgroundAnalysis(block: suspend () -> T): T =
        backgroundAnalysisMutex.withLock {
            val remaining = nextBackgroundAnalysisAtMs - SystemClock.elapsedRealtime()
            if (remaining > 0L) delay(remaining)
            // Throw outside the per-page error handlers and before a page is
            // marked PROCESSING. A pressure pause is not a failed page.
            requireBackgroundMemoryBudget()
            try {
                block()
            } finally {
                nextBackgroundAnalysisAtMs = SystemClock.elapsedRealtime() + 150L
            }
        }

    fun observeLibrary(): Flow<List<Comic>> =
        comicDao.observeAll().map { list -> list.map { it.toDomain() } }

    fun observeCurrentlyReading(): Flow<List<Comic>> =
        comicDao.observeCurrentlyReading()
            .map { list ->
                list.map { entity -> entity.toDomain() }
            }

    fun observeFinishedAndRated(): Flow<List<Comic>> =
        comicDao.observeFinishedAndRated()
            .map { list ->
                list.map { entity -> entity.toDomain() }
            }

    fun search(query: String): Flow<List<Comic>> =
        comicDao.search(query).map { list -> list.map { it.toDomain() } }

    suspend fun getComic(id: Long): Comic? = comicDao.getById(id)?.toDomain()

    private suspend fun <T> withSourceMutation(block: suspend () -> T): T =
        withContext(Dispatchers.IO) {
            sourceMutationMutex.withLock { block() }
        }

    /** Single-source repair API retained for existing maintenance callers. */
    suspend fun importComic(
        uri: Uri,
        onProgress: (Float) -> Unit = {}
    ): Comic = importComicInternal(uri, createSeparateEntry = false, onProgress = onProgress)

    /**
     * Imports without copying the source document. Library batch imports
     * create a separate entry after the user has approved any duplicate.
     */
    private suspend fun importComicInternal(
        uri: Uri,
        createSeparateEntry: Boolean,
        onProgress: (Float) -> Unit
    ): Comic = withSourceMutation {
        context.contentResolver.takePersistableUriPermission(
            uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION
        )

        val uriString = uri.toString()
        val existing = if (createSeparateEntry) null else comicDao.getByUri(uriString)
        val cacheKey = sha1(uriString)
        onProgress(0.1f)
        val prepared = content.prepareComic(
            uri = uri,
            comicCacheKey = cacheKey,
            onScanProgress = { progress -> onProgress(0.1f + progress * 0.8f) }
        )
        onProgress(1f)

        val fileName = content.displayName(uri)
        val title = fileName
            .substringBeforeLast('.', missingDelimiterValue = fileName)
            .ifBlank { "Untitled" }

        if (existing != null) {
            comicDao.refreshImportMetadata(existing.id, prepared.coverPath, prepared.pageCount)
            return@withSourceMutation comicDao.getById(existing.id)?.toDomain()
                ?: error("Comic was removed during re-import")
        }

        val comic = Comic(
            title = title,
            uri = uriString,
            coverPagePath = prepared.coverPath,
            pageCount = prepared.pageCount
        )
        val id = comicDao.insert(comic.toEntity())
        comic.copy(id = id)
    }

    suspend fun importMultiple(
        uris: List<Uri>,
        onDuplicate: suspend (DuplicateComicImport) -> Boolean,
        onFailure: (ComicImportFailure) -> Unit = { failure ->
            error("${failure.fileName}: ${failure.reason}")
        },
        onProgress: (Float) -> Unit = {}
    ): List<Comic> {
        if (uris.isEmpty()) return emptyList()
        val detector = ComicDuplicateDetector(context.contentResolver)
        // Include the entire library, independent of search/filter state.
        val library = withContext(Dispatchers.IO) {
            comicDao.getAll().map { it.toDomain() }.toMutableList()
        }
        val imported = mutableListOf<Comic>()

        uris.forEachIndexed { index, uri ->
            try {
                val duplicate = withContext(Dispatchers.IO) {
                    detector.findMatch(uri, library)?.let { existing ->
                        val fileName = runCatching { content.displayName(uri) }.getOrNull()
                            ?.takeIf { it.isNotBlank() } ?: "Selected comic"
                        DuplicateComicImport(fileName, existing, existing.uri == uri.toString())
                    }
                }
                // No file preparation or DB update until the user explicitly agrees.
                if (duplicate == null || onDuplicate(duplicate)) {
                    val comic = importComicInternal(uri, createSeparateEntry = true) { fileProgress ->
                        onProgress((index + fileProgress) / uris.size.toFloat())
                    }
                    imported += comic
                    // This also catches duplicates among the current selection.
                    library += comic
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // Report this file without aborting a multi-comic selection.
                val fileName = withContext(Dispatchers.IO) {
                    runCatching { content.displayName(uri) }.getOrNull()
                        ?.takeIf { it.isNotBlank() } ?: "Selected comic"
                }
                Log.w("AnaGnoImportCheck", "event=import_rejected", failure)
                onFailure(
                    ComicImportFailure(
                        fileName = fileName,
                        reason = failure.message ?: "The comic could not be read."
                    )
                )
            }
            // Skipping one file does not cancel the rest of the batch.
            onProgress((index + 1) / uris.size.toFloat())
        }
        return imported
    }

    suspend fun getPageRefs(comic: Comic): List<ComicPageRef> =
        content.listPages(
            uri = Uri.parse(comic.uri),
            comicCacheKey = sha1(comic.uri)
        )

    suspend fun loadPage(comic: Comic, page: ComicPageRef): String =
        content.loadPage(
            uri = Uri.parse(comic.uri),
            comicCacheKey = sha1(comic.uri),
            page = page
        )

    /** Reconnects an existing library entry to a moved/reselected source file. */
    suspend fun relinkComic(comicId: Long, newUri: Uri): Comic = withSourceMutation {
        context.contentResolver.takePersistableUriPermission(
            newUri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION
        )

        val existing = comicDao.getById(comicId)
            ?: error("Comic not found")
        val newUriString = newUri.toString()
        val oldCacheKey = sha1(existing.uri)
        val newCacheKey = sha1(newUriString)
        val prepared = content.prepareComic(
            uri = newUri,
            comicCacheKey = newCacheKey
        )

        val updated = existing.copy(
            uri = newUriString,
            coverPagePath = prepared.coverPath,
            pageCount = prepared.pageCount,
            lastReadPage = existing.lastReadPage.coerceIn(
                0,
                (prepared.pageCount - 1).coerceAtLeast(0)
            )
        )
        comicDao.update(updated)

        if (oldCacheKey != newCacheKey && comicDao.getByUri(existing.uri) == null) {
            // Other entries may still read this source and its shared cache.
            content.clearComic(oldCacheKey)
        }
        updated.toDomain()
    }

    suspend fun updateProgress(comicId: Long, page: Int) =
        comicDao.updateProgress(comicId, page)

    suspend fun setFavorite(comicId: Long, isFavorite: Boolean) =
        comicDao.setFavorite(comicId, isFavorite)

    suspend fun markFinished(comicId: Long): Comic? {
        comicDao.markFinished(comicId)
        return getComic(comicId)
    }

    /**
     * Removes a comic from Home without deleting it or resetting progress.
     * Opening or advancing the comic later records a new dateLastOpened and
     * returns it to Continue Reading.
     */
    suspend fun removeFromCurrentlyReading(comicId: Long) {
        comicDao.removeFromCurrentlyReading(comicId)
    }

    suspend fun markUnfinished(comicId: Long): Comic? {
        comicDao.markUnfinished(comicId)
        return getComic(comicId)
    }

    suspend fun setRating(
        comicId: Long,
        rating: Float
    ): Comic? {
        val normalizedRating =
            rating.coerceIn(1f, 5f)

        val comic =
            getComic(comicId)
                ?: return null

        if (!comic.isFinished) {
            comicDao.markFinished(comicId)
        }

        comicDao.setRating(
            comicId = comicId,
            rating = normalizedRating
        )

        return getComic(comicId)
    }

    suspend fun clearRating(comicId: Long): Comic? {
        comicDao.clearRating(comicId)
        return getComic(comicId)
    }

    suspend fun renameComic(comicId: Long, title: String) {
        val cleanTitle = title.trim()
        require(cleanTitle.isNotEmpty()) { "Title cannot be empty" }
        comicDao.rename(comicId, cleanTitle)
    }

    suspend fun deleteComic(comic: Comic) {
        withSourceMutation<Unit> {
            val existing = comicDao.getById(comic.id) ?: return@withSourceMutation
            PanelDetectionScheduler.cancel(context, comic.id)
            BubbleDetectionScheduler.cancel(context, comic.id)
            comicDao.delete(existing)
            // Covers and page caches are keyed by the original URI. Retain
            // them until the last library entry using that source is removed.
            if (comicDao.getByUri(existing.uri) == null) {
                content.clearComic(sha1(existing.uri))
            }
            File(context.filesDir, "bubble_masks/${comic.id}").deleteRecursively()
        }
    }

    fun observeBookmarks(comicId: Long): Flow<List<Bookmark>> =
        bookmarkDao.observeForComic(comicId).map { list -> list.map { it.toDomain() } }

    suspend fun addBookmark(comicId: Long, pageIndex: Int, label: String? = null) =
        bookmarkDao.insert(Bookmark(comicId = comicId, pageIndex = pageIndex, label = label).toEntity())

    suspend fun removeBookmark(bookmark: Bookmark) = bookmarkDao.delete(bookmark.toEntity())

    suspend fun getBubbles(comicId: Long, pageIndex: Int): List<Bubble> =
        bubbleDao.getForPage(comicId, pageIndex).map { it.toDomain() }

    suspend fun saveBubbles(comicId: Long, pageIndex: Int, bubbles: List<Bubble>) {
        val normalized = bubbles.mapIndexed { index, bubble ->
            bubble.copy(
                id = 0,
                comicId = comicId,
                pageIndex = pageIndex,
                order = index,
                left = bubble.left.coerceIn(0f, 1f),
                top = bubble.top.coerceIn(0f, 1f),
                right = bubble.right.coerceIn(0f, 1f),
                bottom = bubble.bottom.coerceIn(0f, 1f)
            ).toEntity()
        }
        bubbleDao.replaceForPage(comicId, pageIndex, normalized)
    }

    /**
     * Returns null when a page still needs work, an empty list for a completed
     * no-dialogue page, or ready-to-display bubbles when indexing is complete.
     */
    suspend fun getIndexedBubbles(
        comicId: Long,
        pageIndex: Int,
        requireEvidence: Boolean = false
    ): List<Bubble>? = withContext(Dispatchers.IO) {
        if (requireEvidence && !hasBubbleEvidence(comicId, pageIndex)) {
            return@withContext null
        }
        val state = bubbleDao.getState(comicId, pageIndex) ?: return@withContext null
        if (state.maskVersion != BubbleDetectionContract.MASK_VERSION) {
            return@withContext null
        }
        if (state.status == BubblePageStatus.EMPTY.name) return@withContext emptyList()
        if (state.status != BubblePageStatus.READY.name) return@withContext null

        val saved = bubbleDao.getForPage(comicId, pageIndex)
            .map { it.toDomain() }
            .filter { bubble ->
                bubble.maskPath.isNotBlank() &&
                        File(bubble.maskPath).isFile &&
                        File(bubble.maskPath).name.startsWith(
                            BubbleDetectionContract.MASK_VERSION
                        )
            }
        saved.takeIf { it.size == state.bubbleCount }
    }

    /**
     * Shared interactive/background entry point. The per-page mutex prevents a
     * Bubble Zoom tap from duplicating work already running in the indexer.
     */
    suspend fun getOrDetectBubbles(
        comic: Comic,
        pageIndex: Int,
        pagePath: String,
        detector: BubbleDetector,
        forceDetection: Boolean = false,
        exportEvidence: Boolean = false
    ): List<Bubble> = withContext(Dispatchers.IO) {
        val lockKey = "${comic.id}:$pageIndex"
        val lock = bubbleDetectionLocks.computeIfAbsent(lockKey) { Mutex() }
        lock.withLock {
            val state = bubbleDao.getState(comic.id, pageIndex)
            val saved = bubbleDao.getForPage(comic.id, pageIndex)
                .map { it.toDomain() }
                .filter { bubble ->
                    bubble.maskPath.isNotBlank() &&
                            File(bubble.maskPath).isFile &&
                            File(bubble.maskPath).name.startsWith(
                                BubbleDetectionContract.MASK_VERSION
                            )
                }

            if (!forceDetection) {
                val currentState = state?.maskVersion == BubbleDetectionContract.MASK_VERSION
                if (currentState && state?.status == BubblePageStatus.EMPTY.name &&
                    (!exportEvidence || hasBubbleEvidence(comic.id, pageIndex))
                ) {
                    return@withLock emptyList()
                }
                if (saved.isNotEmpty() &&
                    (!exportEvidence || hasBubbleEvidence(comic.id, pageIndex))
                ) {
                    if (!currentState || state?.status != BubblePageStatus.READY.name) {
                        bubbleDao.upsertState(
                            BubblePageStateEntity(
                                comicId = comic.id,
                                pageIndex = pageIndex,
                                status = BubblePageStatus.READY.name,
                                maskVersion = BubbleDetectionContract.MASK_VERSION,
                                bubbleCount = saved.size
                            )
                        )
                    }
                    return@withLock saved
                }
            }

            bubbleDao.upsertState(
                BubblePageStateEntity(
                    comicId = comic.id,
                    pageIndex = pageIndex,
                    status = BubblePageStatus.PROCESSING.name,
                    maskVersion = BubbleDetectionContract.MASK_VERSION
                )
            )

            try {
                val detected = detector.detect(
                    pagePath = pagePath,
                    comicId = comic.id,
                    pageIndex = pageIndex
                )

                val normalized = detected.mapIndexed { index, bubble ->
                    bubble.copy(
                        id = 0,
                        comicId = comic.id,
                        pageIndex = pageIndex,
                        order = index,
                        left = bubble.left.coerceIn(0f, 1f),
                        top = bubble.top.coerceIn(0f, 1f),
                        right = bubble.right.coerceIn(0f, 1f),
                        bottom = bubble.bottom.coerceIn(0f, 1f)
                    ).toEntity()
                }
                bubbleDao.replaceIndexedPage(
                    comicId = comic.id,
                    pageIndex = pageIndex,
                    bubbles = normalized,
                    state = BubblePageStateEntity(
                        comicId = comic.id,
                        pageIndex = pageIndex,
                        status = if (detected.isEmpty()) {
                            BubblePageStatus.EMPTY.name
                        } else {
                            BubblePageStatus.READY.name
                        },
                        maskVersion = BubbleDetectionContract.MASK_VERSION,
                        bubbleCount = detected.size
                    )
                )
                detected
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                bubbleDao.upsertState(
                    BubblePageStateEntity(
                        comicId = comic.id,
                        pageIndex = pageIndex,
                        status = BubblePageStatus.FAILED.name,
                        maskVersion = BubbleDetectionContract.MASK_VERSION,
                        errorMessage = error.message ?: "Bubble detection failed"
                    )
                )
                throw error
            }
        }
    }

    private fun hasBubbleEvidence(comicId: Long, pageIndex: Int): Boolean {
        val root = context.getExternalFilesDir(null) ?: context.filesDir
        return File(
            root,
            "${BubbleDetectionContract.EVIDENCE_DIRECTORY}/comic_$comicId/" +
                    "page_$pageIndex/${BubbleDetectionContract.EVIDENCE_COMPLETE_FILE}"
        ).isFile
    }

    suspend fun getPanels(comicId: Long, pageIndex: Int): List<Panel> =
        panelDao.getForPage(comicId, pageIndex).map { it.toDomain() }

    fun observePanelProgress(): Flow<List<PanelAnalysisProgress>> =
        panelDao.observeAllProgress().map { rows ->
            rows.map { row ->
                PanelAnalysisProgress(
                    comicId = row.comicId,
                    analyzedPages = row.analyzedPages.toInt(),
                    reviewPages = row.reviewPages.toInt(),
                    processingPages = row.processingPages.toInt()
                )
            }
        }

    fun observeReviewPages(comicId: Long): Flow<List<Int>> =
        panelDao.observeReviewPages(comicId)

    /**
     * Delay optional startup maintenance until the initial library and an
     * immediately selected comic have had time to render. Existing workers
     * yield between pages through the same foreground priority gate.
     */
    fun startStartupIndexResume(deferred: Boolean, firstCoverReady: Deferred<Unit>) {
        if (!startupIndexRequested.compareAndSet(false, true)) return
        if (deferred) ReaderOpeningPriority.beginStartupGrace()
        val mode = if (deferred) "optimized" else "baseline"
        fun log(event: String, details: String = "") {
            val elapsed = SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()
            Log.i("AnagnoIndexDiag", "version=3.10 mode=$mode event=$event elapsed_ms=$elapsed $details")
        }
        log("requested")
        startupIndexScope.launch {
            val reason = if (!deferred) {
                "immediate"
            } else {
                val ready = withTimeoutOrNull(1_000L) {
                    firstCoverReady.await()
                    true
                } ?: false
                ReaderOpeningPriority.awaitForegroundSettled()
                if (ready) "cover_settled" else "timeout"
            }
            log("index_resume_start", "reason=$reason")
            try {
                val scheduled = resumeLastOpenedPanelDetection()
                log("panel_resume", "result=${if (scheduled) "scheduled" else "reader_already_activated"}")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                log("panel_resume", "result=error type=${error.javaClass.simpleName}")
            }
            try {
                val scheduled = resumeLastOpenedBubbleDetection()
                log("bubble_resume", "result=${if (scheduled) "scheduled" else "reader_already_activated"}")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                log("bubble_resume", "result=error type=${error.javaClass.simpleName}")
            }
            log("index_resume_end")
        }
    }

    /** Makes this the only comic being analyzed and records it as last opened. */
    suspend fun activatePanelDetection(comicId: Long) = withContext(Dispatchers.IO) {
        panelScheduleMutex.withLock {
            val comics = comicDao.getAll()
            val active = comics.firstOrNull { it.id == comicId } ?: return@withLock
            comicDao.updateProgress(comicId, active.lastReadPage)
            comics.forEach { comic ->
                if (comic.id == comicId) PanelDetectionScheduler.enqueue(context, comic.id)
                else PanelDetectionScheduler.cancel(context, comic.id)
            }
            panelActivatedByReader = true
        }
    }

    /** On app start, resumes only the most recently opened comic and cancels the rest. */
    suspend fun resumeLastOpenedPanelDetection(): Boolean = withContext(Dispatchers.IO) {
        panelScheduleMutex.withLock {
            if (panelActivatedByReader) return@withLock false
            val comics = comicDao.getAll()
            val lastOpened = comics
                .filter { it.dateLastOpened != null }
                .maxByOrNull { it.dateLastOpened ?: Long.MIN_VALUE }
            comics.forEach { comic ->
                if (comic.id == lastOpened?.id) PanelDetectionScheduler.enqueue(context, comic.id)
                else PanelDetectionScheduler.cancel(context, comic.id)
            }
            true
        }
    }

    /** Makes this the only comic being Bubble Zoom indexed in the background. */
    suspend fun activateBubbleDetection(comicId: Long) = withContext(Dispatchers.IO) {
        bubbleScheduleMutex.withLock {
            val comics = comicDao.getAll()
            comics.forEach { comic ->
                if (comic.id == comicId) BubbleDetectionScheduler.enqueue(context, comic.id)
                else BubbleDetectionScheduler.cancel(context, comic.id)
            }
            if (comics.any { it.id == comicId }) bubbleActivatedByReader = true
        }
    }

    /** Resumes the most recently opened comic after the library/app restarts. */
    suspend fun resumeLastOpenedBubbleDetection(): Boolean = withContext(Dispatchers.IO) {
        bubbleScheduleMutex.withLock {
            if (bubbleActivatedByReader) return@withLock false
            val comics = comicDao.getAll()
            val lastOpened = comics
                .filter { it.dateLastOpened != null }
                .maxByOrNull { it.dateLastOpened ?: Long.MIN_VALUE }
            comics.forEach { comic ->
                if (comic.id == lastOpened?.id) BubbleDetectionScheduler.enqueue(context, comic.id)
                else BubbleDetectionScheduler.cancel(context, comic.id)
            }
            true
        }
    }

    /**
     * Processes a deliberately small batch. Each continuation reloads the
     * comic's last-read page, so navigation automatically reprioritizes the
     * current page and the pages immediately ahead of it.
     */
    suspend fun detectNextBubbleBatch(
        comicId: Long,
        detector: () -> BubbleDetector,
        batchSize: Int = if (constrainedBackgroundModelDevice) 6 else 2
    ): Boolean = withContext(Dispatchers.IO) {
        requireBackgroundOpeningBudget()
        val comic = getComic(comicId) ?: return@withContext false
        val pages = getPageRefs(comic)
        if (pages.isEmpty()) return@withContext false

        val states = bubbleDao.getStatesForComic(comicId).associateBy { it.pageIndex }
        val finished = setOf(
            BubblePageStatus.READY.name,
            BubblePageStatus.EMPTY.name,
            BubblePageStatus.FAILED.name
        )
        val current = comic.lastReadPage.coerceIn(0, pages.lastIndex)
        val priority = buildList {
            add(current)
            for (distance in 1..8) add(current + distance)
            for (distance in 1..2) add(current - distance)
            addAll(pages.indices)
        }.distinct().filter { it in pages.indices }

        val pending = priority.filter { pageIndex ->
            val state = states[pageIndex]
            state?.maskVersion != BubbleDetectionContract.MASK_VERSION ||
                    state?.status !in finished
        }

        if (pending.isNotEmpty()) withBackgroundModelBatch("bubble_onnx") {
            pending.take(batchSize).forEach { pageIndex ->
                pacedBackgroundAnalysis {
                    try {
                        val pagePath = loadPage(comic, pages[pageIndex])
                        val bubbles = getOrDetectBubbles(
                            comic = comic,
                            pageIndex = pageIndex,
                            pagePath = pagePath,
                            detector = detector()
                        )
                        Log.d(
                            BubbleDetectionContract.INDEX_TAG,
                            "stage=INDEX_PAGE outcome=READY comic=$comicId page=$pageIndex bubbles=${bubbles.size}"
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        Log.w(
                            BubbleDetectionContract.INDEX_TAG,
                            "stage=INDEX_PAGE outcome=FAILED comic=$comicId page=$pageIndex",
                            error
                        )
                    }
                }
            }
        }
        val hasMore = pending.size > batchSize
        if (!hasMore) {
            File(context.filesDir, "bubble_masks/$comicId")
                .listFiles()
                ?.filterNot { it.name.startsWith(BubbleDetectionContract.MASK_VERSION) }
                ?.forEach { it.delete() }
        }
        hasMore
    }

    suspend fun savePanels(comicId: Long, pageIndex: Int, panels: List<Panel>) {
        val normalized = panels.mapIndexed { index, panel ->
            panel.copy(
                id = 0,
                comicId = comicId,
                pageIndex = pageIndex,
                order = index,
                left = panel.left.coerceIn(0f, 1f),
                top = panel.top.coerceIn(0f, 1f),
                right = panel.right.coerceIn(0f, 1f),
                bottom = panel.bottom.coerceIn(0f, 1f)
            ).toEntity()
        }
        panelDao.replaceManualForPage(comicId, pageIndex, normalized)
    }

    /** Processes a bounded batch and returns true when another batch is needed. */
    suspend fun detectNextPanelBatch(
        comicId: Long,
        detector: () -> PanelDetector,
        batchSize: Int = 12
    ): Boolean = withContext(Dispatchers.IO) {
        requireBackgroundOpeningBudget()
        val comic = getComic(comicId) ?: return@withContext false
        val pages = getPageRefs(comic)
        if (pages.isEmpty()) return@withContext false

        val states = panelDao.getStatesForComic(comicId).associateBy { it.pageIndex }
        val finished = setOf(
            PanelPageStatus.AI_DETECTED.name,
            PanelPageStatus.NEEDS_REVIEW.name,
            PanelPageStatus.MANUAL.name,
            PanelPageStatus.FAILED.name
        )
        val current = comic.lastReadPage.coerceIn(0, pages.lastIndex)
        val priority = buildList {
            add(current)
            for (distance in 1..5) add(current + distance)
            for (distance in 1..2) add(current - distance)
            addAll(pages.indices)
        }.distinct().filter { it in pages.indices }

        val pending = priority.filter { states[it]?.status !in finished }
        if (pending.isNotEmpty()) withBackgroundModelBatch("deep_panel") {
            pending.take(batchSize).forEach { pageIndex ->
                pacedBackgroundAnalysis {
                    if (panelDao.beginDetectionUnlessManual(comicId, pageIndex)) {
                        try {
                            val pagePath = loadPage(comic, pages[pageIndex])
                            val detected = detector().detect(pagePath, comicId, pageIndex)
                            val status = when {
                                detected.isEmpty() -> PanelPageStatus.FAILED
                                detected.looksSuspicious() -> PanelPageStatus.NEEDS_REVIEW
                                else -> PanelPageStatus.AI_DETECTED
                            }
                            val entities = detected.map { it.copy(id = 0).toEntity() }
                            panelDao.replaceDetectedUnlessManual(
                                comicId = comicId,
                                pageIndex = pageIndex,
                                panels = entities,
                                finalState = PanelPageStateEntity(
                                    comicId = comicId,
                                    pageIndex = pageIndex,
                                    status = status.name,
                                    panelCount = entities.size,
                                    errorMessage = if (detected.isEmpty()) "No panels detected" else null
                                )
                            )
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            panelDao.markFailedUnlessManual(
                                comicId,
                                pageIndex,
                                error.message ?: "Page analysis failed"
                            )
                        }
                    }
                }
            }
        }
        pending.size > batchSize
    }

    private fun List<Panel>.looksSuspicious(): Boolean {
        if (size > 12) return true
        val areas = map { panel ->
            ((panel.right - panel.left) * (panel.bottom - panel.top)).coerceAtLeast(0f)
        }
        val totalArea = areas.sum()
        if (totalArea < 0.42f || totalArea > 1.35f) return true
        if (size == 1 && totalArea < 0.60f) return true

        for (first in indices) {
            for (second in first + 1 until size) {
                val a = this[first]
                val b = this[second]
                val intersectionWidth = (minOf(a.right, b.right) - maxOf(a.left, b.left)).coerceAtLeast(0f)
                val intersectionHeight = (minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)).coerceAtLeast(0f)
                val intersection = intersectionWidth * intersectionHeight
                val union = areas[first] + areas[second] - intersection
                if (union > 0f && intersection / union > 0.35f) return true
            }
        }
        return false
    }

    private fun sha1(input: String): String =
        MessageDigest.getInstance("SHA-1").digest(input.toByteArray())
            .joinToString("") { "%02x".format(it) }
}
