/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.content.Context
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.file.formatBinaryFileSize
import me.zhanghai.android.files.util.getQuantityString

/**
 * The size of the selected files with what their folders hold, for the selection bar and the
 * long-press menu. The folders of the phone are measured in the background by [stats], as in the
 * list; [onChanged] tells when there is more to show. The ones of servers and archives, and the
 * ones that cannot be read, are only counted.
 */
class SelectionSize(
    private val stats: FolderStats = LocalFolderStats.stats,
    private val onChanged: () -> Unit
) {
    class Item(val bytes: Long, val isFolder: Boolean, /** Null when it is not measured. */ val path: String?, val modified: Long)

    /** [bytes] is what is known: [unmeasured] of the [folders] are not in it. */
    data class Total(val bytes: Long, val folders: Int, val unmeasured: Int, val isPending: Boolean)

    private class Folder(val modified: Long) {
        var isKnown = false
        var bytes: Long? = null
    }

    private val measured = HashMap<String, Folder>()

    fun totalOf(files: Iterable<FileItem>): Total = total(files.map { file ->
        val attributes = file.attributes
        val isFolder = attributes.isDirectory
        Item(
            if (isFolder) 0 else attributes.size().coerceAtLeast(0), isFolder,
            if (isFolder && LocalFolderStats.isMeasured(file)) file.path.toString() else null,
            if (isFolder) attributes.lastModifiedTime().toMillis() else 0
        )
    })

    /** Measures the folders that are new in [items] and lets go the ones that left. */
    fun total(items: List<Item>): Total {
        val paths = items.mapNotNullTo(HashSet()) { it.path }
        for (path in measured.keys.filter { it !in paths }) forget(path)
        var bytes = 0L
        var folders = 0
        var unmeasured = 0
        var isPending = false
        for (item in items) {
            bytes += item.bytes
            if (!item.isFolder) continue
            folders++
            val folder = item.path?.let { folderOf(it, item.modified) }
            val size = folder?.bytes
            when {
                folder != null && !folder.isKnown -> isPending = true
                size == null -> unmeasured++
                else -> bytes += size
            }
        }
        return Total(bytes, folders, unmeasured, isPending)
    }

    fun cancel() {
        for (path in measured.keys.toList()) forget(path)
    }

    private fun folderOf(path: String, modified: Long): Folder {
        measured[path]?.let { if (it.modified == modified) return it }
        val folder = Folder(modified)
        measured[path] = folder
        stats.request(this, path, modified) { if (read(path, folder)) onChanged() }
        read(path, folder)
        return folder
    }

    private fun read(path: String, folder: Folder): Boolean {
        if (measured[path] !== folder || !stats.isMeasured(path)) return false
        folder.isKnown = true
        folder.bytes = stats.get(path)?.bytes
        return true
    }

    private fun forget(path: String) {
        measured.remove(path)
        stats.cancel(this, path)
    }

    companion object {
        fun format(context: Context, total: Total): String {
            val size = formatBinaryFileSize(total.bytes)
            if (total.folders == 0) return size
            val folders = context.getQuantityString(R.plurals.om_selected_folders, total.folders, total.folders)
            return when {
                total.isPending && total.bytes == 0L -> "${context.getString(R.string.om_prop_calculating)} · $folders"
                total.isPending -> "$size… · $folders"
                total.unmeasured == 0 -> "$size · $folders"
                // "0 B" would say that they are empty.
                total.bytes == 0L -> folders
                else -> context.getQuantityString(
                    R.plurals.om_selected_size_folders, total.unmeasured, size, total.unmeasured
                )
            }
        }
    }
}
