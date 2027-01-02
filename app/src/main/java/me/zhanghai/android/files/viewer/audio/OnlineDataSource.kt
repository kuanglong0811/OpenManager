/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import java.io.File
import java.io.IOException

/**
 * Reads the songs of [OnlinePlayback] from wherever their [OnlineMusic] says they are now, in
 * pieces if it asks for that. A part of each may already be in [cache].
 */
@OptIn(UnstableApi::class)
internal class OnlineDataSource(private val upstream: DataSource, private val cache: Cache) : BaseDataSource(/* isNetwork= */ true) {
    private var spec: DataSpec? = null
    private var stream: OnlineMusic.Stream? = null
    /** Where the piece that is open goes on, where it ends, and where all of what was asked for does. */
    private var position = 0L
    private var pieceEnd = 0L
    private var end = C.LENGTH_UNSET.toLong()

    override fun open(dataSpec: DataSpec): Long {
        spec = dataSpec
        transferInitializing(dataSpec)
        position = dataSpec.position
        end = if (dataSpec.length == C.LENGTH_UNSET.toLong()) dataSpec.length else dataSpec.position + dataSpec.length
        stream = resolve(isRetry = false)
        try {
            openPiece()
        } catch (e: HttpDataSource.InvalidResponseCodeException) {
            if (e.responseCode !in REFUSED) throw e
            // The address no longer works: they only last some hours.
            upstream.close()
            stream = resolve(isRetry = true)
            openPiece()
        }
        transferStarted(dataSpec)
        return if (end == C.LENGTH_UNSET.toLong()) end else end - dataSpec.position
    }

    private fun resolve(isRetry: Boolean): OnlineMusic.Stream {
        val source = OnlinePlayback.source ?: throw IOException("The plugin of this song is not there")
        val id = spec!!.uri.lastPathSegment!!
        val length = OnlineStore.lengthOf(cache, id)
        val stream = source.open(id, isRetry, length)
        if (length > 0 && stream.length > 0 && stream.length != length) {
            OnlineStore.startOver(cache, id, stream.length)
            throw IOException("The song has changed: $length, ${stream.length}")
        }
        return stream
    }

    private fun openPiece() {
        val stream = stream!!
        if (stream.pieceBytes <= 0) {
            val length = if (end == C.LENGTH_UNSET.toLong()) end else end - position
            val opened = upstream.open(
                DataSpec.Builder().setUri(stream.url).setHttpRequestHeaders(stream.headers).setPosition(position).setLength(length).build()
            )
            if (opened != C.LENGTH_UNSET.toLong()) end = position + opened
            pieceEnd = Long.MAX_VALUE
            return
        }
        if (end == C.LENGTH_UNSET.toLong()) end = stream.length
        if (position >= end) {
            if (position > end) throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
            return
        }
        pieceEnd = minOf(position + stream.pieceBytes, end)
        upstream.open(
            DataSpec.Builder().setUri("${stream.url}&range=$position-${pieceEnd - 1}").setHttpRequestHeaders(stream.headers)
                .setHttpMethod(if (stream.body != null) DataSpec.HTTP_METHOD_POST else DataSpec.HTTP_METHOD_GET)
                .setHttpBody(stream.body).build()
        )
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (end != C.LENGTH_UNSET.toLong() && position >= end) return C.RESULT_END_OF_INPUT
        if (position >= pieceEnd) {
            upstream.close()
            openPiece()
        }
        val count = upstream.read(buffer, offset, length)
        if (count == C.RESULT_END_OF_INPUT) {
            if (end == C.LENGTH_UNSET.toLong()) return count
            // The connection was cut: the player asks again from here.
            throw IOException("The song ends at $position of $end")
        }
        position += count
        bytesTransferred(count)
        return count
    }

    override fun getUri(): Uri? = spec?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        try {
            upstream.close()
        } finally {
            if (stream != null) {
                stream = null
                transferEnded()
            }
            spec = null
        }
    }

    companion object {
        private val REFUSED = setOf(403, 404, 410)
    }
}

/** For the player: the songs of [OnlinePlayback] from [OnlineStore], and everything else as always. */
@OptIn(UnstableApi::class)
internal class SongDataSource(private val context: Context, private val files: DataSource) : DataSource {
    private val listeners = ArrayList<TransferListener>()
    private val songs by lazy(LazyThreadSafetyMode.NONE) {
        OnlineStore.songs(context).also { source -> listeners.forEach { source.addTransferListener(it) } }
    }
    private var current = files

    override fun addTransferListener(transferListener: TransferListener) {
        listeners += transferListener
        files.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val id = if (dataSpec.uri.scheme == OnlinePlayback.SCHEME) dataSpec.uri.lastPathSegment!! else null
        if (id != null && !id.startsWith(OnlineMusic.LOCAL)) {
            current = songs
            return songs.open(dataSpec)
        }
        current = files
        return files.open(if (id == null) dataSpec else dataSpec.withUri(Uri.fromFile(File(id.removePrefix(OnlineMusic.LOCAL)))))
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = current.read(buffer, offset, length)

    override fun getUri(): Uri? = current.uri

    override fun getResponseHeaders(): Map<String, List<String>> = current.responseHeaders

    override fun close() = current.close()

    class Factory(private val context: Context, private val files: DataSource.Factory) : DataSource.Factory {
        override fun createDataSource(): DataSource = SongDataSource(context, files.createDataSource())
    }
}
