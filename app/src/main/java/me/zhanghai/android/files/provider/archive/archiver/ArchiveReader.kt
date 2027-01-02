/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive.archiver

import android.content.Context
import android.content.res.Resources
import android.os.Build
import android.system.OsConstants
import android.util.LruCache
import androidx.core.os.ConfigurationCompat
import androidx.preference.PreferenceManager
import java8.nio.channels.SeekableByteChannel
import java8.nio.charset.StandardCharsets
import java8.nio.file.FileSystemException
import java8.nio.file.Path
import java8.nio.file.attribute.FileTime
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.provider.archive.ArchiveSecurityException
import me.zhanghai.android.files.provider.archive.isArchivePath
import me.zhanghai.android.files.provider.archive.isFinalArchiveError
import me.zhanghai.android.files.provider.common.DelegateForceableSeekableByteChannel
import me.zhanghai.android.files.provider.common.DelegateInputStream
import me.zhanghai.android.files.provider.common.DelegateNonForceableSeekableByteChannel
import me.zhanghai.android.files.provider.common.ForceableChannel
import me.zhanghai.android.files.provider.common.PosixFileMode
import me.zhanghai.android.files.provider.common.PosixFileType
import me.zhanghai.android.files.provider.common.getLastModifiedTime
import me.zhanghai.android.files.provider.common.isRegularFile
import me.zhanghai.android.files.provider.common.newByteChannel
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.common.size
import me.zhanghai.android.files.provider.root.isRunningAsRoot
import me.zhanghai.android.files.provider.root.rootContext
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.valueCompat
import me.zhanghai.android.libarchive.ArchiveException
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.nio.charset.Charset
import java.util.Locale

object ArchiveReader {
    /** What an archive is read from: its file, or all the volumes of a split one. */
    private class Source(val file: Path, volumes: SplitNames.Volumes?) {
        val isSplit = volumes != null
        private val isZipDisks = volumes?.kind == SplitNames.Kind.ZIP_DISKS
        val files: List<Path> = volumes?.names?.map { file.resolveSibling(it) } ?: listOf(file)

        @Throws(IOException::class)
        fun newByteChannel(): SeekableByteChannel {
            if (!isSplit) return file.newByteChannel()
            val channels = mutableListOf<SeekableByteChannel>()
            try {
                files.mapTo(channels) { it.newByteChannel() }
            } catch (e: Throwable) {
                for (channel in channels) runCatching { channel.close() }
                throw e
            }
            return SplitVolumes.join(channels, isZipDisks)
        }

        /** To read it with libarchive, which does not decrypt RAR: what it gives is without its password. */
        @Throws(IOException::class)
        fun open(passwords: List<String>, isForData: Boolean): Pair<SeekableByteChannel, RarAccess?> {
            val source = newByteChannel()
            val channel = CacheSizeSeekableByteChannel(source)
            try {
                val volumes = if (isSplit) SplitVolumes.placesOf(source) else longArrayOf(0, channel.size())
                return RarAccess.open(channel, volumes, passwords, charsetKey(this), isForData)
            } catch (e: Throwable) {
                runCatching { channel.close() }
                throw e
            }
        }

        /** As [open], for what cannot be read at any place of it. */
        @Throws(IOException::class)
        fun openStream(passwords: List<String>, isForData: Boolean): Pair<InputStream, RarAccess?> {
            val (channel, rar) = try {
                open(passwords, isForData)
            } catch (e: Exception) {
                if (e.isFinalArchiveError) throw e
                return newInputStream() to null
            }
            if (rar != null) return SplitVolumes.ChannelInputStream(channel) to rar
            runCatching { channel.close() }
            return newInputStream() to null
        }

        @Throws(IOException::class)
        private fun newInputStream(): InputStream =
            if (isSplit) SplitVolumes.ChannelInputStream(newByteChannel()) else file.newInputStream()

        /** [error] with what the user can check: how many volumes there are and which is the last. */
        fun describe(error: Exception): Exception {
            if (!isSplit || error is InterruptedIOException || error is ArchiveSecurityException) return error
            val code = (error as? ArchiveException)?.code
            if (code == OsConstants.EINTR || error.message.orEmpty().contains("passphrase", true)) return error
            val hint = context.resources.getQuantityString(
                R.plurals.om_archive_volumes_hint_format, files.size, files.size, files.last().fileName.toString()
            )
            return FileSystemException(file.toString(), null, listOfNotNull(error.message, hint).joinToString("\n"))
                .apply { initCause(error) }
        }
    }

    /** Without its last volume an archive may open and only fail halfway through a file. */
    private class SplitEntryInputStream(input: InputStream, private val source: Source) : DelegateInputStream(input) {
        override fun read(): Int = described { super.read() }

        override fun read(b: ByteArray): Int = described { super.read(b) }

        override fun read(b: ByteArray, off: Int, len: Int): Int = described { super.read(b, off, len) }

        override fun skip(n: Long): Long = described { super.skip(n) }

        private inline fun <T> described(block: () -> T): T =
            try {
                block()
            } catch (e: ArchiveException) {
                throw source.describe(e)
            }
    }

    private val context: Context
        get() = if (isRunningAsRoot) rootContext else application

    /** Fails when a volume before the last one that exists is missing. */
    @Throws(IOException::class)
    private fun sourceOf(file: Path): Source {
        val name = file.fileName?.toString()
        // The unpacked copy of an archive inside another one has no volumes next to it.
        if (name == null || file.isArchivePath) return Source(file, null)
        val volumes = SplitNames.volumes(name) { file.resolveSibling(it).isRegularFile() }
        volumes?.missing?.let {
            throw FileSystemException(
                file.toString(), null, context.getString(R.string.om_archive_volume_missing_format, it)
            )
        }
        return Source(file, volumes)
    }

    @Throws(IOException::class)
    fun readEntries(
        file: Path,
        passwords: List<String>,
        rootPath: Path
    ): Pair<Map<Path, ReadArchive.Entry>, Map<Path, List<Path>>> {
        val entries = mutableMapOf<Path, ReadArchive.Entry>()
        val rawEntries = readEntries(file, passwords)
        val singleFileName = singleFileName(file.fileName?.toString(), rawEntries)
        for (entry in rawEntries) {
            // Only the path changes: the entry keeps the name that finds it in the archive.
            var path = rootPath.resolve(singleFileName ?: entry.name)
            // Normalize an absolute path to prevent path traversal attack.
            if (!path.isAbsolute) {
                // TODO: Will this actually happen?
                throw AssertionError("Path must be absolute: $path")
            }
            if (path.nameCount > 0) {
                path = path.normalize()
                if (path.nameCount == 0) {
                    // Don't allow a path to become the root path only after normalization.
                    continue
                }
            } else {
                if (!entry.isDirectory) {
                    // Ignore a root path that's not a directory
                    continue
                }
            }
            val first = entries.getOrPut(path) { entry }
            if (first !== entry) first.hasNamesake = true
        }
        entries.getOrPut(rootPath) { createDirectoryEntry("") }
        val tree = mutableMapOf<Path, MutableList<Path>>()
        tree[rootPath] = mutableListOf()
        val implicit = mutableSetOf<Path>()
        val paths = entries.keys.toList()
        for (path in paths) {
            var path = path
            while (true) {
                val parentPath = path.parent ?: break
                val entry = entries[path]!!
                if (entry.isDirectory) {
                    tree.getOrPut(path) { mutableListOf() }
                }
                tree.getOrPut(parentPath) { mutableListOf() }.add(path)
                if (entries.containsKey(parentPath)) {
                    break
                }
                entries[parentPath] = createDirectoryEntry(parentPath.toString())
                implicit.add(parentPath)
                path = parentPath
            }
        }
        // A folder the archive has no entry for (APKEditor writes none) showed 1970: it takes the
        // time of its newest entry, as 7-Zip and MT Manager show it. filter, not `- rootPath`: a
        // Path is an Iterable, so minus would iterate its names (ArchivePath does not support it).
        val times = newestChildTimes(implicit.filter { it != rootPath }, { it.nameCount }, { tree[it] }) {
            entries[it]?.lastModifiedTime
        }
        for ((path, time) in times) {
            entries[path] = ReadArchive.Entry(
                entries[path]!!.name, false, time, null, null, PosixFileType.DIRECTORY, 0, null,
                null, PosixFileMode.DIRECTORY_DEFAULT, null
            )
        }
        return entries to tree
    }

    /**
     * The newest time among the children of each of [directories], deepest first so a folder
     * inside another counts with the time it just got. Folders with no dated child are left out.
     */
    internal fun <K> newestChildTimes(
        directories: Collection<K>,
        depth: (K) -> Int,
        children: (K) -> List<K>?,
        time: (K) -> FileTime?
    ): Map<K, FileTime> {
        val result = mutableMapOf<K, FileTime>()
        for (directory in directories.sortedByDescending(depth)) {
            // By millis: retrofile's FileTime.compareTo throws UnsupportedOperationException.
            val newest = children(directory).orEmpty().mapNotNull { result[it] ?: time(it) }
                .maxByOrNull { it.toMillis() } ?: continue
            result[directory] = newest
        }
        return result
    }

    private fun createDirectoryEntry(name: String): ReadArchive.Entry {
        require(!name.endsWith("/")) { "name $name should not end with a slash" }
        return ReadArchive.Entry(
            name, false, null, null, null, PosixFileType.DIRECTORY, 0, null, null,
            PosixFileMode.DIRECTORY_DEFAULT, null
        )
    }

    @Throws(IOException::class)
    private fun readEntries(file: Path, passwords: List<String>): List<ReadArchive.Entry> =
        withGzipOriginalSize(file, readEntriesUnsized(file, passwords))

    /**
     * A bare .gz holds one file and libarchive cannot know its size without decompressing it all,
     * so it showed 0 B (user report). Gzip keeps the original size modulo 4 GiB in its last four
     * bytes (ISIZE): that, lifted by 4 GiB steps until it is at least the compressed size.
     */
    private fun withGzipOriginalSize(file: Path, entries: List<ReadArchive.Entry>): List<ReadArchive.Entry> {
        val entry = entries.singleOrNull() ?: return entries
        if (entry.isDirectory || entry.size > 0) return entries
        val name = file.fileName?.toString()?.lowercase() ?: return entries
        if (!name.endsWith(".gz") || name.endsWith(".tar.gz")) return entries
        val size = try {
            file.newByteChannel().use { channel ->
                val compressed = channel.size()
                if (compressed < 18) return entries
                val buffer = java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                channel.position(compressed - 4)
                while (buffer.hasRemaining()) {
                    if (channel.read(buffer) < 0) return entries
                }
                buffer.flip()
                gzipOriginalSize(buffer.int.toLong() and 0xFFFFFFFFL, compressed)
            }
        } catch (e: Exception) {
            return entries
        }
        return listOf(
            ReadArchive.Entry(
                entry.name, entry.isEncrypted, entry.lastModifiedTime, entry.lastAccessTime,
                entry.creationTime, entry.type, size, entry.owner, entry.group, entry.mode,
                entry.symbolicLinkTarget
            ).also { it.nameCharset = entry.nameCharset }
        )
    }

    /** [isize] is the size modulo 2^32; the real size is never below the compressed size minus
     *  the gzip header and trailer. */
    internal fun gzipOriginalSize(isize: Long, compressedSize: Long): Long {
        var size = isize
        val floor = compressedSize - 64
        while (size < floor) size += 1L shl 32
        return size
    }

    internal fun isRawSingleDataFallback(entries: List<ReadArchive.Entry>): Boolean =
        entries.size == 1 &&
            entries[0].name == "data" &&
            entries[0].size == 0L &&
            entries[0].lastModifiedTime == null &&
            !entries[0].isDirectory

    /** What to call the only file of an "a.txt.xz", which libarchive names "data"; null otherwise. */
    internal fun singleFileName(archiveName: String?, entries: List<ReadArchive.Entry>): String? {
        val entry = entries.singleOrNull() ?: return null
        if (archiveName == null || entry.isDirectory || entry.name != "data") return null
        return ArchiveFormat.singleFileName(archiveName)
    }

    private fun readEntriesUnsized(file: Path, passwords: List<String>): List<ReadArchive.Entry> {
        val source = sourceOf(file)
        return try {
            withDetectedNames(source, readEntriesUnsized(source, passwords))
        } catch (e: Exception) {
            throw source.describe(e)
        }
    }

    /** What names that aren't UTF-8 turned out to be in, by archive: see [nameCharsetOf]. */
    private val detectedCharsets = LruCache<String, Charset>(16)

    private fun charsetKey(source: Source): String? =
        try {
            source.files.joinToString("|") { "$it:${it.size()}:${it.getLastModifiedTime().toMillis()}" }
        } catch (e: Exception) {
            null
        }

    /**
     * Windows in Chinese, Japanese, Russian... writes the names of a ZIP in its own encoding, and
     * nothing in the archive tells which (#50). It's told from all of its names together, unless
     * the user has set one other than UTF-8.
     */
    private fun withDetectedNames(source: Source, entries: List<ReadArchive.Entry>): List<ReadArchive.Entry> {
        if (archiveFileNameCharset != StandardCharsets.UTF_8) return entries
        val rawNames = entries.mapNotNull { it.rawName }
        if (rawNames.isEmpty()) return entries
        val charset = ArchiveNameCharsets.detect(rawNames, systemLocale) ?: return entries
        charsetKey(source)?.let { detectedCharsets.put(it, charset) }
        return entries.map { it.withNameCharset(charset) }
    }

    /** The charset for reading [source] again with the same names as in its list. */
    private fun nameCharsetOf(source: Source, passwords: List<String>): Charset {
        val charset = archiveFileNameCharset
        if (charset != StandardCharsets.UTF_8) return charset
        charsetKey(source)?.let { detectedCharsets.get(it) }?.let { return it }
        return try {
            withDetectedNames(source, readEntriesUnsized(source, passwords))
                .firstNotNullOfOrNull { it.nameCharset } ?: charset
        } catch (e: Exception) {
            // Reading it again will say what is wrong.
            charset
        }
    }

    /** Not that of the app, which the user can change: the root service would not know it. */
    private val systemLocale: Locale
        get() = ConfigurationCompat.getLocales(Resources.getSystem().configuration)[0] ?: Locale.getDefault()

    private fun readEntriesUnsized(source: Source, passwords: List<String>): List<ReadArchive.Entry> {
        val file = source.file
        val charset = archiveFileNameCharset
        return try {
            val (archive, closeable) = openArchive(source, passwords, isForData = false)
            closeable.use {
                buildList {
                    while (true) {
                        this += archive.readEntry(charset) ?: break
                    }
                }
            }.let { entries ->
                if (isRawSingleDataFallback(entries)) {
                    PeArchiveReader.readEntries(file)?.takeIf { it.isNotEmpty() } ?: entries
                } else {
                    entries
                }
            }
        } catch (e: Exception) {
            if (e.isFinalArchiveError) throw e
            // Nothing below reads a 7z: in order it only ends in "Seek error", whatever is wrong.
            if (EncryptedSevenZip.isSevenZip(source.files.first())) return readSevenZipEntries(source, passwords, e)
            // If reading entries failed (for example, channel mode opened, but readEntry failed
            // due to central directory seek issues, Zip64 seek incompatibility, or an appended OTA/ROM
            // signature block), fall back to pure sequential streaming mode to read the entries.
            try {
                tryReadingEntriesViaStream(source, passwords, charset).let { entries ->
                    if (isRawSingleDataFallback(entries)) {
                        PeArchiveReader.readEntries(file)?.takeIf { it.isNotEmpty() } ?: entries
                    } else {
                        entries
                    }
                }
            } catch (streamError: Exception) {
                if (streamError.isFinalArchiveError) throw streamError
                if (source.isSplit) throw e
                // If libarchive failed completely on secondary storage (e.g. MicroSD/USB),
                // fall back to Android's built-in ZipFile / ZipInputStream engine for ZIP/APK/JAR formats.
                try {
                    tryReadingEntriesViaZip(file, charset, streamError)
                } catch (zipError: Exception) {
                    PeArchiveReader.readEntries(file)?.takeIf { it.isNotEmpty() } ?: throw zipError
                }
            }
        }
    }

    /** [error]: what libarchive says, which does not decrypt the list of a 7z. */
    private fun readSevenZipEntries(
        source: Source,
        passwords: List<String>,
        error: Exception
    ): List<ReadArchive.Entry> {
        if (EncryptedSevenZip.canRead(source.file)) return EncryptedSevenZip.readEntries(source.file, passwords)
        throw encryptedSevenZipError(source, error)
    }

    /** One that is not on the phone cannot be decrypted from there. */
    private fun encryptedSevenZipError(source: Source, error: Exception): Exception =
        if (error.message.orEmpty().contains("encrypted", ignoreCase = true)) {
            FileSystemException(source.file.toString(), null, context.getString(R.string.om_archive_7z_encrypted_remote))
                .apply { initCause(error) }
        } else {
            error
        }

    private fun tryReadingEntriesViaStream(
        source: Source,
        passwords: List<String>,
        charset: Charset
    ): List<ReadArchive.Entry> {
        val (inputStream, rar) = source.openStream(passwords, isForData = false)
        val archive = try {
            ReadArchive(inputStream, passwords, rar)
        } catch (e: Throwable) {
            runCatching { inputStream.close() }
            throw e
        }
        return ArchiveCloseable(archive, inputStream).use {
            buildList {
                while (true) {
                    this += archive.readEntry(charset) ?: break
                }
            }
        }
    }

    private fun tryReadingEntriesViaZip(
        file: Path,
        charset: Charset,
        originalException: Exception
    ): List<ReadArchive.Entry> {
        val fileName = file.fileName?.toString()?.lowercase() ?: ""
        val isLikelyZip = fileName.endsWith(".zip") || fileName.endsWith(".apk") ||
            fileName.endsWith(".jar") || fileName.endsWith(".kmz") || fileName.endsWith(".xpi")

        val javaFile = try { file.toFile() } catch (_: Throwable) { null }
        if (javaFile != null && javaFile.exists() && javaFile.canRead()) {
            try {
                java.util.zip.ZipFile(javaFile, charset).use { zipFile ->
                    val entries = zipFile.entries()
                    return buildList {
                        while (entries.hasMoreElements()) {
                            val ze = entries.nextElement()
                            val isDir = ze.isDirectory
                            val size = if (ze.size >= 0) ze.size else 0L
                            val mtime = if (ze.time >= 0) {
                                FileTime.fromMillis(ze.time)
                            } else {
                                null
                            }
                            this += ReadArchive.Entry(
                                ze.name,
                                false,
                                mtime,
                                null,
                                null,
                                if (isDir) PosixFileType.DIRECTORY else PosixFileType.REGULAR_FILE,
                                size,
                                null,
                                null,
                                if (isDir) PosixFileMode.DIRECTORY_DEFAULT else PosixFileMode.FILE_DEFAULT,
                                null
                            )
                        }
                    }
                }
            } catch (zipError: Exception) {
                originalException.addSuppressed(zipError)
            }
        }

        if (isLikelyZip) {
            try {
                file.newInputStream().use { rawIn ->
                    java.util.zip.ZipInputStream(rawIn, charset).use { zipIn ->
                        return buildList {
                            while (true) {
                                val ze = zipIn.nextEntry ?: break
                                val isDir = ze.isDirectory
                                val size = if (ze.size >= 0) ze.size else 0L
                                val mtime = if (ze.time >= 0) {
                                    FileTime.fromMillis(ze.time)
                                } else {
                                    null
                                }
                                this += ReadArchive.Entry(
                                    ze.name,
                                    false,
                                    mtime,
                                    null,
                                    null,
                                    if (isDir) PosixFileType.DIRECTORY else PosixFileType.REGULAR_FILE,
                                    size,
                                    null,
                                    null,
                                    if (isDir) PosixFileMode.DIRECTORY_DEFAULT else PosixFileMode.FILE_DEFAULT,
                                    null
                                )
                                zipIn.closeEntry()
                            }
                        }
                    }
                }
            } catch (streamError: Exception) {
                originalException.addSuppressed(streamError)
            }
        }

        if (originalException is IOException) throw originalException
        throw IOException(originalException)
    }

    @Throws(IOException::class)
    fun newInputStream(file: Path, passwords: List<String>, entry: ReadArchive.Entry): InputStream? {
        val source = sourceOf(file)
        val charset = entry.nameCharset ?: archiveFileNameCharset
        openIndexedZipEntry(source, entry, charset)?.let { return it }
        if (entry.isEncrypted && EncryptedSevenZip.isSevenZip(source.files.first())) {
            if (EncryptedSevenZip.canRead(file)) return EncryptedSevenZip.newInputStream(file, passwords, entry)
            throw FileSystemException(file.toString(), null, context.getString(R.string.om_archive_7z_encrypted_remote))
        }
        val stream = try {
            openEntryInputStream(source, passwords, entry, charset, forceStreamMode = false)
        } catch (e: Exception) {
            if (e.isFinalArchiveError) throw e
            try {
                openEntryInputStream(source, passwords, entry, charset, forceStreamMode = true)
            } catch (e2: Exception) {
                if (e2.isFinalArchiveError) throw e2
                if (source.isSplit) throw source.describe(e)
                openEntryInputStreamViaZip(file, entry, charset)
                    ?: PeArchiveReader.openEntryInputStream(file, entry.name)
                    ?: throw e
            }
        }
        if (stream != null && source.isSplit) return SplitEntryInputStream(stream, source)
        return stream ?: PeArchiveReader.openEntryInputStream(file, entry.name)
    }

    private fun openIndexedZipEntry(
        source: Source,
        entry: ReadArchive.Entry,
        charset: Charset
    ): InputStream? {
        // Android 6 has neither ZIP64 nor other charsets in its ZipFile.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return null
        if (source.isSplit || entry.isEncrypted || entry.isSymbolicLink || entry.hasNamesake) return null
        val file = try { source.file.toFile() } catch (_: UnsupportedOperationException) { return null }
        return IndexedZipEntry.open(file, entry.name, entry.size, charset)
    }

    private fun openEntryInputStreamViaZip(
        file: Path,
        entry: ReadArchive.Entry,
        charset: Charset
    ): InputStream? {
        val javaFile = try { file.toFile() } catch (_: Throwable) { null }
        if (javaFile != null && javaFile.exists() && javaFile.canRead()) {
            var zip: java.util.zip.ZipFile? = null
            var ownershipTransferred = false
            try {
                zip = java.util.zip.ZipFile(javaFile, charset)
                val ze = zip.getEntry(entry.name)
                if (ze != null) {
                    val rawIn = zip.getInputStream(ze)
                    val ownedZip = zip
                    ownershipTransferred = true
                    return object : InputStream() {
                        override fun read(): Int = rawIn.read()
                        override fun read(b: ByteArray, off: Int, len: Int): Int = rawIn.read(b, off, len)
                        override fun available(): Int = rawIn.available()
                        override fun skip(n: Long): Long = rawIn.skip(n)
                        override fun close() {
                            try { rawIn.close() } finally { ownedZip.close() }
                        }
                    }
                }
            } catch (_: Throwable) {
            } finally {
                if (!ownershipTransferred) {
                    try { zip?.close() } catch (_: Throwable) {}
                }
            }
        }
        return null
    }

    /**
     * Reads the whole archive once, from its first entry to its last. [newInputStream] opens it
     * again for each entry: with formats that have no index (RAR), taking all of them out like
     * that reads the beginning as many times as there are files.
     */
    @Throws(IOException::class)
    fun readSequentially(
        file: Path,
        passwords: List<String>,
        visit: (ReadArchive.Entry, InputStream) -> Unit
    ) {
        val source = sourceOf(file)
        val charset = nameCharsetOf(source, passwords)
        val (archive, closeable) = openArchive(source, passwords, isForData = true)
        closeable.use {
            while (true) {
                val entry = archive.readEntry(charset) ?: break
                visit(entry, archive.newDataInputStream())
            }
        }
    }

    /** The archive open at its first entry, for a [ForwardEntryReader]. */
    @Throws(IOException::class)
    internal fun openForward(file: Path, passwords: List<String>): ForwardEntryReader.Source {
        val source = sourceOf(file)
        val charset = nameCharsetOf(source, passwords)
        val (archive, closeable) = openArchive(source, passwords, isForData = true)
        return object : ForwardEntryReader.Source {
            override fun next(): String? = archive.readEntry(charset)?.name

            override fun data(): InputStream = archive.newDataInputStream()

            override fun close() = closeable.close()
        }
    }

    /** The entries as the archive has them, in its order. */
    @Throws(IOException::class)
    fun listEntries(file: Path, passwords: List<String>): List<ReadArchive.Entry> =
        readEntriesUnsized(file, passwords)

    /** Says which volume of a split archive is missing, before anything is written. */
    @Throws(IOException::class)
    fun checkVolumes(file: Path) {
        sourceOf(file)
    }

    /** [error] with how many volumes there are, when [file] is a split archive. */
    fun describe(file: Path, error: IOException): IOException =
        try { sourceOf(file).describe(error) as? IOException ?: error } catch (e: IOException) { e }

    /** Whether [file] is one of the volumes of a split archive. */
    fun isSplit(file: Path): Boolean = try { sourceOf(file).isSplit } catch (e: IOException) { true }

    private fun openEntryInputStream(
        source: Source,
        passwords: List<String>,
        entry: ReadArchive.Entry,
        charset: Charset,
        forceStreamMode: Boolean
    ): InputStream? {
        val (archive, closeable) = if (forceStreamMode) {
            val (inputStream, rar) = source.openStream(passwords, isForData = true)
            var successful = false
            try {
                val archive = ReadArchive(inputStream, passwords, rar)
                successful = true
                archive to ArchiveCloseable(archive, inputStream)
            } finally {
                if (!successful) {
                    try { inputStream.close() } catch (_: Throwable) {}
                }
            }
        } else {
            openArchive(source, passwords, isForData = true)
        }
        var successful = false
        return try {
            while (true) {
                val currentEntry = archive.readEntry(charset) ?: break
                if (currentEntry.name != entry.name) {
                    continue
                }
                successful = true
                break
            }
            if (successful) {
                CloseableInputStream(archive.newDataInputStream(), closeable)
            } else {
                null
            }
        } finally {
            if (!successful) {
                try { closeable.close() } catch (_: Throwable) {}
            }
        }
    }

    @Throws(IOException::class)
    private fun openArchive(
        source: Source,
        passwords: List<String>,
        isForData: Boolean
    ): Pair<ReadArchive, ArchiveCloseable> {
        // RAR5: reject damaged or tampered headers before the native reader sees them (defense in
        // depth for CVE-2026-14164, already fixed in the bundled libarchive).
        for (file in source.files) try {
            val headerBytes = ByteArray(8)
            val bytesRead = file.newInputStream().use { it.read(headerBytes) }
            if (bytesRead >= 8 && ArchiveSecuritySanitizer.isRar5Header(headerBytes)) {
                val validation = file.newInputStream().use { ArchiveSecuritySanitizer.validateRar5(it) }
                if (validation is ArchiveSecuritySanitizer.Rar5ValidationResult.Corrupt) {
                    ArchiveSecurityPreferences.recordCve2026_14164Blocked()
                    android.util.Log.w("OMArchive", "RAR5 rejected: ${validation.reason}")
                    throw me.zhanghai.android.files.provider.archive.ArchiveSecurityException(
                        file,
                        damagedRarMessage(),
                        "CVE-2026-14164"
                    )
                }
            }
        } catch (e: me.zhanghai.android.files.provider.archive.ArchiveSecurityException) {
            throw e
        } catch (e: InterruptedIOException) {
            throw e
        } catch (_: Throwable) {}

        val opened = try {
            source.open(passwords, isForData)
        } catch (e: Throwable) {
            if (e.isFinalArchiveError) throw e
            null
        }
        if (opened != null) {
            val (channel, rar) = opened
            var successful = false
            try {
                val archive = ReadArchive(channel, passwords, rar)
                successful = true
                return archive to ArchiveCloseable(archive, channel)
            } catch (e: Throwable) {
                if (e.isFinalArchiveError) throw e
                // If opening via SeekableByteChannel fails (e.g. invalid central directory,
                // SD card seek error, or unsupported seek format), cleanly fall back to streaming InputStream.
            } finally {
                if (!successful) {
                    try { channel.close() } catch (_: Throwable) {}
                }
            }
        }
        val (inputStream, rar) = source.openStream(passwords, isForData)
        var successful = false
        try {
            val archive = ReadArchive(inputStream, passwords, rar)
            successful = true
            return archive to ArchiveCloseable(archive, inputStream)
        } finally {
            if (!successful) {
                try { inputStream.close() } catch (_: Throwable) {}
            }
        }
    }

    // size() may be called repeatedly for ZIP and 7Z, so make it cached to improve performance.
    private fun CacheSizeSeekableByteChannel(channel: SeekableByteChannel): SeekableByteChannel =
        if (channel is ForceableChannel) {
            CacheSizeForceableSeekableByteChannel(channel)
        } else {
            CacheSizeNonForceableSeekableByteChannel(channel)
        }

    private class CacheSizeNonForceableSeekableByteChannel(
        channel: SeekableByteChannel
    ) : DelegateNonForceableSeekableByteChannel(channel) {
        private val size: Long by lazy { super.size() }

        override fun size(): Long = size
    }

    private class CacheSizeForceableSeekableByteChannel(
        channel: SeekableByteChannel
    ) : DelegateForceableSeekableByteChannel(channel) {
        private val size: Long by lazy { super.size() }

        override fun size(): Long = size
    }

    private val archiveFileNameCharset: Charset
        get() =
            if (isRunningAsRoot) {
                try {
                    val sharedPreferences =
                        PreferenceManager.getDefaultSharedPreferences(rootContext)
                    val key = rootContext.getString(R.string.pref_key_archive_file_name_encoding)
                    val defaultValue = rootContext.getString(
                        R.string.pref_default_value_archive_file_name_encoding
                    )
                    Charset.forName(sharedPreferences.getString(key, defaultValue)!!)
                } catch (e: Exception) {
                    e.printStackTrace()
                    StandardCharsets.UTF_8
                }
            } else {
                Charset.forName(Settings.ARCHIVE_FILE_NAME_ENCODING.valueCompat)
            }

    private class ArchiveCloseable(
        private val archive: ReadArchive,
        private val closeable: Closeable
    ) : Closeable {
        override fun close() {
            @Suppress("ConvertTryFinallyToUseCall")
            try {
                archive.close()
            } finally {
                closeable.close()
            }
        }
    }

    private class CloseableInputStream(
        inputStream: InputStream,
        private val closeable: Closeable
    ) : DelegateInputStream(inputStream) {
        @Throws(IOException::class)
        override fun close() {
            super.close()

            closeable.close()
        }
    }

    private fun damagedRarMessage(): String =
        try {
            me.zhanghai.android.files.app.application.getString(
                me.zhanghai.android.files.R.string.om_archive_rar_damaged
            )
        } catch (_: Throwable) {
            "This RAR archive is damaged, so it was not opened to keep your phone safe."
        }
}
