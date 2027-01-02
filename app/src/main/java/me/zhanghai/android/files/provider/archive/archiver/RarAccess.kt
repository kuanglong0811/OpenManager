/*
 * Copyright (c) 2027 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive.archiver

import android.system.OsConstants
import android.util.Log
import android.util.LruCache
import java8.nio.channels.SeekableByteChannel
import me.zhanghai.android.files.provider.common.DelegateInputStream
import me.zhanghai.android.libarchive.ArchiveException
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.channels.NonWritableChannelException

/** A RAR that is read through libarchive, decrypted by [RarDecryptor] when it has a password. */
class RarAccess private constructor(private val plan: RarDecryptor.Plan?, private val hasPassword: Boolean) {
    /** The file decrypted at [index] among the entries, or null. */
    internal fun fileAt(index: Int): RarDecryptor.DecryptedFile? = plan?.files?.getOrNull(index)

    /** [data] of the entry at [index]. [isLocked]: it is still encrypted, and what it gives is not the file. */
    internal fun open(data: InputStream, index: Int, isLocked: Boolean): InputStream {
        if (isLocked) return LockedInputStream(hasPassword)
        val file = fileAt(index) ?: return data
        return file.checked(data).let { if (file.isPasswordUnsure) UnsureInputStream(it) else it }
    }

    private class LockedInputStream(private val hasPassword: Boolean) : InputStream() {
        override fun read(): Int = throw passwordException(hasPassword)

        override fun read(b: ByteArray, off: Int, len: Int): Int = throw passwordException(hasPassword)
    }

    /** With a wrong password there is only data that makes no sense. */
    private class UnsureInputStream(input: InputStream) : DelegateInputStream(input) {
        override fun read(): Int = checked { super.read() }

        override fun read(b: ByteArray): Int = checked { super.read(b) }

        override fun read(b: ByteArray, off: Int, len: Int): Int = checked { super.read(b, off, len) }

        private inline fun checked(block: () -> Int): Int =
            try {
                block()
            } catch (e: ArchiveException) {
                if (e.code == OsConstants.EINTR) throw e
                throw passwordException(true).apply { addSuppressed(e) }
            } catch (e: RarDecryptor.ChecksumException) {
                throw passwordException(true).apply { addSuppressed(e) }
            }
    }

    private class ChannelInput(private val channel: SeekableByteChannel) : RarDecryptor.Input {
        override val size: Long by lazy { channel.size() }

        override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
            channel.position(position)
            return channel.read(ByteBuffer.wrap(buffer, offset, length))
        }
    }

    private class ViewChannel(
        private val view: RarDecryptor.View,
        private val channel: SeekableByteChannel
    ) : SeekableByteChannel {
        private var position = 0L
        private var buffer = ByteArray(0)

        override fun read(dst: ByteBuffer): Int {
            val length = dst.remaining()
            if (length == 0) return 0
            if (buffer.size < length) buffer = ByteArray(length)
            val count = view.read(position, buffer, 0, length)
            if (count > 0) {
                dst.put(buffer, 0, count)
                position += count
            }
            return count
        }

        override fun position(): Long = position

        override fun position(newPosition: Long): SeekableByteChannel = apply { position = newPosition }

        override fun size(): Long = view.size

        override fun write(src: ByteBuffer): Int = throw NonWritableChannelException()

        override fun truncate(size: Long): SeekableByteChannel = throw NonWritableChannelException()

        override fun isOpen(): Boolean = channel.isOpen

        override fun close() = channel.close()
    }

    companion object {
        private const val TAG = "OMArchive"

        // See also ArchiveException.toFileSystemOrInterruptedIOException().
        private const val ARCHIVE_ERRNO_MISC = -1

        /** The password takes time on purpose, and the headers are read again for each file. */
        private val plans = LruCache<String, RarDecryptor.Plan>(4)

        private fun passwordException(isWrong: Boolean) = ArchiveException(
            ARCHIVE_ERRNO_MISC, if (isWrong) "Incorrect passphrase" else "Passphrase required for this entry"
        )

        /**
         * [channel], or what it says without its password. [volumes]: where each one starts, and the
         * end. [key] tells this archive, as it is now, from any other. [isForData]: its files will be
         * read, not only listed. When it throws, closing [channel] is for the caller.
         */
        @Throws(IOException::class)
        internal fun open(
            channel: SeekableByteChannel,
            volumes: LongArray,
            passwords: List<String>,
            key: String?,
            isForData: Boolean
        ): Pair<SeekableByteChannel, RarAccess?> {
            val input = ChannelInput(channel)
            val head = ByteArray(8)
            val isRar = input.read(0, head, 0, head.size) > 0 && RarDecryptor.isRar(head)
            val plan = if (isRar) plan(input, volumes, passwords, key) else null
            channel.position(0)
            if (!isRar) return channel to null
            val access = RarAccess(plan, passwords.isNotEmpty())
            return (if (plan != null) ViewChannel(RarDecryptor.View(plan, input, isForData), channel) else channel) to access
        }

        private fun plan(
            input: RarDecryptor.Input,
            volumes: LongArray,
            passwords: List<String>,
            key: String?
        ): RarDecryptor.Plan? {
            if (passwords.isEmpty()) {
                if (RarDecryptor.hasEncryptedNames(input)) throw passwordException(false)
                return null
            }
            val planKey = key?.let { "$it\u0000${passwords.joinToString("\u0000")}" }
            planKey?.let { plans.get(it) }?.let { return it }
            val places = (0 until volumes.size - 1).map { RarDecryptor.Volume(volumes[it], volumes[it + 1]) }
            return try {
                RarDecryptor.plan(input, places, passwords)?.also { plan -> planKey?.let { plans.put(it, plan) } }
            } catch (e: RarDecryptor.PasswordException) {
                throw passwordException(e.isWrong)
            } catch (e: InterruptedIOException) {
                throw e
            } catch (e: Exception) {
                // Damaged, or something else: as it is, libarchive will say what is wrong.
                Log.w(TAG, "RAR with a password not read", e)
                null
            }
        }
    }
}
