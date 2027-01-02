/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

import android.os.SystemClock
import java8.nio.file.FileVisitResult
import java8.nio.file.FileVisitor
import java8.nio.file.Files
import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import java.io.IOException

/** What is in a folder: itself is not counted. */
data class FolderCount(val folders: Long = 0, val files: Long = 0, val bytes: Long = 0) {
    operator fun plus(other: FolderCount): FolderCount =
        FolderCount(folders + other.folders, files + other.files, bytes + other.bytes)

    companion object {
        private const val PROGRESS_INTERVAL_MS = 150L

        /**
         * Blocking: natively when the folder is local, file by file otherwise. What cannot be read
         * is left out. [onProgress] gets what there is so far; false stops, with what was counted.
         */
        fun of(directory: Path, onProgress: (FolderCount) -> Boolean): FolderCount {
            NativeWalk.dirSize(directory) { files, folders, bytes ->
                onProgress(FolderCount(folders, files, bytes))
            }?.let { return FolderCount(it[1], it[0], it[2]) }
            var count = FolderCount()
            var lastMs = 0L
            fun next(): FileVisitResult {
                val now = SystemClock.elapsedRealtime()
                if (now - lastMs < PROGRESS_INTERVAL_MS) return FileVisitResult.CONTINUE
                lastMs = now
                return if (onProgress(count)) FileVisitResult.CONTINUE else FileVisitResult.TERMINATE
            }
            try {
                Files.walkFileTree(directory, object : FileVisitor<Path> {
                    override fun preVisitDirectory(visited: Path, attributes: BasicFileAttributes): FileVisitResult {
                        if (visited != directory) count += FolderCount(folders = 1)
                        return next()
                    }

                    override fun visitFile(visited: Path, attributes: BasicFileAttributes): FileVisitResult {
                        count += FolderCount(files = 1, bytes = attributes.size().coerceAtLeast(0))
                        return next()
                    }

                    override fun visitFileFailed(visited: Path, error: IOException): FileVisitResult =
                        FileVisitResult.CONTINUE

                    override fun postVisitDirectory(visited: Path, error: IOException?): FileVisitResult =
                        FileVisitResult.CONTINUE
                })
            } catch (_: Exception) {
                // What was counted stays: a folder may go away meanwhile.
            }
            return count
        }
    }
}
