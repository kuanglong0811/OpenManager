/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.music

import java.io.File

/** The lyrics that were found, for when there is no connection. The oldest ones make room. */
internal class LyricsFiles(private val dir: File) {
    fun get(id: String): String? = fileOf(id)?.takeIf { it.isFile }?.readText()

    fun put(id: String, text: String) {
        val file = fileOf(id) ?: return
        if (!dir.isDirectory && !dir.mkdirs()) return
        file.writeText(text)
        val all = dir.listFiles().orEmpty()
        if (all.size > MAX) for (old in all.sortedBy { it.lastModified() }.take(MAX / 10)) old.delete()
    }

    private fun fileOf(id: String): File? = if (ID.matches(id)) File(dir, "$id.lrc") else null

    companion object {
        private const val MAX = 1000
        private val ID = Regex("[A-Za-z0-9_-]{1,64}")
    }
}
