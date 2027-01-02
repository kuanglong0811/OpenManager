/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import java.util.concurrent.Executor

/**
 * How many items the folders of the list hold and their size (#46), measured in the background
 * for the rows on screen only. Everything but [Measurer] runs in one thread, the main one: rows
 * ask with [request] when they show and [cancel] when they leave the screen. What was measured is
 * kept for [maxEntries] folders and measured again when the folder changed or [invalidate]d; until
 * then the old numbers stay, so that rows do not blink.
 */
class FolderStats(
    private val countExecutor: Executor,
    /** Apart from the counting: one big folder must not hold back the item counts. */
    private val sizeExecutor: Executor,
    private val mainExecutor: Executor,
    private val measurer: Measurer,
    private val maxEntries: Int = 512,
    private val maxAgeMillis: Long = 60_000,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 }
) {
    interface Measurer {
        /** Null when the folder cannot be read. */
        fun countItems(path: String): Int?

        /** Everything inside, at every level. Null when it cannot be read or was cancelled. */
        fun measureBytes(path: String, isCancelled: () -> Boolean): Long?
    }

    /** A null is not known (yet). */
    data class Stats(val items: Int?, val bytes: Long?)

    private class Entry(val stats: Stats, val modified: Long, val measuredAt: Long, var isStale: Boolean = false)

    private class Job(val modified: Long) {
        val listeners = LinkedHashMap<Any, () -> Unit>()

        @Volatile
        var isCancelled = false
    }

    private val entries = object : LinkedHashMap<String, Entry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean = size > maxEntries
    }
    private val jobs = HashMap<String, Job>()

    /** What is known of [path] now, even if it is being measured again. */
    fun get(path: String): Stats? = entries[path]?.stats

    /** Whether [get] has the last word on [path]: nothing in it is left to be measured. */
    fun isMeasured(path: String): Boolean = entries[path]?.isStale == false

    /**
     * Measures [path], last changed at [modified], unless it is known; [onChanged] is called when
     * [get] has something new. [owner] is who to [cancel] it for.
     */
    fun request(owner: Any, path: String, modified: Long, onChanged: () -> Unit) {
        val entry = entries[path]
        if (entry != null && !entry.isStale && entry.modified == modified &&
            clock() - entry.measuredAt < maxAgeMillis
        ) {
            return
        }
        val running = jobs[path]
        if (running != null && running.modified == modified) {
            running.listeners[owner] = onChanged
            return
        }
        val job = Job(modified)
        running?.let {
            it.isCancelled = true
            job.listeners.putAll(it.listeners)
        }
        job.listeners[owner] = onChanged
        jobs[path] = job
        countExecutor.execute { count(path, job) }
    }

    fun cancel(owner: Any, path: String) {
        val job = jobs[path] ?: return
        job.listeners.remove(owner)
        if (job.listeners.isEmpty()) {
            job.isCancelled = true
            jobs.remove(path)
        }
    }

    /** Something changed in the folder [path]: the size of those it is in changed too. */
    fun invalidate(path: String) {
        for ((folder, entry) in entries) {
            if (path == folder || folder == "/" || path.startsWith("$folder/")) entry.isStale = true
        }
    }

    fun invalidateAll() {
        for (entry in entries.values) entry.isStale = true
    }

    private fun count(path: String, job: Job) {
        if (job.isCancelled) return
        val items = measurer.countItems(path)
        mainExecutor.execute {
            if (job.isCancelled) return@execute
            // The size from before stays while it is measured again. This entry is not final, unless
            // the folder cannot be read.
            store(path, Stats(items, entries[path]?.stats?.bytes), job, isStale = items != null)
            if (items == null) finish(path, job) else sizeExecutor.execute { measure(path, items, job) }
        }
    }

    private fun measure(path: String, items: Int, job: Job) {
        if (job.isCancelled) return
        val bytes = measurer.measureBytes(path) { job.isCancelled }
        mainExecutor.execute {
            if (job.isCancelled) return@execute
            store(path, Stats(items, bytes), job, isStale = false)
            finish(path, job)
        }
    }

    private fun store(path: String, stats: Stats, job: Job, isStale: Boolean) {
        entries[path] = Entry(stats, job.modified, clock(), isStale)
        for (listener in job.listeners.values.toList()) listener()
    }

    private fun finish(path: String, job: Job) {
        entries[path]?.isStale = false
        if (jobs[path] === job) jobs.remove(path)
    }
}
