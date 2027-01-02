/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist.duplicate

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.compat.getFrameAtTimeCompat
import me.zhanghai.android.files.compat.getScaledFrameAtTimeCompat
import me.zhanghai.android.files.compat.use
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.guessFromPath
import me.zhanghai.android.files.file.isVideo
import me.zhanghai.android.files.file.isViewableImage
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.max

/**
 * Pictures and videos that look the same though their files are not: another size, quality or
 * format, or a shot right after the other. None is marked to be deleted: that is for who looks.
 */
object SimilarMediaFinder {
    /** Part of the hash that may differ. */
    private const val DISTANCE_MAX = 0.10f

    /** A video compressed again differs more, and several of its frames have to match. */
    private const val VIDEO_DISTANCE_MAX = 0.14f

    private val VIDEO_MOMENTS = doubleArrayOf(0.2, 0.5, 0.8)

    private const val SAMPLE_SIDE = 64

    private class Media(
        val file: File,
        val size: Long,
        val isVideo: Boolean,
        var width: Int = 0,
        var height: Int = 0,
        var durationMs: Long = 0,
        var hashes: List<PictureHash> = emptyList()
    ) {
        val pixels: Long
            get() = width.toLong() * height
    }

    /** These are decoded whole, whatever size is asked for: one at a time. */
    private val wholeImageMutex = Mutex()

    suspend fun find(
        rootDir: File,
        recursive: Boolean,
        minSizeBytes: Long,
        onProgress: (done: Int, total: Int) -> Unit
    ): DuplicateScanResult = withContext(Dispatchers.Default) {
        val startedMs = SystemClock.elapsedRealtime()
        val media = withContext(Dispatchers.IO) { list(rootDir, recursive, minSizeBytes) }
        val done = AtomicInteger()
        suspend fun forEach(files: List<Media>, block: suspend (Media) -> Unit) = coroutineScope {
            val next = AtomicInteger()
            val workers = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
            List(workers) {
                async(Dispatchers.IO) {
                    while (true) {
                        val file = files.getOrNull(next.getAndIncrement()) ?: break
                        ensureActive()
                        block(file)
                    }
                }
            }.awaitAll()
        }

        val (videos, images) = media.partition { it.isVideo }
        forEach(images) {
            hashImage(it)
            onProgress(done.incrementAndGet(), media.size)
        }
        forEach(videos) { readVideo(it) }
        // Decoding frames is slow: only of those that last as long as another.
        val candidates = withSimilarDuration(videos)
        done.addAndGet(videos.size - candidates.size)
        forEach(candidates) {
            hashVideo(it)
            onProgress(done.incrementAndGet(), media.size)
        }

        val groups = (group(images) { a, b -> a.hashes[0].distanceTo(b.hashes[0]) <= DISTANCE_MAX } +
            group(candidates) { a, b ->
                isSimilarDuration(a.durationMs, b.durationMs) && a.hashes.size == b.hashes.size &&
                    a.hashes.indices.all { a.hashes[it].distanceTo(b.hashes[it]) <= VIDEO_DISTANCE_MAX }
            })
            .map { toDuplicateGroup(it) }
            .sortedByDescending { it.wastedBytes }
        if (BuildConfig.DEBUG) {
            Log.d(
                "OMSimilar", "images=${images.size} videos=${videos.size} frames=${candidates.size} " +
                    "groups=${groups.size} ms=${SystemClock.elapsedRealtime() - startedMs} root=$rootDir"
            )
        }
        DuplicateScanResult(
            rootDir.absolutePath, groups, media.size, groups.sumOf { it.files.size - 1 }, groups.sumOf { it.wastedBytes }
        )
    }

    private fun list(rootDir: File, recursive: Boolean, minSizeBytes: Long): List<Media> =
        rootDir.walkTopDown()
            .maxDepth(if (recursive) Int.MAX_VALUE else 1)
            // Small copies that the system keeps, and its bin.
            .onEnter { it == rootDir || !it.name.startsWith(".thumb") && !it.name.startsWith(".trash") }
            .filter { it.isFile && !it.name.startsWith(".trashed-") }
            .mapNotNull { file ->
                val type = MimeType.guessFromPath(file.path)
                if (!type.isViewableImage && !type.isVideo) return@mapNotNull null
                val size = file.length()
                if (size < max(minSizeBytes, 1)) null else Media(file, size, type.isVideo)
            }
            .toList()

    private suspend fun hashImage(media: Media) {
        try {
            val path = media.file.path
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, options)
            media.width = options.outWidth
            media.height = options.outHeight
            if (media.width <= 0 || media.height <= 0) return
            options.inJustDecodeBounds = false
            options.inSampleSize = 1
            while (minOf(media.width, media.height) / (options.inSampleSize * 2) >= SAMPLE_SIDE) options.inSampleSize *= 2
            val isWhole = options.outMimeType.orEmpty().let { "hei" in it || "avif" in it }
            val bitmap = if (isWhole) {
                wholeImageMutex.withLock { BitmapFactory.decodeFile(path, options) }
            } else {
                BitmapFactory.decodeFile(path, options)
            }
            media.hashes = listOfNotNull(bitmap?.let { hash(it) })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A damaged one is like no other.
        } catch (e: OutOfMemoryError) {
            // Nor one that does not fit.
        }
    }

    private fun readVideo(media: Media) {
        try {
            MediaMetadataRetriever().use { retriever ->
                retriever.setDataSource(media.file.path)
                fun number(key: Int): Long = retriever.extractMetadata(key)?.toLongOrNull() ?: 0
                media.durationMs = number(MediaMetadataRetriever.METADATA_KEY_DURATION)
                media.width = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toInt()
                media.height = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toInt()
                if (number(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 != 0L) {
                    media.width = media.height.also { media.height = media.width }
                }
            }
        } catch (e: Exception) {
            media.durationMs = 0
        }
    }

    private fun hashVideo(media: Media) {
        if (media.width <= 0 || media.height <= 0) return
        try {
            MediaMetadataRetriever().use { retriever ->
                retriever.setDataSource(media.file.path)
                val scale = 2 * SAMPLE_SIDE / minOf(media.width, media.height).toFloat()
                media.hashes = VIDEO_MOMENTS.map { moment ->
                    val timeUs = (media.durationMs * 1000 * moment).toLong()
                    // The same moment of both, which are not cut at the same places.
                    val option = MediaMetadataRetriever.OPTION_CLOSEST
                    val frame = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1 && scale < 1) {
                        retriever.getScaledFrameAtTimeCompat(
                            timeUs, option, (media.width * scale).toInt(), (media.height * scale).toInt(), null
                        )
                    } else {
                        retriever.getFrameAtTimeCompat(timeUs, option, null)
                    }
                    frame?.let { hash(it) }
                }.let { hashes -> if (null in hashes) emptyList() else hashes.filterNotNull() }
            }
        } catch (e: Exception) {
            media.hashes = emptyList()
        }
    }

    private fun hash(bitmap: Bitmap): PictureHash? {
        // The pixels of one in the memory of the graphics card cannot be read.
        val readable = if (bitmap.config == Bitmap.Config.ARGB_8888 || bitmap.config == Bitmap.Config.RGB_565) {
            bitmap
        } else {
            bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        }
        val pixels = IntArray(readable.width * readable.height)
        readable.getPixels(pixels, 0, readable.width, 0, 0, readable.width, readable.height)
        return PictureHash.of(pixels, readable.width, readable.height).also {
            if (readable !== bitmap) readable.recycle()
            bitmap.recycle()
        }
    }

    private fun isSimilarDuration(a: Long, b: Long): Boolean = abs(a - b) <= max(a, b) / 50 + 300

    private fun withSimilarDuration(videos: List<Media>): List<Media> {
        val sorted = videos.filter { it.durationMs > 0 }.sortedBy { it.durationMs }
        return sorted.filterIndexed { i, video ->
            listOfNotNull(sorted.getOrNull(i - 1), sorted.getOrNull(i + 1))
                .any { isSimilarDuration(it.durationMs, video.durationMs) }
        }
    }

    /** Each joins the best one it looks like, not a chain of ones that look a bit like the next. */
    private suspend fun group(media: List<Media>, isSimilar: (Media, Media) -> Boolean): List<List<Media>> =
        coroutineScope {
            val groups = mutableListOf<MutableList<Media>>()
            val sorted = media.filter { it.hashes.isNotEmpty() }
                .sortedWith(compareByDescending<Media> { it.pixels }.thenByDescending { it.size }.thenBy { it.file.path })
            for (item in sorted) {
                ensureActive()
                val group = groups.firstOrNull { isSimilar(it[0], item) }
                if (group != null) group += item else groups += mutableListOf(item)
            }
            groups.filter { it.size > 1 }
        }

    private fun toDuplicateGroup(media: List<Media>): DuplicateGroup =
        DuplicateGroup(
            "similar_${media[0].file.path}", 0,
            media.mapTo(mutableListOf()) {
                DuplicateFileItem(
                    it.file, it.size, it.file.lastModified(), it.file.path, resolution = "${it.width} × ${it.height}"
                )
            },
            isSimilar = true
        )
}
