/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.music

import android.content.Context
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import me.zhanghai.android.files.music.MusicSource.Companion.toSong
import me.zhanghai.android.files.viewer.audio.OnlineMusic
import me.zhanghai.android.files.viewer.audio.OnlineStore
import me.zhanghai.android.files.viewer.audio.OnlineWork
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

/** What Android starts without a screen: see [MusicDownloads]. */
class MusicWork : OnlineWork {
    override fun run(context: Context, stop: OnlineWork.Stop) = MusicDownloads.get(context).run(stop)
}

/**
 * Leaves songs on the phone, one after another: those that the person asks for, and by itself
 * those that they are most likely to play (see [Taste]). It fills its room little by little, twice
 * a day, and lets go of what is no longer heard.
 */
internal class MusicDownloads private constructor(private val context: Context, private val store: MusicStore, private val source: MusicSource) {
    private val lock = ReentrantLock()
    private val main = Handler(Looper.getMainLooper())
    private var isStarted = false

    /** The ones that are whole on the phone, and what each one takes. */
    @Volatile
    var stored: Map<String, Long> = emptyMap()
        private set

    /** On the main thread, when [stored] is another. */
    var onChange: (() -> Unit)? = null

    /** The songs asked for that are still to come. */
    fun waiting(): Int = store.kept().count { (song, isAutomatic) -> !isAutomatic && song.id !in stored }

    /** Off the main thread. */
    fun refresh() {
        val now = OnlineStore.stored(context)
        if (now == stored) return
        stored = now
        main.post { onChange?.invoke() }
    }

    /** Now, while the app is open, and by a task of Android if it is closed before the end. On the main thread. */
    fun start() {
        OnlineStore.schedule(context, store.isAutomatic, store.isAnyNetwork)
        if (isStarted) return
        isStarted = true
        Thread({
            try {
                refresh()
                if (waiting() > 0) OnlineStore.scheduleNow(context)
                run { false }
            } catch (e: Exception) {
                Log.w(TAG, "Downloads", e)
            }
            main.post {
                isStarted = false
                onChange?.invoke()
            }
        }, "OMMusicDownloads").apply { priority = Thread.MIN_PRIORITY }.start()
    }

    /** The automatic ones are looked for again now, and not when their time comes: the person changed something of them. */
    fun startOver() {
        store.set(LAST, null)
        start()
    }

    fun remove(ids: Collection<String>) {
        store.unkeep(ids)
        Thread {
            for (id in ids) OnlineStore.remove(context, id)
            refresh()
        }.start()
    }

    /** Off the main thread. */
    @Throws(IOException::class)
    fun run(stop: OnlineWork.Stop) {
        // The task of Android waits for the one of the screen: while it is there the app is not stopped.
        while (!lock.tryLock(1, TimeUnit.SECONDS)) if (stop.isStopped) return
        try {
            refresh()
            downloadAsked(stop)
            if (store.isAutomatic && !stop.isStopped && (store.isAnyNetwork || isFree())) downloadAutomatic(stop)
        } finally {
            lock.unlock()
        }
    }

    private fun isFree(): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        return manager.activeNetworkInfo?.isConnected == true && !manager.isActiveNetworkMetered
    }

    private fun downloadAsked(stop: OnlineWork.Stop) {
        val failed = HashSet<String>()
        while (!stop.isStopped) {
            // Asked again each time: they can be taken out, or others put in, meanwhile.
            val song = store.kept().firstOrNull { (song, isAutomatic) -> !isAutomatic && song.id !in stored && song.id !in failed }?.first ?: break
            if (!download(song, stop)) failed += song.id
            if (failed.size >= MAX_FAILURES) throw IOException("Songs that could not be downloaded: ${failed.size}")
        }
    }

    /** False if it could not be. */
    private fun download(song: OnlineMusic.Song, stop: OnlineWork.Stop): Boolean {
        try {
            if (!OnlineStore.download(context, source, song, { stop.isStopped || !store.isKept(song.id) })) {
                // Taken out while it came.
                if (!store.isKept(song.id)) OnlineStore.remove(context, song.id)
                return true
            }
            source.youTube.durationMs(song.id).let { if (it > 0) runCatching { source.lyrics(song, it) } }
            refresh()
            return true
        } catch (e: IOException) {
            Log.w(TAG, "Download of ${song.id}", e)
            return false
        }
    }

    private fun downloadAutomatic(stop: OnlineWork.Stop) {
        val now = System.currentTimeMillis()
        if (now - (store.get(LAST)?.toLongOrNull() ?: 0) < GAP_MS) return
        val heard = store.heard()
        val favorites = store.favorites()
        val mine = if (source.youTube.account.isIn) asked { source.youTube.browse(MusicSource.LIKED).songs }.map { it.toSong() } else emptyList()
        val taste = Taste(heard, (favorites + mine).mapTo(HashSet()) { it.id }, now)
        val scores = HashMap<String, Pair<OnlineMusic.Song, Double>>()
        fun consider(song: OnlineMusic.Song, score: Double) {
            // Those that the person chose are here anyway.
            if (MusicSource.pathOf(song.id) == null && !store.isAsked(song.id) && score > (scores[song.id]?.second ?: 0.0)) scores[song.id] = song to score
        }
        for (song in heard.map { it.song } + favorites + mine) consider(song, taste.score(song))
        // What YouTube Music recommends: to the account, if there is one, and after the songs most heard.
        // Asked now, as the last ones that Home showed can be old or, after signing out, none.
        val quick = asked { source.youTube.quickPicks() }.map { it.toSong() }
        if (quick.isNotEmpty()) store.setQuickPicks(quick)
        quick.ifEmpty { store.quickPicks() }.forEachIndexed { rank, song -> consider(song, taste.score(song, 0.5, rank)) }
        for ((seed, score) in scores.values.sortedByDescending { it.second }.take(SEEDS)) {
            if (stop.isStopped) return
            asked { source.youTube.radio(seed.id) }.forEachIndexed { rank, item ->
                if (item.durationS <= MAX_SECONDS) consider(item.toSong(), taste.score(item.toSong(), score, rank))
            }
        }
        // Nothing was heard yet and there was no answer: Android tries again later.
        if (scores.isEmpty()) throw IOException("Nothing to choose from")
        val automatic = store.kept().filter { it.second }.map { it.first.id }
        val taken = automatic.sumOf { stored[it] ?: 0 }
        val room = minOf(store.spaceMb * MB * 3 / 4, OnlineStore.freeBytes(context) - LEAVE_FREE + taken)
        val usual = stored.values.ifEmpty { null }?.average()?.toLong() ?: USUAL_BYTES
        val chosen = Taste.choose(scores.values.associate { it }, room) { stored[it.id] ?: usual }
        val ids = chosen.mapTo(HashSet()) { it.id }
        // Little by little, both ways: what is no longer likely today can be tomorrow.
        val old = automatic.filter { it !in ids }.take(MAX_REMOVED)
        store.unkeep(old)
        for (id in old) OnlineStore.remove(context, id)
        var left = (room / 8).coerceIn(100 * MB, 1024 * MB)
        var failures = 0
        var added = 0
        for (song in chosen) {
            if (stop.isStopped || left <= 0 || failures >= MAX_FAILURES) break
            if (store.isKept(song.id) && song.id in stored) continue
            if (song.id !in stored) left -= usual
            store.keep(listOf(song), isAutomatic = true)
            if (song.id in stored) continue
            if (download(song, stop)) added++ else failures++
            if (song.id !in stored) store.unkeep(listOf(song.id))
        }
        refresh()
        Log.i(TAG, "Automatic downloads: ${chosen.size} chosen, $added new, ${old.size} removed")
        // Cut short or without an answer, it goes on when Android lets it.
        if (!stop.isStopped && failures < MAX_FAILURES && chosen.isNotEmpty()) store.set(LAST, now.toString())
    }

    /** Without an answer, it does with what there is. */
    private fun asked(ask: () -> List<Item>): List<Item> = try {
        ask()
    } catch (e: Exception) {
        Log.w(TAG, "Recommendations", e)
        emptyList()
    }

    companion object {
        private const val TAG = "OMMusic"
        private const val LAST = "lastAutomatic"
        private const val MB = 1024 * 1024L
        private const val GAP_MS = 10 * 3_600_000L
        private const val SEEDS = 8
        private const val MAX_SECONDS = 1200
        private const val MAX_FAILURES = 3
        private const val MAX_REMOVED = 25
        private const val USUAL_BYTES = 4 * MB
        private const val LEAVE_FREE = 1024 * MB

        private var instance: MusicDownloads? = null

        @Synchronized
        fun get(context: Context): MusicDownloads = instance ?: context.applicationContext.let {
            MusicDownloads(it, MusicStore.get(it), MusicSource.get(it))
        }.also { instance = it }

        /** Without starting anything: it is asked in the middle of a song. */
        fun storedNow(): Map<String, Long> = instance?.stored.orEmpty()

        /** What the songs that are only here because they were heard can take: what the others leave, and always a quarter. */
        fun room(spaceMb: Int, automaticBytes: Long): Long = (spaceMb * MB).let { maxOf(it - automaticBytes, it / 4) }
    }
}
