/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive.archiver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EncryptedSevenZipTest {
    @Test
    fun `reads the lines of the engine`() {
        val file = EncryptedSevenZip.parseEntry("6\t1234\t1700000000000\t33188\t龙/a\tb.txt")
        assertEquals("龙/a\tb.txt", file.name)
        assertEquals(1234, file.size)
        assertEquals(1700000000000, file.lastModifiedTime!!.toMillis())
        assertTrue(file.isEncrypted)
        assertFalse(file.isDirectory)

        val folder = EncryptedSevenZip.parseEntry("1\t0\t0\t0\t龙/")
        assertEquals("龙", folder.name)
        assertTrue(folder.isDirectory)
        assertNull(folder.lastModifiedTime)
    }
}
