/*
 * Copyright (c) 2027 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.localsend

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.SequenceInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Enumeration
import java.util.zip.CRC32

/**
 * Several files as one ZIP that is made while it is read: an app in parts (`.apks`) can take up
 * hundreds of MB, and no copy of it is written. Not compressed, which an APK already is, so its size
 * is known before.
 */
internal class StoredZip(private val files: List<File>) {
    private class Entry(val file: File, val name: ByteArray, val crc: Int, val size: Int, val offset: Int)

    private val entries = ArrayList<Entry>()
    val size: Long

    init {
        var offset = 0L
        val buffer = ByteArray(128 * 1024)
        for (file in files) {
            val crc = CRC32()
            var size = 0L
            file.inputStream().use { input ->
                while (true) {
                    val count = input.read(buffer)
                    if (count == -1) break
                    crc.update(buffer, 0, count)
                    size += count
                }
            }
            val name = file.name.toByteArray()
            if (offset + size > Int.MAX_VALUE) throw IOException("$file: too big")
            entries += Entry(file, name, crc.value.toInt(), size.toInt(), offset.toInt())
            offset += 30 + name.size + size
        }
        size = offset + entries.sumOf { 46 + it.name.size } + 22
    }

    fun open(): InputStream = SequenceInputStream(object : Enumeration<InputStream> {
        private var next = 0

        // The head of each file, the file, and the list of them at the end. Each is opened when its turn comes.
        override fun hasMoreElements() = next <= entries.size * 2

        override fun nextElement(): InputStream {
            val entry = entries.getOrNull(next / 2)
            val isHead = next++ % 2 == 0
            return when {
                entry == null -> ByteArrayInputStream(list())
                isHead -> ByteArrayInputStream(head(entry))
                else -> entry.file.inputStream()
            }
        }
    })

    private fun buffer(size: Int) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

    /** What the head and the list say in the same way: version, names in UTF-8, not compressed, 1980, sum and sizes. */
    private fun ByteBuffer.describe(entry: Entry): ByteBuffer = putShort(10).putShort(0x800).putShort(0).putShort(0).putShort(33)
        .putInt(entry.crc).putInt(entry.size).putInt(entry.size).putShort(entry.name.size.toShort()).putShort(0)

    private fun head(entry: Entry): ByteArray = buffer(30 + entry.name.size).putInt(0x04034b50).describe(entry).put(entry.name).array()

    private fun list(): ByteArray {
        val length = entries.sumOf { 46 + it.name.size }
        val buffer = buffer(length + 22)
        for (entry in entries) {
            buffer.putInt(0x02014b50).putShort(10).describe(entry).putShort(0).putShort(0).putShort(0).putInt(0).putInt(entry.offset).put(entry.name)
        }
        return buffer.putInt(0x06054b50).putShort(0).putShort(0).putShort(entries.size.toShort()).putShort(entries.size.toShort())
            .putInt(length).putInt((size - length - 22).toInt()).putShort(0).array()
    }
}
