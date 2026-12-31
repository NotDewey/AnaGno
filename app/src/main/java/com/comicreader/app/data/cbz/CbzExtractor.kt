package com.comicreader.app.data.cbz

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import com.comicreader.app.data.comic.ComicFormat
import com.comicreader.app.data.comic.ComicImportResult
import com.comicreader.app.data.comic.ComicPageRef
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.zip.ZipFile
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import kotlin.math.max

private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "bmp", "gif")
private const val COPY_BUFFER_SIZE = 1024 * 1024
private const val COVER_MAX_DIMENSION = 800
private const val MAX_CACHED_PAGES = 20
private const val IMPORT_CRC_BUDGET = 32L * 1024L * 1024L
private const val IMPORT_CRC_SAMPLES = 5

private class CbzImportCheckException(message: String, cause: Throwable? = null) :
    IllegalStateException(message, cause)

/**
 * Reads a CBZ directly from its persisted Storage Access Framework URI.
 *
 * The original archive stays in Downloads (or whichever provider supplied the
 * URI). The app stores only a small cover thumbnail and a bounded temporary
 * cache of pages that have recently been viewed.
 */
class CbzExtractor(private val context: Context) {

    private val extractionMutex = Mutex()

    /** Indexes the archive and creates a small persistent cover. No CBZ copy is made. */
    suspend fun prepareComic(
        uri: Uri,
        comicCacheKey: String,
        onScanProgress: (Float) -> Unit = {}
    ): ComicImportResult = withContext(Dispatchers.IO) {
        val scanContext = currentCoroutineContext()
        // Check the source before creating a cover or publishing a library entry.
        val entries = quickCheckImport(uri, onScanProgress) { scanContext.ensureActive() }

        val cover = createCoverIfNeeded(uri, entries.first(), comicCacheKey)

        // Remove the multi-gigabyte archive copy created by the older app
        // architecture only after direct URI access has succeeded.
        clearLegacyArchiveCopy(comicCacheKey)

        ComicImportResult(
            coverPath = cover.absolutePath,
            pageCount = entries.size
        )
    }

    /**
     * Every supported image gets a header check, regardless of archive size.
     * Small books also receive complete CRC checks; larger books get up to
     * five evenly spaced CRC samples, bounded to 32 MiB of image data.
     * No page files or bitmaps are created during the normal scan.
     */
    private fun quickCheckImport(
        uri: Uri,
        onProgress: (Float) -> Unit,
        checkCancelled: () -> Unit
    ): List<String> = withZip(uri) { zip ->
        val entries = zip.entries.toList()
            .filter { entry ->
                !entry.isDirectory &&
                    entry.name.substringAfterLast('.', "").lowercase(Locale.ROOT) in IMAGE_EXTENSIONS
            }
            .sortedWith { first, second -> NaturalOrderComparator.compare(first.name, second.name) }
        if (entries.isEmpty()) {
            throw CbzImportCheckException("This CBZ does not contain any supported images.")
        }

        val checkAllCrcs = entries.sumOf {
            it.size.coerceIn(0L, IMPORT_CRC_BUDGET + 1L)
        } <= IMPORT_CRC_BUDGET && entries.all { it.size >= 0L }
        val sampleIndices = (0 until IMPORT_CRC_SAMPLES).map {
            (it.toLong() * entries.lastIndex / (IMPORT_CRC_SAMPLES - 1)).toInt()
        }.toSet()

        val header = ByteArray(16)
        val buffer = ByteArray(64 * 1024)
        var crcBudget = IMPORT_CRC_BUDGET
        var crcChecked = 0

        entries.forEachIndexed { index, entry ->
            checkCancelled()
            try {
                check(entry.size >= header.size.toLong()) { "Image data is empty or truncated." }
                check(zip.canReadEntryData(entry)) { "Image entry cannot be read or is encrypted." }
                val checkCrc = (checkAllCrcs || index in sampleIndices) &&
                    entry.size <= crcBudget

                requireNotNull(zip.getInputStream(entry)) { "Image data is missing." }.use { stream ->
                    DataInputStream(stream).readFully(header)
                    check(header.any { it != 0.toByte() }) { "Image header contains only zeros." }

                    if (!hasKnownImageSignature(header)) {
                        // Allow a mislabeled but Android-readable image. Bounds-only
                        // decoding is a rare fallback and allocates no full bitmap.
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        requireNotNull(zip.getInputStream(entry)).use { fallback ->
                            BitmapFactory.decodeStream(fallback, null, bounds)
                        }
                        check(bounds.outWidth > 0 && bounds.outHeight > 0) {
                            "Image header is not readable."
                        }
                    }

                    if (checkCrc) {
                        val crc = CRC32()
                        crc.update(header)
                        var bytes = header.size.toLong()
                        while (true) {
                            checkCancelled()
                            val read = stream.read(buffer)
                            if (read < 0) break
                            bytes += read
                            check(bytes <= entry.size) { "Image is larger than its archive entry." }
                            crc.update(buffer, 0, read)
                        }
                        check(bytes == entry.size && entry.crc >= 0L && crc.value == entry.crc) {
                            "Image data failed its CRC integrity check."
                        }
                        crcBudget -= bytes
                        crcChecked++
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                throw CbzImportCheckException(
                    "Page ${index + 1} failed the quick file check. " +
                        (failure.message ?: "Image data could not be read."),
                    failure
                )
            }
            if ((index + 1) % 16 == 0 || index == entries.lastIndex) {
                onProgress((index + 1f) / entries.size)
            }
        }

        Log.i(
            "AnaGnoImportCheck",
            "event=quick_scan_pass page_headers=${entries.size} crc_pages=$crcChecked"
        )
        entries.map { it.name }
    }

    private fun hasKnownImageSignature(header: ByteArray): Boolean {
        fun asciiAt(offset: Int, value: String): Boolean =
            value.indices.all { header[offset + it] == value[it].code.toByte() }
        val jpeg = header[0] == 0xff.toByte() && header[1] == 0xd8.toByte() &&
            header[2] == 0xff.toByte()
        val png = header[0] == 0x89.toByte() && asciiAt(1, "PNG") &&
            header[4] == 13.toByte() && header[5] == 10.toByte() &&
            header[6] == 26.toByte() && header[7] == 10.toByte()
        return jpeg || png || asciiAt(0, "GIF87a") || asciiAt(0, "GIF89a") ||
            asciiAt(0, "BM") || (asciiAt(0, "RIFF") && asciiAt(8, "WEBP"))
    }

    /** Reads only the ZIP directory and returns lightweight page references. */
    suspend fun listPages(uri: Uri, comicCacheKey: String): List<ComicPageRef> = withContext(Dispatchers.IO) {
        val entries = imageEntryNames(uri)
        clearLegacyArchiveCopy(comicCacheKey)
        entries.mapIndexed { index, entryName ->
            ComicPageRef(index = index, format = ComicFormat.CBZ, entryName = entryName)
        }
    }

    /**
     * Extracts one requested page into cacheDir. The cache is disposable and
     * never contains more than [MAX_CACHED_PAGES] page images per comic.
     */
    suspend fun extractPage(
        uri: Uri,
        comicCacheKey: String,
        pageIndex: Int,
        entryName: String
    ): String = withContext(Dispatchers.IO) {
        extractionMutex.withLock {
            val pageDir = pageCacheDir(comicCacheKey)
            val extension = entryName.substringAfterLast('.', "jpg")
                .lowercase(Locale.ROOT)
                .takeIf { it in IMAGE_EXTENSIONS } ?: "jpg"
            val output = File(pageDir, "page_%04d.%s".format(pageIndex, extension))

            if (!hasReadableHeader(output)) {
                val partial = File(pageDir, "${output.name}.part")
                partial.delete()
                output.delete()

                try {
                    val copy = withZip(uri) { zip ->
                        val entry = zip.getEntry(entryName)
                            ?: error("Page ${pageIndex + 1} is missing from the CBZ")
                        val crc = CRC32()
                        val copiedBytes = CheckedInputStream(zip.getInputStream(entry), crc).use { input ->
                            FileOutputStream(partial).use { outputStream ->
                                input.copyTo(outputStream, COPY_BUFFER_SIZE)
                            }
                        }
                        PageCopy(entry.size, copiedBytes, entry.crc, crc.value)
                    }
                    val headerOk = hasReadableHeader(partial)
                    Log.d(
                        "AnaGnoPageDiag",
                        "event=cbz_copy cache=${comicCacheKey.take(8)} " +
                            "page=${pageIndex + 1} ext=$extension " +
                            "entry_bytes=${copy.expectedBytes} copied_bytes=${copy.copiedBytes} " +
                            "entry_crc=${copy.expectedCrc.toString(16)} " +
                            "actual_crc=${copy.actualCrc.toString(16)} header_ok=$headerOk"
                    )
                    // Do not publish a damaged cache entry. Validate outside withZip
                    // so the reader receives the specific page error.
                    if (copy.copiedBytes <= 0L ||
                        (copy.expectedBytes >= 0L && copy.copiedBytes != copy.expectedBytes) ||
                        partial.length() != copy.copiedBytes ||
                        (copy.expectedCrc >= 0L && copy.actualCrc != copy.expectedCrc)
                    ) {
                        error("Page ${pageIndex + 1} failed the CBZ integrity check.")
                    }
                    if (!headerOk) {
                        error("Page ${pageIndex + 1} contains unreadable image data.")
                    }
                    if (!partial.renameTo(output)) {
                        error("Couldn't finish caching page ${pageIndex + 1}")
                    }
                } finally {
                    partial.delete()
                }
            }

            output.setLastModified(System.currentTimeMillis())
            trimPageCache(pageDir, output)
            output.absolutePath
        }
    }

    private data class PageCopy(
        val expectedBytes: Long,
        val copiedBytes: Long,
        val expectedCrc: Long,
        val actualCrc: Long
    )

    // Cheap cache-hit guard for empty and zero-filled image headers. Do not
    // decode the entire page or calculate its CRC again on every cache hit.
    private fun hasReadableHeader(file: File): Boolean {
        if (!file.isFile || file.length() < 16L) return false
        return runCatching {
            val header = ByteArray(16)
            DataInputStream(file.inputStream()).use { it.readFully(header) }
            header.any { it != 0.toByte() }
        }.getOrDefault(false)
    }

    fun clearComic(comicCacheKey: String) {
        pageCacheDir(comicCacheKey).deleteRecursively()
        coverFile(comicCacheKey).delete()
        clearLegacyArchiveCopy(comicCacheKey)
    }

    private fun imageEntryNames(uri: Uri): List<String> = withZip(uri) { zip ->
        zip.entries.toList()
            .filter { entry ->
                !entry.isDirectory &&
                        entry.name.substringAfterLast('.', "").lowercase(Locale.ROOT) in IMAGE_EXTENSIONS
            }
            .map { it.name }
            .sortedWith(NaturalOrderComparator)
    }

    private fun createCoverIfNeeded(
        uri: Uri,
        coverEntryName: String,
        comicCacheKey: String
    ): File {
        val cover = coverFile(comicCacheKey)
        if (cover.isFile && cover.length() > 0L) return cover

        val partial = File(cover.parentFile, "${cover.name}.part")
        partial.delete()
        cover.delete()

        try {
            withZip(uri) { zip ->
                val entry = zip.getEntry(coverEntryName) ?: error("Cover page is missing")

                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                zip.getInputStream(entry).use { BitmapFactory.decodeStream(it, null, bounds) }
                require(bounds.outWidth > 0 && bounds.outHeight > 0) {
                    "Cover image couldn't be decoded"
                }

                var sampleSize = 1
                while (max(bounds.outWidth / sampleSize, bounds.outHeight / sampleSize) > COVER_MAX_DIMENSION) {
                    sampleSize *= 2
                }

                val options = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val bitmap = zip.getInputStream(entry).use {
                    BitmapFactory.decodeStream(it, null, options)
                } ?: error("Cover image couldn't be decoded")

                try {
                    FileOutputStream(partial).use { output ->
                        check(bitmap.compress(Bitmap.CompressFormat.JPEG, 88, output)) {
                            "Cover image couldn't be saved"
                        }
                    }
                } finally {
                    bitmap.recycle()
                }
            }

            if (!partial.renameTo(cover)) error("Couldn't finish saving the cover")
            return cover
        } finally {
            partial.delete()
        }
    }

    /**
     * Opens a content URI as a random-access ZIP. Downloads/Documents providers
     * normally expose seekable descriptors. Cloud-only providers may not; those
     * should show the error and can receive a temporary-copy fallback later.
     */
    private fun <T> withZip(uri: Uri, block: (ZipFile) -> T): T {
        val descriptor = context.contentResolver.openFileDescriptor(uri, "r")
            ?: error("Unable to open the selected CBZ")
        val input = FileInputStream(descriptor.fileDescriptor)
        val channel = input.channel

        try {
            return ZipFile.Builder()
                .setSeekableByteChannel(channel)
                .get()
                .use(block)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (checkFailed: CbzImportCheckException) {
            throw checkFailed
        } catch (error: Exception) {
            throw IllegalStateException(
                "Couldn't read this CBZ directly. The file may be damaged, may have moved, or its storage provider may not support random access.",
                error
            )
        } finally {
            runCatching { channel.close() }
            runCatching { input.close() }
            runCatching { descriptor.close() }
        }
    }

    private fun trimPageCache(pageDir: File, keep: File) {
        val cachedPages = pageDir.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".part") }
            ?.sortedByDescending { if (it == keep) Long.MAX_VALUE else it.lastModified() }
            .orEmpty()

        cachedPages.drop(MAX_CACHED_PAGES).forEach { cached ->
            val removed = cached.delete()
            Log.d(
                "AnaGnoPageDiag",
                "event=cbz_cache_evict cache=${pageDir.name.take(8)} " +
                    "file=${cached.name} removed=$removed"
            )
        }
    }

    private fun coverFile(comicCacheKey: String): File {
        val coverDir = File(context.filesDir, "comic-covers").apply { mkdirs() }
        return File(coverDir, "$comicCacheKey.jpg")
    }

    private fun pageCacheDir(comicCacheKey: String): File =
        File(context.cacheDir, "comic-pages/$comicCacheKey").apply { mkdirs() }

    private fun clearLegacyArchiveCopy(comicCacheKey: String) {
        File(context.filesDir, "comics/$comicCacheKey").deleteRecursively()
    }
}

private object NaturalOrderComparator : Comparator<String> {
    override fun compare(a: String, b: String): Int {
        val ax = splitAlphaNum(a)
        val bx = splitAlphaNum(b)
        var index = 0

        while (index < ax.size && index < bx.size) {
            val comparison = if (ax[index].first().isDigit() && bx[index].first().isDigit()) {
                ax[index].toLongOrNull()?.compareTo(bx[index].toLongOrNull() ?: 0L)
                    ?: ax[index].compareTo(bx[index])
            } else {
                ax[index].compareTo(bx[index], ignoreCase = true)
            }
            if (comparison != 0) return comparison
            index++
        }
        return ax.size - bx.size
    }

    private fun splitAlphaNum(value: String): List<String> {
        if (value.isEmpty()) return emptyList()
        val result = mutableListOf<String>()
        var current = StringBuilder()
        var isDigit = value.first().isDigit()

        for (character in value) {
            if (current.isNotEmpty() && character.isDigit() != isDigit) {
                result += current.toString()
                current = StringBuilder()
                isDigit = character.isDigit()
            }
            current.append(character)
        }
        if (current.isNotEmpty()) result += current.toString()
        return result
    }
}