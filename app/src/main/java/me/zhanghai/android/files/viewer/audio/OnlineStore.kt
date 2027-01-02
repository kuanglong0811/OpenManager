/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.SimpleCache
import java.io.File
import java.io.IOException
import java.util.TreeSet
import java.util.concurrent.TimeUnit

/**
 * The songs of [OnlinePlayback] that are on the phone: those that were heard, while there is room,
 * and those that the plugin leaves here to be heard without a connection. A song that is whole is
 * played without asking anybody for anything. Off the main thread, except [schedule].
 */
@OptIn(UnstableApi::class)
object OnlineStore {
    private const val TAG = "OMMusic"
    private const val DIR = "om_music_songs"
    private const val COVER = "#cover"
    private const val JOB_AUTOMATIC = 0x4D5501
    private const val JOB_NOW = 0x4D5502
    private const val HOURS = 12L

    private var cache: SimpleCache? = null

    @Synchronized
    private fun open(context: Context): SimpleCache = cache ?: context.applicationContext.let { app ->
        SimpleCache(File(app.noBackupFilesDir, DIR), Evictor(), StandaloneDatabaseProvider(app)).also { cache = it }
    }

    internal fun http(): DefaultHttpDataSource.Factory = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true)

    /** Reads a song from the phone what there is of it, and leaves here the rest while it plays. */
    internal fun songs(context: Context): CacheDataSource {
        val cache = open(context)
        val upstream = DefaultDataSource.Factory(context.applicationContext, http())
        return CacheDataSource.Factory().setCache(cache)
            .setCacheKeyFactory { it.key ?: it.uri.lastPathSegment!! }
            .setUpstreamDataSourceFactory { OnlineDataSource(upstream.createDataSource(), cache) }
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            .createDataSource()
    }

    private fun covers(cache: Cache) = CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(http())
        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR).createDataSource()

    private fun coverOf(id: String, url: String) = DataSpec.Builder().setUri(url).setKey(id + COVER).build()

    /** The cover of a song, which stays here with it. */
    @Throws(IOException::class)
    internal fun cover(context: Context, id: String, url: String, maxBytes: Int): ByteArray? {
        val source: DataSource = covers(open(context))
        try {
            val length = source.open(coverOf(id, url))
            if (length > maxBytes) return null
            val out = java.io.ByteArrayOutputStream(if (length > 0) length.toInt() else 64 * 1024)
            val buffer = ByteArray(16 * 1024)
            while (out.size() <= maxBytes) {
                val count = source.read(buffer, 0, buffer.size)
                if (count == C.RESULT_END_OF_INPUT) return out.toByteArray()
                out.write(buffer, 0, count)
            }
            return null
        } finally {
            source.close()
        }
    }

    /** Leaves a whole song on the phone, with its cover. False if [stop] said so before the end. */
    @Throws(IOException::class)
    fun download(context: Context, source: OnlineMusic, song: OnlineMusic.Song, stop: OnlineWork.Stop): Boolean {
        OnlinePlayback.use(source)
        val spec = DataSpec.Builder().setUri(OnlinePlayback.uriOf(song.id)).setKey(song.id).build()
        lateinit var writer: CacheWriter
        writer = CacheWriter(songs(context), spec, null) { _, _, _ -> if (stop.isStopped) writer.cancel() }
        try {
            writer.cache()
        } catch (e: IOException) {
            if (stop.isStopped) return false
            throw e
        }
        val url = song.coverUrl
        if (url != null) {
            try {
                CacheWriter(covers(open(context)), coverOf(song.id, url), null, null).cache()
            } catch (e: IOException) {
                // It is heard the same.
                Log.w(TAG, "Cover", e)
            }
        }
        return true
    }

    /** The ids of the songs that are whole, with what each one takes. */
    fun stored(context: Context): Map<String, Long> {
        val cache = open(context)
        val songs = HashMap<String, Long>()
        for (key in cache.keys) {
            if (key.endsWith(COVER)) continue
            val length = ContentMetadata.getContentLength(cache.getContentMetadata(key))
            if (length > 0 && cache.isCached(key, 0, length)) songs[key] = length
        }
        return songs
    }

    fun remove(context: Context, id: String) {
        val cache = open(context)
        cache.removeResource(id)
        cache.removeResource(id + COVER)
    }

    /** What is left on the phone. */
    fun freeBytes(context: Context): Long = context.noBackupFilesDir.usableSpace

    /** The size that the part that there is of a song is of, or 0. */
    internal fun lengthOf(cache: Cache, id: String): Long =
        ContentMetadata.getContentLength(cache.getContentMetadata(id)).coerceAtLeast(0)

    /** The server has another file now: a part of each would not be a song. */
    internal fun startOver(cache: Cache, id: String, length: Long) {
        cache.removeResource(id)
        cache.applyContentMetadataMutations(id, ContentMetadataMutations().also { ContentMetadataMutations.setContentLength(it, length) })
    }

    /**
     * Has Android start the [OnlineWork] of the plugin twice a day, with battery and room to spare
     * and, unless [isAnyNetwork], with Wi-Fi; or never. It goes on after the phone is restarted.
     */
    fun schedule(context: Context, isOn: Boolean, isAnyNetwork: Boolean) {
        val jobs = context.getSystemService(JobScheduler::class.java)
        if (!isOn) return jobs.cancel(JOB_AUTOMATIC)
        val network = if (isAnyNetwork) JobInfo.NETWORK_TYPE_ANY else JobInfo.NETWORK_TYPE_UNMETERED
        // Asked for again, its 12 hours would start over.
        @Suppress("DEPRECATION")
        if (jobs.allPendingJobs.any { it.id == JOB_AUTOMATIC && it.networkType == network }) return
        val job = JobInfo.Builder(JOB_AUTOMATIC, ComponentName(context, OnlineJob::class.java))
            .setPeriodic(TimeUnit.HOURS.toMillis(HOURS)).setRequiredNetworkType(network).setPersisted(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) job.setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true)
        jobs.schedule(job.build())
    }

    /** The same, once and as soon as there is a connection: what the person is waiting for. */
    fun scheduleNow(context: Context) {
        val job = JobInfo.Builder(JOB_NOW, ComponentName(context, OnlineJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true)
        context.getSystemService(JobScheduler::class.java).schedule(job.build())
    }

    internal fun cancelJobs(context: Context) {
        val jobs = context.getSystemService(JobScheduler::class.java)
        jobs.cancel(JOB_AUTOMATIC)
        jobs.cancel(JOB_NOW)
    }

    /** The plugin is no longer there, and its songs neither. */
    @Synchronized
    internal fun clear(context: Context) {
        cancelJobs(context)
        cache?.release()
        cache = null
        val dir = File(context.noBackupFilesDir, DIR)
        if (dir.exists()) SimpleCache.delete(dir, StandaloneDatabaseProvider(context.applicationContext))
    }

    /** Makes room with the songs that were not heard for the longest time, and never with those that stay. */
    private class Evictor : CacheEvictor {
        private val spans = TreeSet<CacheSpan> { a, b ->
            val order = a.lastTouchTimestamp.compareTo(b.lastTouchTimestamp)
            if (order != 0) order else a.compareTo(b)
        }
        private val sizes = HashMap<String, Long>()
        private var total = 0L

        override fun requiresCacheSpanTouches(): Boolean = true

        override fun onCacheInitialized() = Unit

        override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) {
            if (length != C.LENGTH_UNSET.toLong()) makeRoom(cache, length)
        }

        override fun onSpanAdded(cache: Cache, span: CacheSpan) {
            if (spans.add(span)) change(span, span.length)
            makeRoom(cache, 0)
        }

        override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
            if (spans.remove(span)) change(span, -span.length)
        }

        override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) {
            onSpanRemoved(cache, oldSpan)
            onSpanAdded(cache, newSpan)
        }

        private fun change(span: CacheSpan, bytes: Long) {
            total += bytes
            val size = (sizes[span.key] ?: 0) + bytes
            if (size > 0) sizes[span.key] = size else sizes.remove(span.key)
        }

        private fun makeRoom(cache: Cache, needed: Long) {
            // Without the plugin nobody knows which ones stay.
            val source = OnlinePlayback.source ?: return
            val room = source.roomBytes()
            if (total + needed <= room) return
            val kept = sizes.keys.filterTo(HashSet()) { source.isKept(it.removeSuffix(COVER)) }
            var excess = total + needed - room - kept.sumOf { sizes.getValue(it) }
            if (excess <= 0) return
            for (span in spans.filter { it.key !in kept }) {
                if (excess <= 0) break
                excess -= span.length
                cache.removeSpan(span)
            }
        }
    }
}
