/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import androidx.media3.common.MediaMetadata
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import java8.nio.file.Path
import java8.nio.file.Paths
import me.zhanghai.android.files.provider.archive.isArchivePath
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.viewer.text.TextEncodingDetector
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.util.Locale

/** What the player reads besides the music: the songs of a folder, their lyrics and covers. */
internal object SongFiles {
    private const val TAG = "OMMusic"

    private const val MAX_LYRICS_BYTES = 1024 * 1024
    private val COVER_NAMES = listOf("cover", "folder", "front", "album", "albumart")
    private val COVER_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp")

    /** The songs to play when [path] is opened, and which of them it is. Reads files. */
    fun songsAround(context: Context, path: Path): Pair<List<MusicService.Song>, Int> {
        val name = path.fileName.toString()
        val isMidi = MusicPlaylist.isMidi(name)
        if (!path.isArchivePath && path.isLinuxPath && path.toFile().canRead()) {
            val file = path.toFile()
            val (files, index) = if (isMidi) MusicPlaylist.aroundMidi(file) else MusicPlaylist.around(file)
            return files.map { MusicService.Song(it) } to index
        }
        // Archives and remote storage: a copy of this one song.
        val extension = name.substringAfterLast('.', "tmp")
        val copy = File(
            context.cacheDir, "${MusicService.COPY_PREFIX}${System.currentTimeMillis()}.$extension"
        )
        path.newInputStream().use { input -> FileOutputStream(copy).use { input.copyTo(it) } }
        MusicService.deleteCopies(context.cacheDir, keep = copy)
        return listOf(MusicService.Song(copy, path)) to 0
    }

    /** The names the lyrics of a song can have next to it, in the order they are looked for. */
    fun lyricsNames(songName: String): List<String> {
        val baseName = songName.substringBeforeLast('.', songName)
        return listOf("$baseName.lrc", "$baseName.LRC", "$songName.lrc")
    }

    /** The image among [names] that is the cover of a folder of songs, if there is one. */
    fun coverName(names: Collection<String>): String? =
        names.mapNotNull { name ->
            val rank = COVER_NAMES.indexOf(name.substringBeforeLast('.', "").lowercase(Locale.ROOT))
            val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            if (rank >= 0 && extension in COVER_EXTENSIONS) rank to name else null
        }.minWithOrNull(compareBy({ it.first }, { it.second }))?.second

    /** The lyrics in the file next to the song, or else the ones [embedded] in it. */
    fun loadLyrics(sourceUri: String, embedded: (() -> Lyrics?)?): Lyrics? {
        readLyricsFile(sourceUri)?.let { return it }
        return try {
            embedded?.invoke()
        } catch (e: Exception) {
            Log.w(TAG, "Cannot read the lyrics in the song", e)
            null
        }
    }

    private fun readLyricsFile(sourceUri: String): Lyrics? {
        val song = try {
            Paths.get(URI.create(sourceUri))
        } catch (e: Exception) {
            return null
        }
        for (name in lyricsNames(song.fileName?.toString() ?: return null)) {
            val bytes = try {
                readAtMost(song.resolveSibling(name), MAX_LYRICS_BYTES)
            } catch (e: Exception) {
                // Most songs have none; and what another app shares has nothing next to it.
                continue
            }
            LyricsParser.parse(bytes, TextEncodingDetector::detect)?.let { return it }
        }
        return null
    }

    private fun readAtMost(path: Path, maxBytes: Int): ByteArray =
        path.newInputStream().use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (output.size() < maxBytes) {
                val count = input.read(buffer, 0, minOf(buffer.size, maxBytes - output.size()))
                if (count < 0) break
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }

    /** The picture of a song that is not a file. Off the main thread. */
    fun MediaMetadata.onlineCover(context: Context): ByteArray? = OnlinePlayback.loadCover(context, this)

    /** The picture in the song, or the one of its folder, of about [sizePx]. */
    fun loadCover(artwork: ByteArray?, sourceUri: String, sizePx: Int): Bitmap? {
        if (artwork != null) {
            decode(sizePx) { BitmapFactory.decodeByteArray(artwork, 0, artwork.size, it) }?.let { return it }
        }
        return try {
            val uri = URI.create(sourceUri)
            if (uri.scheme != "file") return null
            val folder = File(uri).parentFile ?: return null
            val cover = File(folder, coverName(folder.list().orEmpty().asList()) ?: return null)
            decode(sizePx) { BitmapFactory.decodeFile(cover.path, it) }
        } catch (e: Exception) {
            null
        }
    }

    private fun decode(sizePx: Int, decoder: (BitmapFactory.Options) -> Bitmap?): Bitmap? =
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            decoder(bounds)
            var sample = 1
            while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= sizePx) sample *= 2
            decoder(BitmapFactory.Options().apply { inSampleSize = sample })
        } catch (e: OutOfMemoryError) {
            null
        }
}
