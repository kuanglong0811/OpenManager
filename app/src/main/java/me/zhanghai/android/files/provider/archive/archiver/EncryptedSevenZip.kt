/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive.archiver

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import java8.nio.file.Path
import java8.nio.file.attribute.FileTime
import me.zhanghai.android.files.filejob.NativeExtractor
import me.zhanghai.android.files.provider.common.PosixFileMode
import me.zhanghai.android.files.provider.common.PosixFileType
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.libarchive.ArchiveException
import java.io.InputStream
import java.io.InterruptedIOException
import kotlin.concurrent.thread

/**
 * 7z with a password: libarchive does not decrypt them, om-extract does. When the names are
 * encrypted too, not even the list can be read without the password (#62).
 */
internal object EncryptedSevenZip {
    private val MAGIC = byteArrayOf(0x37, 0x7A, 0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C)

    // See also libarchive/archive_platform.h and ArchiveException.toFileSystemOrInterruptedIOException().
    private const val ARCHIVE_ERRNO_MISC = -1

    private const val FLAG_FOLDER = 1
    private const val FLAG_TIME = 4

    private const val POLL_MS = 200

    fun isSevenZip(firstFile: Path): Boolean =
        try {
            firstFile.newInputStream().use { input -> MAGIC.all { input.read() == it.toInt() and 0xFF } }
        } catch (e: Exception) {
            false
        }

    /** Whether the engine can read it: it opens the file by its path. */
    fun canRead(file: Path): Boolean = file.isLinuxPath && NativeExtractor.isAvailable

    /** Throws like libarchive does when a ZIP needs a password. */
    @Throws(ArchiveException::class)
    fun readEntries(file: Path, passwords: List<String>): List<ReadArchive.Entry> {
        val lines = NativeExtractor.sevenZipList(file.toString(), passwords.lastOrNull())
            ?: throw ArchiveException(ARCHIVE_ERRNO_MISC, "No 7z engine")
        val (code, message) = lines[0].split('\t', limit = 2)
        check(code.toInt(), message)
        return lines.drop(1).map { parseEntry(it) }
    }

    internal fun parseEntry(line: String): ReadArchive.Entry {
        val (flags, size, time, _, name) = line.split('\t', limit = 5)
        val isFolder = flags.toInt() and FLAG_FOLDER != 0
        return ReadArchive.Entry(
            name.trimEnd('/'), !isFolder,
            if (flags.toInt() and FLAG_TIME != 0) FileTime.fromMillis(time.toLong()) else null, null, null,
            // Links too: where one goes is in its encrypted data. Extracting it all does make them.
            if (isFolder) PosixFileType.DIRECTORY else PosixFileType.REGULAR_FILE,
            size.toLong(), null, null,
            if (isFolder) PosixFileMode.DIRECTORY_DEFAULT else PosixFileMode.FILE_DEFAULT, null
        )
    }

    /** A wrong password is only known while reading, sometimes at the end. */
    fun newInputStream(file: Path, passwords: List<String>, entry: ReadArchive.Entry): InputStream {
        val (input, output) = ParcelFileDescriptor.createPipe()
        return EntryInputStream(input, output, file.toString(), passwords.lastOrNull(), entry.name)
    }

    @Throws(ArchiveException::class)
    private fun check(code: Int, message: String) {
        when (code) {
            NativeExtractor.CODE_OK -> return
            NativeExtractor.CODE_PASSWORD_REQUIRED ->
                throw ArchiveException(ARCHIVE_ERRNO_MISC, "Passphrase required for this entry")
            NativeExtractor.CODE_WRONG_PASSWORD -> throw ArchiveException(ARCHIVE_ERRNO_MISC, "Incorrect passphrase")
            NativeExtractor.CODE_CANCELLED -> throw ArchiveException(OsConstants.EINTR, message)
            else -> throw ArchiveException(ARCHIVE_ERRNO_MISC, message)
        }
    }

    private class EntryInputStream(
        private val pipe: ParcelFileDescriptor,
        output: ParcelFileDescriptor,
        path: String,
        password: String?,
        name: String
    ) : InputStream() {
        private val input = ParcelFileDescriptor.AutoCloseInputStream(pipe)

        @Volatile
        private var code = NativeExtractor.CODE_INTERNAL

        init {
            thread(name = "om-7z", isDaemon = true) {
                // Closed only once the code is there: the reader looks at it when the pipe ends.
                output.use { code = NativeExtractor.sevenZipRead(path, password, name, it.fd) }
            }
        }

        override fun read(): Int {
            val buffer = ByteArray(1)
            return if (read(buffer, 0, 1) == -1) -1 else buffer[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            waitForData()
            val count = input.read(b, off, len)
            if (count == -1) check(code, "7z error $code")
            return count
        }

        override fun available(): Int = input.available()

        /** A read of a pipe cannot be interrupted, and what comes before in the block takes time. */
        private fun waitForData() {
            val poll = StructPollfd().apply {
                fd = pipe.fileDescriptor
                events = OsConstants.POLLIN.toShort()
            }
            while (true) {
                if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
                try {
                    if (Os.poll(arrayOf(poll), POLL_MS) != 0) return
                } catch (e: ErrnoException) {
                    if (e.errno != OsConstants.EINTR) return
                }
            }
        }

        /** The writer notices that nobody reads. */
        override fun close() = input.close()
    }
}
