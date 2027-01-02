/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive.archiver

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.NonWritableChannelException
import java8.nio.channels.SeekableByteChannel

/** Reads the volumes of a split archive as one file, without joining them on the storage. */
internal object SplitVolumes {
    private const val MAX_CENTRAL_BYTES = 64L * 1024 * 1024
    private const val U32_MAX = 0xFFFFFFFFL

    /**
     * [channels] in order (all closed with the result, or here when it fails). [zipDisks]: volumes
     * .z01, …, .zip, whose offsets are counted inside each volume; the central directory is
     * replaced with one that counts from the first byte, as in a ZIP that was never split.
     */
    @Throws(IOException::class)
    fun join(channels: List<SeekableByteChannel>, zipDisks: Boolean): SeekableByteChannel {
        try {
            val whole = JoinedChannel(channels)
            if (!zipDisks) return whole
            val (start, tail) = joinedCentralDirectory(whole)
            return JoinedChannel(channels, start, tail)
        } catch (e: Throwable) {
            for (channel in channels) runCatching { channel.close() }
            throw e
        }
    }

    /** Where each volume of a [join]ed channel starts, and the end of the last. */
    fun placesOf(channel: SeekableByteChannel): LongArray = (channel as JoinedChannel).places

    private fun bad(what: String) = IOException("Split ZIP: $what")

    private fun u16(b: ByteBuffer, i: Int): Int = b.getShort(i).toInt() and 0xFFFF
    private fun u32(b: ByteBuffer, i: Int): Long = b.getInt(i).toLong() and U32_MAX

    private fun joinedCentralDirectory(whole: JoinedChannel): Pair<Long, ByteArray> {
        val length = whole.size()
        fun at(disk: Long, offset: Long): Long {
            if (disk < 0 || disk >= whole.volumeCount) throw bad("volume ${disk + 1} is missing")
            val position = whole.startOf(disk.toInt()) + offset
            if (offset < 0 || position < 0 || position >= length) throw bad("offset out of the volumes")
            return position
        }
        val tailSize = minOf(length, 22L + 0xFFFF).toInt()
        val tail = whole.readAt(length - tailSize, tailSize)
        val end = (tailSize - 22 downTo 0).firstOrNull { tail.getInt(it) == 0x06054b50 }
            ?: throw bad("no end record (the last volume is missing?)")
        var disks = u16(tail, end + 4) + 1L
        var directoryDisk = u16(tail, end + 6).toLong()
        var entries = u16(tail, end + 10).toLong()
        var directorySize = u32(tail, end + 12)
        var directoryOffset = u32(tail, end + 16)
        if (end >= 20 && tail.getInt(end - 20) == 0x07064b50) {
            val record = whole.readAt(at(u32(tail, end - 16), tail.getLong(end - 12)), 56)
            if (record.getInt(0) != 0x06064b50) throw bad("damaged ZIP64 record")
            disks = u32(record, 16) + 1
            directoryDisk = u32(record, 20)
            entries = record.getLong(32)
            directorySize = record.getLong(40)
            directoryOffset = record.getLong(48)
        }
        if (disks != whole.volumeCount.toLong()) throw bad("it has $disks volumes, ${whole.volumeCount} found")
        if (directorySize !in 0..MAX_CENTRAL_BYTES || entries !in 0..directorySize / 46) {
            throw bad("damaged central directory")
        }
        val start = if (entries == 0L) length - tailSize + end else at(directoryDisk, directoryOffset)
        if (entries > 0 && directorySize > length - start) throw bad("damaged central directory")
        val central = whole.readAt(start, if (entries == 0L) 0 else directorySize.toInt())
        val out = ByteArrayOutputStream(central.capacity() + 98)
        var record = 0
        for (i in 0 until entries) record = joinEntry(central, record, ::at, out)
        val size = out.size().toLong()
        fun little(bytes: Int, fill: ByteBuffer.() -> Unit) =
            out.write(ByteBuffer.allocate(bytes).order(ByteOrder.LITTLE_ENDIAN).apply(fill).array())
        if (entries >= 0xFFFF || start >= U32_MAX) {
            little(76) {
                putInt(0x06064b50).putLong(44).putShort(45).putShort(45).putInt(0).putInt(0)
                putLong(entries).putLong(entries).putLong(size).putLong(start)
                putInt(0x07064b50).putInt(0).putLong(start + size).putInt(1)
            }
        }
        little(22) {
            val count = minOf(entries, 0xFFFF).toShort()
            putInt(0x06054b50).putInt(0).putShort(count).putShort(count)
            putInt(size.toInt()).putInt(minOf(start, U32_MAX).toInt()).putShort(0)
        }
        return start to out.toByteArray()
    }

    /** Copies the entry at [record] of [central] with its offset over the whole; returns the next. */
    private fun joinEntry(central: ByteBuffer, record: Int, at: (Long, Long) -> Long, out: ByteArrayOutputStream): Int {
        if (record + 46 > central.capacity() || central.getInt(record) != 0x02014b50) throw bad("damaged entry")
        val extraStart = record + 46 + u16(central, record + 28)
        val extraEnd = extraStart + u16(central, record + 30)
        val next = extraEnd + u16(central, record + 32)
        if (next > central.capacity()) throw bad("damaged entry")
        val sizes = listOf(u32(central, record + 24), u32(central, record + 20))
        var disk = u16(central, record + 34).toLong()
        var offset = u32(central, record + 42)
        val wide = ByteArrayOutputStream()
        val others = ByteArrayOutputStream()
        val bytes = central.array()
        var field = extraStart
        while (field + 4 <= extraEnd) {
            val fieldEnd = field + 4 + u16(central, field + 2)
            if (fieldEnd > extraEnd) break
            if (u16(central, field) != 1) {
                others.write(bytes, field, fieldEnd - field)
            } else {
                // ZIP64: only the values that did not fit in the entry, in this order.
                var p = field + 4
                fun take(length: Int): Int = p.also { p += length; if (p > fieldEnd) throw bad("damaged ZIP64 field") }
                for (size in sizes) if (size == U32_MAX) wide.write(bytes, take(8), 8)
                if (offset == U32_MAX) offset = central.getLong(take(8))
                if (disk == 0xFFFFL) disk = u32(central, take(4))
            }
            field = fieldEnd
        }
        val position = at(disk, offset)
        val extra = ByteArrayOutputStream()
        if (position >= U32_MAX) {
            wide.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(position).array())
        }
        if (wide.size() > 0) {
            extra.write(byteArrayOf(1, 0, wide.size().toByte(), 0))
            wide.writeTo(extra)
        }
        others.writeTo(extra)
        if (extra.size() > 0xFFFF) throw bad("extra field too long")
        val head = ByteBuffer.wrap(bytes.copyOfRange(record, record + 46)).order(ByteOrder.LITTLE_ENDIAN)
        head.putShort(30, extra.size().toShort()).putShort(34, 0).putInt(42, minOf(position, U32_MAX).toInt())
        out.write(head.array())
        out.write(bytes, record + 46, extraStart - record - 46)
        extra.writeTo(out)
        out.write(bytes, extraEnd, next - extraEnd)
        return next
    }

    /** [channels] one after the other; from [tailStart] on, [tail] instead. */
    private class JoinedChannel(
        private val channels: List<SeekableByteChannel>,
        private val tailStart: Long = Long.MAX_VALUE,
        private val tail: ByteArray? = null
    ) : SeekableByteChannel {
        /** Where each volume starts, and the end of the last. */
        private val starts = LongArray(channels.size + 1).also { starts ->
            channels.forEachIndexed { i, channel -> starts[i + 1] = starts[i] + channel.size() }
        }
        private val length = if (tail != null) tailStart + tail.size else starts.last()
        private var position = 0L
        private var isOpen = true

        val volumeCount: Int
            get() = channels.size

        fun startOf(volume: Int): Long = starts[volume]

        val places: LongArray
            get() = starts

        fun readAt(offset: Long, size: Int): ByteBuffer {
            val buffer = ByteBuffer.allocate(size)
            position = offset
            while (buffer.hasRemaining()) if (read(buffer) < 0) throw EOFException()
            position = 0
            buffer.clear()
            return buffer.order(ByteOrder.LITTLE_ENDIAN)
        }

        override fun read(dst: ByteBuffer): Int {
            if (position >= length) return -1
            if (!dst.hasRemaining()) return 0
            if (position >= tailStart) {
                val from = (position - tailStart).toInt()
                val count = minOf(dst.remaining(), tail!!.size - from)
                dst.put(tail, from, count)
                position += count
                return count
            }
            // The last volume that starts at or before the position (an empty one is skipped).
            var volume = starts.binarySearch(position)
            if (volume < 0) volume = -volume - 2
            while (starts[volume + 1] == starts[volume]) ++volume
            val count = minOf(dst.remaining().toLong(), minOf(starts[volume + 1], tailStart) - position).toInt()
            val limit = dst.limit()
            dst.limit(dst.position() + count)
            val read = try {
                channels[volume].position(position - starts[volume]).read(dst)
            } finally {
                dst.limit(limit)
            }
            if (read <= 0) throw EOFException("A volume got shorter")
            position += read
            return read
        }

        override fun write(src: ByteBuffer): Int = throw NonWritableChannelException()

        override fun position(): Long = position

        override fun position(newPosition: Long): SeekableByteChannel {
            require(newPosition >= 0)
            position = newPosition
            return this
        }

        override fun size(): Long = length

        override fun truncate(size: Long): SeekableByteChannel = throw NonWritableChannelException()

        override fun isOpen(): Boolean = isOpen

        override fun close() {
            isOpen = false
            var error: IOException? = null
            for (channel in channels) {
                try {
                    channel.close()
                } catch (e: IOException) {
                    error = error ?: e
                }
            }
            error?.let { throw it }
        }
    }

    /** [channel] from its position on; closing the stream closes it. */
    class ChannelInputStream(private val channel: SeekableByteChannel) : InputStream() {
        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) == 1) one[0].toInt() and 0xFF else -1
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int =
            if (len == 0) 0 else channel.read(ByteBuffer.wrap(b, off, len))

        override fun skip(n: Long): Long {
            val from = channel.position()
            val to = (from + n.coerceAtLeast(0)).coerceAtMost(channel.size()).coerceAtLeast(from)
            channel.position(to)
            return to - from
        }

        override fun close() = channel.close()
    }
}
