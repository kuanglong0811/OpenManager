/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.music

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import me.zhanghai.android.files.viewer.audio.OnlineMusic
import java.io.File
import java.util.concurrent.Executors

/** What the player of the app asks for: the songs of YouTube Music and those of the phone. */
internal class MusicSource(private val store: MusicStore, private val texts: LyricsFiles, val youTube: YouTube = YouTube(store)) : OnlineMusic {
    override fun open(id: String, isRetry: Boolean, length: Long): OnlineMusic.Stream = youTube.audio(id, store.isLight, isRetry, length)

    override fun lyrics(song: OnlineMusic.Song, durationMs: Long): String? {
        val file = pathOf(song.id)?.let { File(it.substringBeforeLast('.') + ".lrc") }
        if (file?.isFile == true) return file.readText()
        texts.get(song.id)?.let { return it }
        return LyricsSearch.find(song.title, song.artist, song.album, (durationMs / 1000).toInt())?.also { texts.put(song.id, it) }
    }

    override fun more(last: OnlineMusic.Song): List<OnlineMusic.Song> {
        if (!store.isEndless || pathOf(last.id) != null) return emptyList()
        // The radio of a song has others of the same ones: not those just heard.
        val heard = store.history().take(50).mapTo(HashSet()) { it.id }.apply { add(last.id) }
        val radio = youTube.radio(last.id)
        return radio.filter { it.id !in heard }.ifEmpty { radio.filter { it.id != last.id } }.map { it.toSong() }
    }

    override fun onPlaying(song: OnlineMusic.Song) = store.addToHistory(song)

    override fun isFavorite(id: String): Boolean = store.isFavorite(id)

    /** Also in the account, if there is one: there it changes what is recommended. */
    override fun setFavorite(song: OnlineMusic.Song, isFavorite: Boolean) {
        store.setFavorite(song, isFavorite)
        if (!youTube.account.isIn || pathOf(song.id) != null) return
        ACCOUNT.execute { runCatching { youTube.like(song.id, isFavorite) }.onFailure { Log.w("OMMusic", "Heart in the account", it) } }
    }

    override fun onPlayed(song: OnlineMusic.Song, part: Double) {
        store.addHeard(song, part)
        val account = youTube.account
        // One that is skipped is not something to recommend by.
        if (part < 0.3 || !account.isIn || !account.isReporting || pathOf(song.id) != null) return
        ACCOUNT.execute { runCatching { youTube.report(song.id) }.onFailure { Log.w("OMMusic", "History of the account", it) } }
    }

    override fun isKept(id: String): Boolean = store.isKept(id)

    override fun roomBytes(): Long {
        val stored = MusicDownloads.storedNow()
        return MusicDownloads.room(store.spaceMb, store.kept().sumOf { (song, isAutomatic) -> if (isAutomatic) stored[song.id] ?: 0 else 0 })
    }

    companion object {
        private const val LOCAL = OnlineMusic.LOCAL

        /** The page of the songs with a heart in the account. */
        const val LIKED = "VLLM"

        /** What is told to the account, in order. */
        private val ACCOUNT = Executors.newSingleThreadExecutor { Thread(it, "OMMusicAccount").apply { isDaemon = true } }

        private var instance: MusicSource? = null

        @Synchronized
        fun get(context: Context): MusicSource = instance ?: MusicSource(MusicStore.get(context), LyricsFiles(File(context.noBackupFilesDir, "om_music_lyrics"))).also { instance = it }

        fun pathOf(id: String): String? = if (id.startsWith(LOCAL)) id.substring(LOCAL.length) else null

        fun Item.toSong() = OnlineMusic.Song(id, title, artist, album, coverUrl?.let { YouTubeParser.sized(it, COVER_PX) })

        private const val COVER_PX = 544

        /** The songs of the phone that Android knows of, by their folders. */
        fun folders(context: Context): Map<String, List<OnlineMusic.Song>> {
            val folders = java.util.TreeMap<String, MutableList<OnlineMusic.Song>>(String.CASE_INSENSITIVE_ORDER)
            val columns = arrayOf(
                MediaStore.Audio.Media.DATA, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.ALBUM_ID
            )
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, columns, "${MediaStore.Audio.Media.IS_MUSIC} != 0", null,
                "${MediaStore.Audio.Media.DATA} COLLATE NOCASE"
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val path = cursor.getString(0) ?: continue
                    val artist = cursor.getString(2)?.takeIf { it != MediaStore.UNKNOWN_STRING }
                    val cover = ContentUris.withAppendedId(Uri.parse("content://media/external/audio/albumart"), cursor.getLong(4))
                    folders.getOrPut(path.substringBeforeLast('/')) { ArrayList() } +=
                        OnlineMusic.Song(LOCAL + path, cursor.getString(1) ?: path.substringAfterLast('/'), artist, cursor.getString(3), cover.toString())
                }
            }
            return folders
        }
    }
}
