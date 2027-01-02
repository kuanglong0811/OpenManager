/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.extractor.metadata.id3.BinaryFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import java.io.File
import java8.nio.file.Path
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.viewer.text.TextEncodingDetector
import kotlin.random.Random

/**
 * Music that keeps playing when the player window is closed, with the system's media notification
 * and lock-screen controls (user request: a music player like MT's). The window only controls it.
 */
class MusicService : MediaSessionService() {

    /** A song to play: [file] is read, [source] is where it comes from (an archive, a server...). */
    internal class Song(val file: File, val source: Path? = null)

    /** What the bar of the file list shows. */
    internal class NowPlaying(
        val title: CharSequence,
        val artist: CharSequence?,
        val metadata: MediaMetadata,
        val mediaItem: MediaItem,
        val showsPlayButton: Boolean,
        val hasNext: Boolean
    )

    /** Stops the music at [endsAtMs] of [SystemClock.elapsedRealtime], or with the song if null. */
    internal class SleepTimer(val endsAtMs: Long?)

    private var session: MediaSession? = null
    private lateinit var exo: ExoPlayer
    private lateinit var songPlayer: SongPlayer
    private var midiPlayer: MidiPlayer? = null

    /** Songs in a row that could not be played. */
    private var failures = 0

    internal var sleepTimer: SleepTimer? = null
        private set
    private val handler = Handler(Looper.getMainLooper())
    private val sleepRunnable = Runnable {
        Log.i(TAG, "Sleep timer: pausing")
        cancelSleepTimer()
        player.pause()
    }

    /** The one playing now: ExoPlayer, or the MIDI player. */
    internal val player: Player
        get() = checkNotNull(session).player

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        // Files, and the songs of a plugin: OnlinePlayback.
        val data = SongDataSource.Factory(applicationContext, DefaultDataSource.Factory(this, OnlineStore.http()))
        exo = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(data))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus= */ true
            )
            // Unplugged headphones pause instead of playing out loud.
            .setHandleAudioBecomingNoisy(true)
            // With the screen off the phone may sleep between two buffers.
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        songPlayer = SongPlayer(exo)
        songPlayer.addListener(PlayerListener(songPlayer))
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, AudioPlayerActivity::class.java).putExtra(AudioPlayerActivity.EXTRA_ATTACH, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        session = MediaSession.Builder(this, songPlayer)
            .setSessionActivity(open)
            .build()
        instance = this
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        // Swiped away while paused or with nothing loaded: nothing left to keep alive.
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        instance = null
        mutableNowPlaying.value = null
        OnlinePlayback.onStopped()
        handler.removeCallbacksAndMessages(null)
        session?.release()
        session = null
        songPlayer.release()
        midiPlayer?.release()
        midiPlayer = null
        deleteCopies(cacheDir, keep = null)
        super.onDestroy()
    }

    /** Plays [songs] from [index] on; the one playing already goes on instead of starting over. */
    internal fun open(songs: List<Song>, index: Int) {
        val wanted = songs[index]
        val isMidi = MusicPlaylist.isMidi(wanted.file.name)
        val player = usePlayer(isMidi)
        if (player.currentMediaItem?.mediaId != wanted.file.absolutePath ||
            player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED) {
            failures = 0
            exo.setWakeMode(C.WAKE_MODE_LOCAL)
            player.setMediaItems(songs.map { it.toMediaItem() }, index, 0)
            player.prepare()
        }
        player.play()
    }

    /** The songs of [OnlinePlayback]. */
    internal fun openOnline(items: List<MediaItem>, index: Int) {
        val player = usePlayer(isMidi = false)
        failures = 0
        // Also the Wi-Fi stays on with the screen off.
        exo.setWakeMode(C.WAKE_MODE_NETWORK)
        player.setMediaItems(items, index, 0)
        player.prepare()
        player.play()
    }

    private fun Song.toMediaItem(): MediaItem {
        val name = (source?.fileName ?: file.name).toString()
        val metadata = MediaMetadata.Builder().setDisplayTitle(name)
        // This one would win over the title of the tags, which a MIDI file does not have.
        if (MusicPlaylist.isMidi(file.name)) metadata.setTitle(name)
        if (source != null) {
            metadata.setExtras(Bundle().apply { putString(EXTRA_SOURCE_URI, source.toUri().toString()) })
        }
        return MediaItem.Builder()
            .setMediaId(file.absolutePath)
            .setUri(Uri.fromFile(file))
            .setMediaMetadata(metadata.build())
            .build()
    }

    private fun usePlayer(isMidi: Boolean): Player {
        val session = checkNotNull(session)
        val wanted: Player = if (isMidi) {
            midiPlayer ?: MidiPlayer(this).also {
                it.addListener(PlayerListener(it))
                it.pauseAtEndOfMediaItems = sleepTimer?.let { timer -> timer.endsAtMs == null } == true
                midiPlayer = it
            }
        } else {
            songPlayer
        }
        val previous = session.player
        if (previous !== wanted) {
            // What was chosen in the window stays.
            wanted.repeatMode = previous.repeatMode
            wanted.shuffleModeEnabled = previous.shuffleModeEnabled
            wanted.playbackParameters = previous.playbackParameters
            session.player = wanted
            previous.stop()
            previous.clearMediaItems()
        }
        return wanted
    }

    /** ✕: the music ends, and with it the notification and the bar. */
    internal fun stopPlayback() {
        cancelSleepTimer()
        player.stop()
        player.clearMediaItems()
        OnlinePlayback.onStopped()
        stopSelf()
    }

    /** The indexes of the songs in the order they play in. */
    internal fun queue(): IntArray {
        val player = player
        val timeline = player.currentTimeline
        if (timeline.isEmpty) return IntArray(0)
        val isShuffled = player.shuffleModeEnabled
        return MusicQueue.order(
            timeline.windowCount, timeline.getFirstWindowIndex(isShuffled)
        ) { timeline.getNextWindowIndex(it, Player.REPEAT_MODE_OFF, isShuffled) }
    }

    /** Takes a song to another place of [queue]. */
    @OptIn(UnstableApi::class)
    internal fun moveInQueue(from: Int, to: Int) {
        val queue = queue()
        if (from == to || from !in queue.indices || to !in queue.indices) return
        if (player === songPlayer && songPlayer.shuffleModeEnabled) {
            // Only the order it plays in: without Shuffle the list is the same as before.
            songPlayer.setPlayOrder(MusicQueue.moved(queue, from, to))
        } else {
            player.moveMediaItem(from, to)
        }
    }

    internal fun sleepAfter(minutes: Int) {
        cancelSleepTimer()
        val delayMs = minutes * 60_000L
        sleepTimer = SleepTimer(SystemClock.elapsedRealtime() + delayMs)
        handler.postDelayed(sleepRunnable, delayMs)
    }

    @OptIn(UnstableApi::class)
    internal fun sleepAtEndOfSong() {
        cancelSleepTimer()
        sleepTimer = SleepTimer(null)
        exo.pauseAtEndOfMediaItems = true
        midiPlayer?.pauseAtEndOfMediaItems = true
    }

    @OptIn(UnstableApi::class)
    internal fun cancelSleepTimer() {
        handler.removeCallbacks(sleepRunnable)
        sleepTimer = null
        exo.pauseAtEndOfMediaItems = false
        midiPlayer?.pauseAtEndOfMediaItems = false
    }

    /** What the tags of the song playing say about its lyrics, to be parsed off the main thread. */
    @OptIn(UnstableApi::class)
    internal fun embeddedLyrics(): (() -> Lyrics?)? {
        if (player !== songPlayer) return null
        val entries = exo.currentTracks.groups.flatMap { group ->
            (0..<group.length).flatMap { track ->
                val metadata = group.getTrackFormat(track).metadata
                (0..<(metadata?.length() ?: 0)).map { metadata!!.get(it) }
            }
        }
        val synced = entries.filterIsInstance<BinaryFrame>().find { it.id == EmbeddedLyrics.ID_SYNCED }
        val unsynced = entries.filterIsInstance<BinaryFrame>().find { it.id == EmbeddedLyrics.ID_UNSYNCED }
        val texts = entries.mapNotNull { entry ->
            when {
                entry is VorbisComment && EmbeddedLyrics.isLyricsKey(entry.key) -> entry.value
                // An M4A has them under the name of the frame of an MP3.
                entry is TextInformationFrame && (entry.id == EmbeddedLyrics.ID_UNSYNCED ||
                    EmbeddedLyrics.isLyricsKey(entry.description.orEmpty())) ->
                    entry.values.joinToString("\n")
                else -> null
            }
        }
        if (synced == null && unsynced == null && texts.isEmpty()) return null
        return {
            val found = sequence {
                synced?.let { yield(EmbeddedLyrics.parseSynced(it.data)) }
                texts.forEach { yield(LyricsParser.parse(it)) }
                unsynced?.let {
                    yield(EmbeddedLyrics.parseUnsynced(it.data, TextEncodingDetector::detect))
                }
            }.filterNotNull().toList()
            found.find { it.isSynced } ?: found.firstOrNull()
        }
    }

    @OptIn(UnstableApi::class)
    private fun publishNowPlaying() {
        val player = session?.player ?: return
        val mediaItem = player.currentMediaItem
        mutableNowPlaying.value = if (mediaItem == null || player.playbackState == Player.STATE_IDLE) {
            null
        } else {
            val metadata = player.mediaMetadata
            NowPlaying(
                titleOf(metadata, mediaItem), metadata.artist ?: metadata.albumArtist, metadata,
                mediaItem, Util.shouldShowPlayButton(player), player.hasNextMediaItem()
            )
        }
    }

    private inner class PlayerListener(private val player: Player) : Player.Listener {
        private val isCurrent: Boolean
            get() = session?.player === player

        override fun onEvents(player: Player, events: Player.Events) {
            if (!isCurrent) return
            publishNowPlaying()
            if (player.duration > 0) OnlinePlayback.onDuration(player.duration)
            if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_IS_PLAYING_CHANGED) && player.isPlaying) {
                player.currentMediaItem?.let {
                    OnlinePlayback.onPlaying(it, !player.hasNextMediaItem() && player.repeatMode == Player.REPEAT_MODE_OFF)
                }
            }
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            val left = oldPosition.mediaItem ?: return
            val isWhole = reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION
            if (isWhole || left.mediaId != newPosition.mediaItem?.mediaId) OnlinePlayback.onLeft(left, oldPosition.positionMs, isWhole)
        }

        override fun onPlayerError(error: PlaybackException) {
            if (!isCurrent) return
            Log.w(TAG, "Playback error: ${error.errorCodeName}", error)
            failures++
            val isOnline = player.currentMediaItem?.let { OnlinePlayback.idOf(it) } != null
            if (isOnline) {
                // What the server or the plugin says, that the window only gets a code of.
                generateSequence<Throwable>(error) { it.cause }.last().message?.let { showToast(it) }
                // Without a connection none can be: not one after another through the whole queue.
                if (failures >= MAX_ONLINE_FAILURES) return
            }
            // A file that cannot be played is skipped rather than stopping the whole folder, but
            // not over and over when none can.
            if (failures < player.mediaItemCount && player.hasNextMediaItem()) {
                player.seekToNextMediaItem()
                player.prepare()
                player.play()
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) failures = 0
            Log.i(TAG, "Playing=$isPlaying item=${player.currentMediaItemIndex + 1}/${player.mediaItemCount}")
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) {
                Log.i(TAG, "Sleep timer: paused at the end of the song")
                cancelSleepTimer()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED && sleepTimer?.let { it.endsAtMs == null } == true) {
                cancelSleepTimer()
            }
        }
    }

    /**
     * ExoPlayer, except that files without tags (WAV, many MP3s) still show their name in the
     * notification, and that Shuffle starts with the song playing.
     */
    @OptIn(UnstableApi::class)
    private class SongPlayer(private val exo: ExoPlayer) : ForwardingPlayer(exo) {
        override fun getMediaMetadata(): MediaMetadata {
            val metadata = super.getMediaMetadata()
            if (metadata.title != null) return metadata
            val mediaItem = currentMediaItem ?: return metadata
            return metadata.buildUpon().setTitle(titleOf(metadata, mediaItem)).build()
        }

        override fun setShuffleModeEnabled(shuffleModeEnabled: Boolean) {
            if (shuffleModeEnabled && !exo.shuffleModeEnabled) shuffle(exo.currentMediaItemIndex)
            super.setShuffleModeEnabled(shuffleModeEnabled)
        }

        override fun setMediaItems(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long) {
            super.setMediaItems(mediaItems, startIndex, startPositionMs)
            if (exo.shuffleModeEnabled) shuffle(startIndex)
        }

        fun setPlayOrder(order: IntArray) {
            exo.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(order, Random.nextLong()))
        }

        private fun shuffle(current: Int) {
            if (exo.mediaItemCount > 0) {
                setPlayOrder(MusicQueue.shuffled(exo.mediaItemCount, current, Random.Default))
            }
        }
    }

    companion object {
        private const val TAG = "OMMusic"

        private const val MAX_ONLINE_FAILURES = 3

        /** Songs from archives or remote storage are copied to the cache to be played. */
        const val COPY_PREFIX = "audio_preview_"

        internal const val EXTRA_SOURCE_URI = "om_source_uri"

        /** The service, while there is one: it runs in this process, on the main thread. */
        internal var instance: MusicService? = null
            private set

        private val mutableNowPlaying = MutableStateFlow<NowPlaying?>(null)
        /** The song playing or paused, or null without any. */
        internal val nowPlaying: StateFlow<NowPlaying?> = mutableNowPlaying.asStateFlow()

        fun deleteCopies(cacheDir: File, keep: File?) {
            cacheDir.listFiles()?.forEach {
                if (it.name.startsWith(COPY_PREFIX) && it != keep) it.delete()
            }
        }

        /** The title of its tags, or the name of the file. */
        internal fun titleOf(metadata: MediaMetadata, mediaItem: MediaItem): CharSequence =
            metadata.title ?: metadata.displayTitle ?: mediaItem.mediaId.substringAfterLast('/')

        /** The file of a song, or where it was copied from: its lyrics and cover are next to it. */
        internal fun sourceUriOf(mediaItem: MediaItem): String =
            mediaItem.mediaMetadata.extras?.getString(EXTRA_SOURCE_URI)
                ?: File(mediaItem.mediaId).toURI().toString()
    }
}
