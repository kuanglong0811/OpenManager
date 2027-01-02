/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive

import com.reandroid.archive.InputSource
import java.io.File
import java.io.InterruptedIOException
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicLong

/**
 * How far an edit of an archive is. It has two parts: the new files are read and compressed beside
 * the archive, then the whole archive is written again with them. The thread of the edit writes
 * here and another one reads [snapshot] to show it. Interrupting the first one stops the edit with
 * the archive as it was.
 */
class ArchiveEditProgress {
    /** [total] is 0 while it is not known. [name] is the file being read, or the archive being written. */
    data class Snapshot(val done: Long, val total: Long, val name: String?, val nameDone: Long, val nameTotal: Long)

    private val read = AtomicLong()

    @Volatile
    private var toRead = 0L

    @Volatile
    private var writing: Writing? = null

    @Volatile
    private var current: Current? = null

    private class Current(val name: String, val size: Long, val readBefore: Long)

    private class Writing(val archiveName: String, val oldSize: Long, val temp: File) {
        /** Set when the writing starts: the new files are compressed then, and their size is known. */
        @Volatile
        var size = 0L
    }

    /** [archive] is going to be written again in [temp], with [bytes] of new files. */
    internal fun begin(archive: File, temp: File, bytes: Long) {
        throwIfStopped()
        read.set(0)
        current = null
        toRead = bytes
        writing = Writing(archive.name, archive.length(), temp)
    }

    /** What is copied before [begin], with no total yet. */
    internal fun preparing(name: String) {
        throwIfStopped()
        writing = null
        current = Current(name, 0, 0)
    }

    internal fun reading(name: String, size: Long) {
        current = Current(name.substringAfterLast('/'), size, read.get())
    }

    internal fun addRead(bytes: Int) {
        throwIfStopped()
        read.addAndGet(bytes.toLong())
    }

    /** The last moment to stop: after this the new archive takes the place of the old one. */
    internal fun throwIfStopped() {
        if (Thread.interrupted()) throw InterruptedIOException()
    }

    fun snapshot(): Snapshot {
        val writing = writing ?: return Snapshot(0, 0, current?.name, 0, 0)
        val written = writing.temp.length()
        if (written > 0 && writing.size == 0L) {
            writing.size = (writing.oldSize + bufferOf(writing.temp).length()).coerceAtLeast(1)
        }
        val toWrite = if (writing.size > 0) writing.size else writing.oldSize + toRead
        val doneReading = if (written > 0) toRead else read.get().coerceAtMost(toRead)
        val doneWriting = written.coerceAtMost(toWrite)
        val current = current
        return if (written > 0 || current == null) {
            Snapshot(doneReading + doneWriting, toRead + toWrite, writing.archiveName, doneWriting, toWrite)
        } else {
            Snapshot(
                doneReading, toRead + toWrite, current.name,
                (read.get() - current.readBefore).coerceIn(0, current.size), current.size
            )
        }
    }

    companion object {
        /**
         * Where the ZIP library keeps the compressed new files while it writes [temp]. It is left
         * behind when the writing fails or is stopped.
         */
        internal fun bufferOf(temp: File): File = File(temp.parentFile, "tmp" + temp.absolutePath.hashCode())
    }
}

/** A file of the phone that goes into an archive as [name], counted in [progress] while it is read. */
internal class CountedFileSource(
    private val file: File, name: String, private val progress: ArchiveEditProgress?
) : InputSource(name) {
    override fun getLength(): Long = file.length()

    override fun openStream() = file.inputStream()

    override fun write(output: OutputStream): Long {
        progress?.reading(alias, file.length())
        var total = 0L
        openStream().use { input ->
            val buffer = ByteArray(1 shl 18)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                output.write(buffer, 0, count)
                total += count
                progress?.addRead(count)
            }
        }
        return total
    }
}
