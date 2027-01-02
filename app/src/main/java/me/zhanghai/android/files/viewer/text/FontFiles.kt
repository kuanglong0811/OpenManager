/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import android.graphics.Typeface
import android.os.Build
import java8.nio.file.Path
import me.zhanghai.android.files.provider.common.newInputStream
import java.io.File

/** The .ttf or .otf that the user chooses for the editor or the terminal. */
object FontFiles {
    private const val MAX_FONT_BYTES = 32L * 1024 * 1024

    /** Copies [path] to [target], in the app's files, once it reads as a font. Not for the main thread. */
    fun copy(path: Path, target: File): Boolean {
        val temp = File(target.parentFile, target.name + ".tmp")
        return try {
            path.newInputStream().use { input ->
                temp.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        // No font is this big; a wrong pick must not fill the storage.
                        if (total > MAX_FONT_BYTES) return false
                        output.write(buffer, 0, read)
                    }
                }
            }
            val valid = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Typeface.Builder(temp).build() != null
            } else {
                runCatching { Typeface.createFromFile(temp) }.isSuccess
            }
            valid && temp.renameTo(target)
        } catch (e: Exception) {
            false
        } finally {
            temp.delete()
        }
    }
}
