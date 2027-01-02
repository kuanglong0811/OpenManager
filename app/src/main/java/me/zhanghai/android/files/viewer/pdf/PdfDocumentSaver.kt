/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.pdf

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import java8.nio.file.AccessDeniedException
import java8.nio.file.Path
import java8.nio.file.StandardCopyOption
import me.zhanghai.android.files.provider.archive.isArchivePath
import me.zhanghai.android.files.provider.common.PosixFileAttributes
import me.zhanghai.android.files.provider.common.deleteIfExists
import me.zhanghai.android.files.provider.common.exists
import me.zhanghai.android.files.provider.common.moveTo
import me.zhanghai.android.files.provider.common.newOutputStream
import me.zhanghai.android.files.provider.common.readAttributes
import me.zhanghai.android.files.provider.common.size
import me.zhanghai.android.files.provider.linux.SdCardAccess
import me.zhanghai.android.files.provider.linux.copyOwnershipFrom
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.provider.linux.isReplaceable
import java.io.Closeable
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException

/** An open file read at any place without moving its position, which the renderer uses. */
class PdfDescriptorSource(private val descriptor: ParcelFileDescriptor) : PdfSource, Closeable {

    // As it was when opened: what is added later is not part of the document read here.
    override val size: Long = descriptor.statSize

    override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        val wanted = minOf(length.toLong(), size - position).toInt()
        if (wanted <= 0) return -1
        return pread(descriptor.fileDescriptor, buffer, offset, wanted, position)
    }

    override fun close() = descriptor.close()

    companion object {
        fun open(file: File) =
            PdfDescriptorSource(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY))

        internal fun pread(fd: FileDescriptor, buffer: ByteArray, offset: Int, length: Int, position: Long): Int =
            try {
                Os.pread(fd, buffer, offset, length, position)
            } catch (e: ErrnoException) {
                throw IOException(e)
            }
    }
}

/**
 * Puts a PDF with an update at its end in the place of the document. The new file is written
 * apart, whole, and checked; only then does it take the place of the old one, so that a full
 * disk, a lost connection or the phone turned off leave one of the two complete.
 */
object PdfDocumentSaver {

    /** The file is not the one that was opened: replacing it would lose what is in it now. */
    class ChangedException : IOException("The file has changed")

    /** It cannot be written where it is. */
    class NotWritableException(cause: Throwable? = null) : IOException("The file cannot be written", cause)

    /** The old file is gone and the new one could not take its name: it is complete in [name]. */
    class LeftApartException(val name: String, cause: Throwable) : IOException(cause)

    /** Writes [original] and [update] after it in [file], and reads it back. */
    @Throws(IOException::class)
    fun writeWhole(original: PdfSource, update: ByteArray, file: File) {
        FileOutputStream(file).use { output ->
            val buffer = ByteArray(BUFFER_SIZE)
            var position = 0L
            while (position < original.size) {
                val n = original.read(position, buffer, 0, buffer.size)
                if (n <= 0) throw IOException("The document cannot be read any more")
                output.write(buffer, 0, n)
                position += n
            }
            output.write(update)
            output.fd.sync()
        }
        PdfDescriptorSource.open(file).use { written ->
            if (written.size != original.size + update.size || !startsWith(written, original) ||
                !written.bytes(original.size, update.size).contentEquals(update)
            ) {
                throw IOException("The new file is not what was written")
            }
        }
    }

    /** Whether [file] starts with all of [original]. */
    private fun startsWith(file: PdfSource, original: PdfSource): Boolean {
        if (file.size < original.size) return false
        val a = ByteArray(BUFFER_SIZE)
        val b = ByteArray(BUFFER_SIZE)
        var position = 0L
        while (position < original.size) {
            val n = original.read(position, a, 0, a.size)
            if (n <= 0) return false
            var filled = 0
            while (filled < n) {
                val m = file.read(position + filled, b, filled, n - filled)
                if (m <= 0) return false
                filled += m
            }
            for (i in 0 until n) if (a[i] != b[i]) return false
            position += n
        }
        return true
    }

    private fun isSame(file: PdfSource, original: PdfSource): Boolean =
        file.size == original.size && startsWith(file, original)

    /**
     * Saves in [target], a file of the phone. With [mustBeOriginal] it has to be still the
     * document that was opened. [check] throws if the new file, still apart, is not good.
     */
    @Throws(IOException::class)
    fun saveToFile(
        original: PdfSource, update: ByteArray, target: File, mustBeOriginal: Boolean, check: (File) -> Unit
    ): File {
        // A link stays a link: what it points to is what changes.
        val file = target.canonicalFile
        if (mustBeOriginal) {
            val isSame = try {
                PdfDescriptorSource.open(file).use { isSame(it, original) }
            } catch (_: IOException) {
                false
            }
            if (!isSame) throw ChangedException()
        }
        val staging = SdCardAccess.stagingFileFor(file)
        val temp = if (staging != file) staging else {
            try {
                File.createTempFile(".${file.name.take(100)}.", ".om-tmp", file.parentFile)
            } catch (e: IOException) {
                throw NotWritableException(e)
            }
        }
        try {
            writeWhole(original, update, temp)
            check(temp)
            if (staging != file) {
                SdCardAccess.replace(temp, file)
            } else {
                if (file.exists()) {
                    // A temporary file is only for its owner; the document may not have been.
                    runCatching { Os.chmod(temp.path, Os.stat(file.path).st_mode and 0x1FF) }
                }
                if (!temp.renameTo(file)) throw NotWritableException()
            }
        } catch (t: Throwable) {
            temp.delete()
            throw t
        }
        return file
    }

    /**
     * Saves in [target], in a server or any other place that is not a file of the phone: beside
     * it with another name, and then with its name. The new document is left in [temp] too.
     */
    @Throws(IOException::class)
    fun saveToPath(
        original: PdfSource, update: ByteArray, target: Path, mustBeOriginal: Boolean, temp: File, check: (File) -> Unit
    ) {
        if (target.isArchivePath) throw NotWritableException()
        writeWhole(original, update, temp)
        check(temp)
        if (mustBeOriginal && target.size() != original.size) throw ChangedException()
        val name = ".${target.fileName}.om-tmp"
        val copy = target.resolveSibling(name)
        try {
            copy.newOutputStream().use { output -> temp.inputStream().use { it.copyTo(output, BUFFER_SIZE) } }
            if (copy.size() != temp.length()) throw IOException("The copy is not complete")
            if (target.isLinuxPath && target.exists()) {
                // The app that owns it has to be able to open it again.
                runCatching { target.readAttributes(PosixFileAttributes::class.java) }
                    .onSuccess { copy.copyOwnershipFrom(it) }
            }
            copy.moveTo(target, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: Exception) {
            // Some places have to delete the old file first: then the copy is the only one, and stays.
            val isTargetThere = runCatching { target.exists() }.getOrDefault(false)
            val isCopyWhole = runCatching { copy.size() == temp.length() }.getOrDefault(false)
            if (mustBeOriginal && !isTargetThere && isCopyWhole) throw LeftApartException(name, e)
            runCatching { copy.deleteIfExists() }
            throw if (e is IOException && e !is AccessDeniedException) e else NotWritableException(e)
        }
    }

    /**
     * Saves in [uri], which another app gives and nothing can be put beside. As the document only
     * grows, the end is added in its place without touching what it has, and taken away again if
     * something fails. The new document is left in [temp] too.
     */
    @Throws(IOException::class)
    fun saveToUri(
        context: Context, original: PdfSource, update: ByteArray, uri: Uri, temp: File, check: (File) -> Unit
    ) {
        writeWhole(original, update, temp)
        check(temp)
        val descriptor = try {
            context.contentResolver.openFileDescriptor(uri, "rw")
        } catch (e: Exception) {
            // Read only, or an app that does not know how to be written to.
            throw NotWritableException(e)
        } ?: throw NotWritableException()
        // Not closed as a source: closing the descriptor tells that app that it is finished.
        descriptor.use {
            val current = PdfDescriptorSource(descriptor)
            // Something that is not a file (a pipe) has no size, and cannot be added to.
            if (current.size < 0) throw NotWritableException()
            if (!isSame(current, original)) throw ChangedException()
            val fd = descriptor.fileDescriptor
            try {
                var done = 0
                while (done < update.size) {
                    val n = Os.pwrite(fd, update, done, update.size - done, original.size + done)
                    if (n <= 0) throw IOException("Nothing was written")
                    done += n
                }
                val written = PdfDescriptorSource(descriptor)
                if (written.size != original.size + update.size ||
                    !written.bytes(original.size, update.size).contentEquals(update)
                ) {
                    throw IOException("The end was not written")
                }
                runCatching { Os.fsync(fd) }
            } catch (e: Exception) {
                runCatching { Os.ftruncate(fd, original.size) }
                throw e as? IOException ?: NotWritableException(e)
            }
        }
    }

    /** Whether [path] is a file of the phone. */
    fun isFile(path: Path): Boolean = path.isLinuxPath && !path.isArchivePath

    /** Whether it is also one that the app can replace by itself, without root or Shizuku. */
    fun isReplaceableFile(path: Path): Boolean = isFile(path) && path.toFile().isReplaceable()

    private const val BUFFER_SIZE = 128 * 1024
}
