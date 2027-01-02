/*
 * Copyright (c) 2027 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.localsend

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java8.nio.file.DirectoryIteratorException
import java8.nio.file.Files
import java8.nio.file.LinkOption
import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/** What is going to be sent: files of any place the app can read, also of a server or inside a ZIP. */
internal class Chosen(
    /** Of each thing that was chosen: a folder is one. */
    private val names: List<String>,
    val items: List<Sender.Item>,
    val failed: Int,
    val text: String? = null,
    private val paths: Set<Path> = emptySet()
) {
    val title: String get() = names.first() + if (names.size > 1) " (+${names.size - 1})" else ""

    /** More of them, without what was already there. A text goes alone. */
    operator fun plus(other: Chosen): Chosen {
        if (text != null || other.text != null) return other
        val all = items + other.items
        return Chosen(names + other.names, all.take(MAX_FILES), failed + other.failed + maxOf(0, all.size - MAX_FILES), paths = paths + other.paths)
    }

    fun has(path: Path): Boolean = path in paths

    class Counter(private val paths: List<Path>) {
        private val items = ArrayList<Sender.Item>()
        private var failed = 0

        fun count(): Chosen {
            for (path in paths) add(path, name(path), 0)
            return Chosen(paths.map { name(it) }, items, failed, paths = paths.toSet())
        }

        private fun name(path: Path): String = path.fileName?.toString()?.trimEnd('/')?.ifEmpty { null } ?: "files"

        private fun add(path: Path, name: String, depth: Int) {
            if (items.size >= MAX_FILES) {
                ++failed
                return
            }
            try {
                // A link chosen by the person is what it points to; one inside a folder could go round for ever.
                val attributes = if (depth == 0) Files.readAttributes(path, BasicFileAttributes::class.java)
                else Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                when {
                    attributes.isDirectory -> if (depth < 60) {
                        Files.newDirectoryStream(path).use { stream -> for (child in stream) add(child, name + "/" + name(child), depth + 1) }
                    }
                    attributes.isRegularFile -> {
                        val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
                        items += Sender.Item(name, attributes.size(), type ?: "application/octet-stream", attributes.lastModifiedTime().toMillis()) { Files.newInputStream(path) }
                    }
                }
            } catch (e: IOException) {
                ++failed
            } catch (e: DirectoryIteratorException) {
                ++failed
            }
        }
    }

    companion object {
        /** The list goes to the other device in one piece. */
        private const val MAX_FILES = 50_000

        fun text(value: String) = Chosen(listOf(value.trim().lineSequence().first().take(60)), listOf(Sender.message(value)), 0, value)

        /** An installed app: its APK, or all of them in an `.apks` if it is in parts. */
        @Throws(IOException::class)
        fun app(label: String, apks: List<File>): Chosen {
            val item = if (apks.size == 1) {
                val apk = apks.first()
                Sender.Item(Names.clean("$label.apk"), apk.length(), "application/vnd.android.package-archive", 0) { apk.inputStream() }
            } else {
                val zip = StoredZip(apks)
                Sender.Item(Names.clean("$label.apks"), zip.size, "application/octet-stream", 0) { zip.open() }
            }
            return Chosen(listOf(item.name), listOf(item), 0)
        }

        /** What another app left in the clipboard. */
        fun uris(resolver: ContentResolver, uris: List<Uri>): Chosen? {
            val items = uris.mapNotNull { uri ->
                try {
                    var name: String? = null
                    var size = -1L
                    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
                        if (it.moveToFirst()) {
                            name = it.getString(0)
                            if (!it.isNull(1)) size = it.getLong(1)
                        }
                    }
                    if (size < 0) size = resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1
                    if (size < 0) return@mapNotNull null
                    Sender.Item(Names.clean(name ?: uri.lastPathSegment.orEmpty()), size, resolver.getType(uri) ?: "application/octet-stream", 0) {
                        resolver.openInputStream(uri) ?: throw FileNotFoundException(uri.toString())
                    }
                } catch (e: Exception) {
                    // Another app answers: it can be anything.
                    null
                }
            }
            return if (items.isEmpty()) null else Chosen(items.map { it.name }, items, uris.size - items.size)
        }
    }
}
