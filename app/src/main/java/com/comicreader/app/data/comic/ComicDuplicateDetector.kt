package com.comicreader.app.data.comic

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import com.comicreader.app.domain.model.Comic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.security.MessageDigest

/** A candidate already in the library, not merely a matching title. */
// Each prompt has reference identity, even if two files in a batch share a name.
class DuplicateComicImport(
    val fileName: String,
    val existingComic: Comic,
    val sameSource: Boolean
)

/**
 * One detector per import batch, called on Dispatchers.IO.
 * Exact URIs match immediately. Different URIs must match actual file bytes,
 * not the name, page count, or thumbnail. Size and a short prefix eliminate
 * most candidates before streaming a full SHA-256 hash.
 *
 * Caches are batch-local: nothing is read at app startup, no database
 * migration is required, and hashes from previous batches cannot go stale.
 */
internal class ComicDuplicateDetector(private val resolver: ContentResolver) {
    private val sizes = mutableMapOf<String, Long?>()
    private val prefixes = mutableMapOf<String, ByteArray?>()
    private val hashes = mutableMapOf<String, ByteArray?>()

    suspend fun findMatch(uri: Uri, library: List<Comic>): Comic? {
        val source = uri.toString()
        library.firstOrNull { it.uri == source }?.let { return it }
        if (library.isEmpty()) return null

        val size = sizeOf(uri)
        for (comic in library) {
            currentCoroutineContext().ensureActive()
            val candidate = Uri.parse(comic.uri)
            val candidateSize = sizeOf(candidate)
            if (size != null && candidateSize != null && size != candidateSize) continue

            val prefix = cachedDigest(prefixes, uri, PREFIX_BYTES) ?: return null
            val candidatePrefix = cachedDigest(prefixes, candidate, PREFIX_BYTES) ?: continue
            if (!prefix.contentEquals(candidatePrefix)) continue

            val digest = cachedDigest(hashes, uri, null) ?: return null
            val candidateDigest = cachedDigest(hashes, candidate, null) ?: continue
            if (digest.contentEquals(candidateDigest)) return comic
        }
        return null
    }

    private fun sizeOf(uri: Uri): Long? {
        val key = uri.toString()
        if (sizes.containsKey(key)) return sizes[key]
        val queriedSize = try {
            resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                val column = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (column >= 0 && cursor.moveToFirst() && !cursor.isNull(column)) {
                    cursor.getLong(column).takeIf { it >= 0L }
                } else null
            }
        } catch (_: Exception) {
            null
        }
        val size = queriedSize ?: try {
            resolver.openFileDescriptor(uri, "r")?.use { descriptor ->
                descriptor.statSize.takeIf { it >= 0L }
            }
        } catch (_: Exception) {
            null
        }
        sizes[key] = size
        return size
    }

    private suspend fun cachedDigest(
        cache: MutableMap<String, ByteArray?>,
        uri: Uri,
        limit: Long?
    ): ByteArray? {
        val key = uri.toString()
        if (cache.containsKey(key)) return cache[key]
        return digest(uri, limit).also { cache[key] = it }
    }

    private suspend fun digest(uri: Uri, limit: Long?): ByteArray? {
        return try {
            resolver.openInputStream(uri)?.use { input ->
                val sha = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(BUFFER_BYTES)
                var remaining = limit ?: Long.MAX_VALUE
                while (remaining > 0L) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                    if (count < 0) break
                    if (count == 0) {
                        // Some providers may briefly return zero from a bulk read.
                        val next = input.read()
                        if (next < 0) break
                        sha.update(next.toByte())
                        remaining--
                    } else {
                        sha.update(buffer, 0, count)
                        remaining -= count.toLong()
                    }
                }
                sha.digest()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A deleted, moved or inaccessible old source must not stop new imports.
            null
        }
    }

    private companion object {
        const val PREFIX_BYTES = 64L * 1024L
        const val BUFFER_BYTES = 256 * 1024
    }
}
