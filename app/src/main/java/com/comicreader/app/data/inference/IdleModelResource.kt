package com.comicreader.app.data.inference

import android.util.Log
import android.os.SystemClock
import java.lang.ref.WeakReference
import kotlinx.coroutines.*

internal class IdleModelResource<T : Any>(
    private val name: String,
    private val idleMillis: Long,
    private val closeModel: (T) -> Unit
) {
    companion object {
        private val cleanupScope =
            CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val resources = ArrayList<WeakReference<IdleModelResource<*>>>()

        // Called only from background indexing on the IO dispatcher.
        // Never acquire one resource lock while holding another resource lock.
        fun trimIdleModels(keepName: String? = null): Int {
            val snapshot = synchronized(resources) {
                resources.removeAll { it.get() == null }
                resources.mapNotNull { it.get() }
            }
            return snapshot.count { it.name != keepName && it.trimIfIdleNow() }
        }
    }

    private val lock = Any()
    private var model: T? = null
    private var borrowers = 0
    private var lastBorrowLog = -10000L
    private var lastIdleLog = -10000L
    private var generation = 0L
    private var releaseJob: Job? = null

    init {
        synchronized(resources) {
            resources.add(WeakReference<IdleModelResource<*>>(this))
        }
    }

    fun <R> withModel(create: () -> T, block: (T) -> R): R {
        val current = synchronized(lock) {
            releaseJob?.cancel()
            releaseJob = null
            generation++

            val instance = model ?: run {
                val start = SystemClock.elapsedRealtime()
                create().also {
                    model = it
                    Log.i(
                        "AnagnoModelMemory",
                        "$name event=opened ms=${SystemClock.elapsedRealtime() - start}"
                    )
                }
            }

            borrowers++
            val now = SystemClock.elapsedRealtime()
            if (now - lastBorrowLog >= 10000L) {
                lastBorrowLog = now
                Log.i("AnagnoModelMemory", "$name event=borrowed borrowers=$borrowers")
            }
            instance
        }

        try {
            return block(current)
        } finally {
            synchronized(lock) {
                borrowers--
                if (borrowers == 0) {
                    val expected = ++generation
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastIdleLog >= 10000L) {
                        lastIdleLog = now
                        Log.i("AnagnoModelMemory", "$name event=idle_armed timeout_ms=$idleMillis")
                    }
                    releaseJob = cleanupScope.launch {
                        delay(idleMillis)
                        closeIfIdle(expected)
                    }
                }
            }
        }
    }

    private fun closeIfIdle(expected: Long) {
        synchronized(lock) {
            Log.i("AnagnoModelMemory", "$name event=timer_elapsed borrowers=$borrowers")
            if (expected != generation || borrowers != 0) return

            closeLocked("idle")
        }
    }

    private fun trimIfIdleNow(): Boolean = synchronized(lock) {
        if (borrowers != 0 || model == null) return@synchronized false
        generation++
        releaseJob?.cancel()
        releaseJob = null
        closeLocked("memory_pressure")
    }

    // Caller holds lock; open/close cannot race with a borrower.
    private fun closeLocked(reason: String): Boolean {
        val old = model ?: return false
        model = null
        releaseJob = null
        return try {
            closeModel(old)
            Log.i("AnagnoModelMemory", "$name event=released reason=$reason")
            true
        } catch (e: Exception) {
            Log.w("AnagnoModelMemory", "$name release failed", e)
            false
        }
    }
}
