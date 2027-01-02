/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.theme.custom.OpenManagerPalette

/** The songs of an [OnlineMusic] in [MusicService]. On the main thread unless it says otherwise. */
object OnlinePlayback {
    private const val TAG = "OMMusic"

    /** What the address of these songs starts with, for [OnlineDataSource]. */
    const val SCHEME = "om-online"

    private const val EXTRA_ID = "om_online_id"
    private const val MAX_COVER_BYTES = 8 * 1024 * 1024

    /** The plugin that the songs are of, since one of them was played or downloaded. */
    @Volatile
    internal var source: OnlineMusic? = null
        private set

    private val scope: CoroutineScope = MainScope()
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var moreJob: Job? = null
    private var playingId: String? = null
    /** How long the song playing is, which is no longer known once it is over. */
    private var durationMs = 0L

    private val coverLock = Any()
    @Volatile
    private var lastCover: Pair<String, ByteArray>? = null

    /** The lyrics of the last song, also when it has none: the player asks more than once. */
    @Volatile
    private var lastLyrics: Pair<String, Lyrics?>? = null

    internal fun use(source: OnlineMusic) {
        this.source = source
    }

    internal fun uriOf(id: String): Uri = Uri.Builder().scheme(SCHEME).authority("song").appendPath(id).build()

    /** Plays [songs] from [index] on, instead of what was playing. */
    fun play(context: Context, source: OnlineMusic, songs: List<OnlineMusic.Song>, index: Int) {
        if (index !in songs.indices) return
        this.source = source
        val appContext = context.applicationContext
        val service = MusicService.instance
        if (service != null) {
            service.openOnline(songs.map { it.toMediaItem() }, index)
            return
        }
        // Someone has to be connected for the service to start; from then on, the music keeps it.
        releaseController()
        val token = SessionToken(appContext, ComponentName(appContext, MusicService::class.java))
        val future = MediaController.Builder(appContext, token).buildAsync()
        controllerFuture = future
        future.addListener({
            if (future === controllerFuture) {
                MusicService.instance?.openOnline(songs.map { it.toMediaItem() }, index) ?: releaseController()
            }
        }, ContextCompat.getMainExecutor(appContext))
    }

    /** After the song playing, or at the end of the queue. False when it is not these that play. */
    fun enqueue(songs: List<OnlineMusic.Song>, isNext: Boolean): Boolean {
        val player = MusicService.instance?.player ?: return false
        if (currentId() == null) return false
        val items = songs.map { it.toMediaItem() }
        if (isNext) player.addMediaItems(player.currentMediaItemIndex + 1, items) else player.addMediaItems(items)
        return true
    }

    /** The one playing or paused, or null. */
    fun currentId(): String? = MusicService.instance?.player?.currentMediaItem?.let { idOf(it) }

    /** The bar of the song playing, which opens the player, and is not there without music. */
    fun createBar(activity: AppCompatActivity): View {
        val bar = LayoutInflater.from(activity).inflate(R.layout.music_bar, FrameLayout(activity), false)
        MusicBar(activity, bar).applyPalette(OpenManagerPalette.from(activity))
        return bar
    }

    /** Tells [onChange] the id of the song playing, or null, now and each time that it changes. */
    fun observe(activity: AppCompatActivity, onChange: (String?) -> Unit) {
        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
                MusicService.nowPlaying.map { song -> song?.let { idOf(it.mediaItem) } }.distinctUntilChanged().collect { onChange(it) }
            }
        }
    }

    internal fun idOf(item: MediaItem): String? = item.mediaMetadata.extras?.getString(EXTRA_ID)

    internal fun songOf(item: MediaItem): OnlineMusic.Song? {
        val metadata = item.mediaMetadata
        return OnlineMusic.Song(
            idOf(item) ?: return null, metadata.title.toString(), metadata.artist?.toString(),
            metadata.albumTitle?.toString(), metadata.artworkUri?.toString()
        )
    }

    private fun OnlineMusic.Song.toMediaItem(): MediaItem {
        val uri = uriOf(id)
        val metadata = MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(artist)
            .setAlbumTitle(album)
            .setArtworkUri(coverUrl?.let { Uri.parse(it) })
            .setExtras(Bundle().apply {
                putString(EXTRA_ID, id)
                putString(MusicService.EXTRA_SOURCE_URI, uri.toString())
            })
            .build()
        return MediaItem.Builder().setMediaId(uri.toString()).setUri(uri).setMediaMetadata(metadata).build()
    }

    /** From the service: [item] is the one playing, and the queue ends with it if [isLast]. */
    internal fun onPlaying(item: MediaItem, isLast: Boolean) {
        val song = songOf(item) ?: return
        val source = source ?: return
        if (song.id != playingId) {
            playingId = song.id
            scope.launch(Dispatchers.IO) { runCatching { source.onPlaying(song) }.onFailure { Log.w(TAG, "Played", it) } }
        }
        if (!isLast || moreJob?.isActive == true) return
        moreJob = scope.launch {
            val songs = withContext(Dispatchers.IO) {
                runCatching { source.more(song) }.onFailure { Log.w(TAG, "More songs", it) }.getOrDefault(emptyList())
            }
            // Meanwhile the person may have chosen something else.
            if (songs.isNotEmpty() && currentId() == song.id) enqueue(songs, isNext = false)
        }
    }

    /** From the service: how long the song playing is. */
    internal fun onDuration(durationMs: Long) {
        this.durationMs = durationMs
    }

    /** From the service: [item] was left at [positionMs], or heard to the end. */
    internal fun onLeft(item: MediaItem, positionMs: Long, isWhole: Boolean) {
        val song = songOf(item) ?: return
        val source = source ?: return
        val part = if (isWhole) 1.0 else if (durationMs > 0) (positionMs.toDouble() / durationMs).coerceIn(0.0, 1.0) else 0.0
        durationMs = 0
        scope.launch(Dispatchers.IO) { runCatching { source.onPlayed(song, part) }.onFailure { Log.w(TAG, "Played", it) } }
    }

    /** From the service: nothing plays any more. */
    internal fun onStopped() {
        playingId = null
        // Without the lock, that a download can be holding.
        lastCover = null
        releaseController()
    }

    /** The plugin was removed: nothing of it goes on, and nothing of what it left on the phone stays. */
    internal fun forget(context: Context) {
        scope.launch {
            if (currentId() != null) MusicService.instance?.stopPlayback()
            source = null
            withContext(Dispatchers.IO) { OnlineStore.clear(context) }
        }
    }

    private fun releaseController() {
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
    }

    /** Off the main thread. */
    internal fun loadLyrics(song: OnlineMusic.Song, durationMs: Long): Lyrics? {
        lastLyrics?.let { (id, lyrics) -> if (id == song.id) return lyrics }
        val lyrics = try {
            source?.lyrics(song, durationMs)?.let { LyricsParser.parse(it) }
        } catch (e: IOException) {
            // Not remembered: with a connection again they may be there.
            Log.w(TAG, "Lyrics", e)
            return null
        }
        lastLyrics = song.id to lyrics
        return lyrics
    }

    /** The bytes of a cover, downloaded once for the bar and the player. Off the main thread. */
    internal fun loadCover(context: Context, metadata: MediaMetadata): ByteArray? {
        val url = metadata.artworkUri?.toString()?.takeIf { it.startsWith("https://") } ?: return null
        val id = metadata.extras?.getString(EXTRA_ID) ?: return null
        return synchronized(coverLock) {
            lastCover?.takeIf { it.first == url }?.second ?: try {
                OnlineStore.cover(context, id, url, MAX_COVER_BYTES)
            } catch (e: IOException) {
                Log.w(TAG, "Cover", e)
                null
            }?.also { lastCover = url to it }
        }
    }
}
