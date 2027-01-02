/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

import android.content.Context
import me.zhanghai.android.files.compat.mainExecutorCompat
import me.zhanghai.android.files.provider.archive.ArchiveEditProgress
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.channels.ClosedByInterruptException
import java.util.concurrent.locks.ReentrantLock

/**
 * Changes what is inside a ZIP, APK, JAR or AAR: adding, moving, deleting or renaming writes the
 * whole archive again, which takes long with big ones. It used to say nothing until it ended, and
 * nothing at all when the screen had been left (user report).
 */
class EditArchiveJob<T : Any>(
    private val title: String,
    private val edit: (Context, ArchiveEditProgress) -> T,
    /** What to tell when it fails. */
    private val describeError: (Throwable) -> String,
    /** In the main thread: what [edit] gave, or null when it failed or was cancelled. */
    private val onEnd: (T?) -> Unit
) : FileJob() {
    override val saysItsResult: Boolean
        get() = true

    override fun describe(e: Throwable): String = describeError(e)

    override fun run() {
        var result: T? = null
        try {
            val progress = ArchiveEditProgress()
            post(progress)
            // One after the other: two edits of an archive at once would lose the first one.
            try {
                lock.lockInterruptibly()
            } catch (e: InterruptedException) {
                throw InterruptedIOException()
            }
            try {
                result = watch(progress) { edit(service, progress) }
            } finally {
                lock.unlock()
            }
        } catch (e: IOException) {
            if (isStop(e)) throw InterruptedIOException().apply { initCause(e) }
            throw e
        } finally {
            service.mainExecutorCompat.execute { onEnd(result) }
        }
    }

    /** Shows [progress] while [block] runs. Nothing is shown after it: the job ends then. */
    private fun <R> watch(progress: ArchiveEditProgress, block: () -> R): R {
        val watcher = Thread({
            try {
                while (true) {
                    Thread.sleep(INTERVAL_MILLIS)
                    post(progress)
                }
            } catch (e: InterruptedException) {
                // The edit ended.
            }
        }, "OMArchiveEdit").apply {
            isDaemon = true
            start()
        }
        try {
            return block()
        } finally {
            watcher.interrupt()
            // Cancelling interrupts this thread too: it still has to wait for the last notification.
            var isInterrupted = Thread.interrupted()
            while (watcher.isAlive) {
                try {
                    watcher.join()
                } catch (e: InterruptedException) {
                    isInterrupted = true
                }
            }
            if (isInterrupted) Thread.currentThread().interrupt()
        }
    }

    private fun post(progress: ArchiveEditProgress) {
        val now = progress.snapshot()
        val permille = if (now.total > 0) (now.done.toDouble() / now.total * MAX).toInt().coerceIn(0, MAX) else 0
        val name = now.name
        val file = if (name != null && now.nameTotal > 0) {
            FileJobProgress.FileProgress.of(name, now.nameDone, now.nameTotal)
        } else {
            null
        }
        val text = if (now.total > 0) "${permille * 100 / MAX} %" else name
        // Not being able to show it is no reason to stop.
        runCatching { postProgress(title, text, MAX, permille, now.total <= 0, file) }
    }

    companion object {
        private const val INTERVAL_MILLIS = 250L
        private const val MAX = FileJobProgress.FileProgress.MAX

        private val lock = ReentrantLock()

        /** The thread was interrupted while it wrote: the channel it used says it its own way. */
        internal fun isStop(e: Throwable): Boolean =
            generateSequence(e) { it.cause }.take(8).any { it is ClosedByInterruptException || isCancellation(it) }
    }
}
