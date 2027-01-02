/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive

import android.content.Context
import com.reandroid.apk.ApkModule
import com.reandroid.archive.ByteInputSource
import com.reandroid.archive.FileInputSource
import com.reandroid.archive.writer.ZipAligner
import java8.nio.file.Files
import java8.nio.file.Path
import java8.nio.file.StandardCopyOption
import me.zhanghai.android.files.provider.archive.archiver.ArchiveReader
import me.zhanghai.android.files.file.AxmlDecoder
import me.zhanghai.android.files.filelist.XmlCompiler
import me.zhanghai.android.files.provider.common.PosixFileAttributes
import me.zhanghai.android.files.provider.common.deleteIfExists
import me.zhanghai.android.files.provider.common.moveTo
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.common.newOutputStream
import me.zhanghai.android.files.provider.common.readAttributes
import me.zhanghai.android.files.provider.common.setGroup
import me.zhanghai.android.files.provider.common.setMode
import me.zhanghai.android.files.provider.common.setOwner
import me.zhanghai.android.files.provider.common.setSeLinuxContext
import me.zhanghai.android.files.provider.linux.LinuxPath
import me.zhanghai.android.files.provider.linux.SdCardAccess
import me.zhanghai.android.files.provider.linux.isLinuxPath
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * Saves a file edited inside a ZIP-family archive (APK, ZIP, JAR, AAR) back into it, as MT
 * Manager does. The archive file system is read only, so saving there failed with
 * "UnsupportedOperationException: WRITE" (user logs, v2.0.55-2.0.56).
 *
 * Only the edited entry changes: every other entry is copied as it is (same bytes, same
 * compression), stored entries are aligned as in an APK (4 bytes, native libraries 16 KB). An
 * entry that was binary XML (AndroidManifest.xml, res XML) is compiled from the edited text with
 * the archive's own resources.arsc. An APK loses its signature, which no longer matches: the
 * caller offers to sign it.
 */
object ArchiveWriteBack {
    private val ZIP_EXTENSIONS = setOf("apk", "zip", "jar", "aar")

    data class Result(
        val archive: File,
        val entryName: String,
        val isApk: Boolean,
        val compiledXml: Boolean,
        /** It was a signed JAR, and its signature did not match any more. */
        val signatureRemoved: Boolean = false
    )

    private val JAR_SIGNATURE = Regex("META-INF/[^/]+\\.(SF|RSA|DSA|EC)", RegexOption.IGNORE_CASE)

    /**
     * Java refuses to load a changed class of a signed JAR ("SHA-256 digest error"), so changing one
     * takes its signature away: the entries to remove. What the user is writing stays, and an APK is
     * signed again instead.
     */
    internal fun staleSignature(archive: File, names: Collection<String>, written: Collection<String>): List<String> {
        if (!archive.extension.equals("jar", true)) return emptyList()
        return names.filter { JAR_SIGNATURE.matches(it) && it !in written }
    }

    private fun removeStaleSignature(
        archive: File, map: com.reandroid.archive.ZipEntryMap, written: Collection<String>
    ): Boolean {
        val stale = staleSignature(archive, map.listInputSources().map { it.alias }, written)
        for (name in stale) map.remove(name)
        return stale.isNotEmpty()
    }

    /** A file inside an archive this class can write back into. */
    fun isSupported(path: Path): Boolean =
        try {
            path is ArchivePath && path.archiveFile.isLinuxPath &&
                path.archiveFile.toFile().let {
                    // One in a folder only root or Shizuku can read does not exist for File, and it
                    // was not taken as an archive files can be added to (TG #1370).
                    (it.isFile || !it.exists()) && it.extension.lowercase() in ZIP_EXTENSIONS
                } &&
                // The .zip of a .z01, .z02, … set is only its last piece.
                !ArchiveReader.isSplit(path.archiveFile)
        } catch (_: Throwable) {
            false
        }

    /** Whether the app itself can change [archive]; if not, root or Shizuku do it. */
    private fun isEditedInPlace(archive: File): Boolean =
        archive.canRead() &&
            (archive.canWrite() || archive.parentFile?.canWrite() == true || SdCardAccess.isWritable(archive))

    /**
     * Runs [change] on the archive [path]: on the file itself, or, where only root or Shizuku can
     * write, on a copy of it that then takes its place.
     */
    private fun <T> change(context: Context, path: Path, change: (File) -> T): T {
        val archive = path.toFile()
        if (isEditedInPlace(archive)) return change(archive)
        return withCopy(context, path) { copy -> change(copy).also { putBack(copy, path) } }
    }

    /** Runs [read] on the archive [path], or on a copy where only root or Shizuku can read. */
    private fun <T> read(context: Context, path: Path, read: (File) -> T): T {
        val archive = path.toFile()
        return if (archive.canRead()) read(archive) else withCopy(context, path, read)
    }

    private fun <T> withCopy(context: Context, path: Path, block: (File) -> T): T {
        val folder = File(context.cacheDir, "archive_edit_${System.nanoTime()}")
        if (!folder.mkdirs()) throw IOException("cannot create $folder")
        try {
            // The same name: what is done depends on the extension.
            val copy = File(folder, path.fileName.toString())
            path.newInputStream().use { input -> copy.outputStream().use { input.copyTo(it) } }
            return block(copy)
        } finally {
            folder.deleteRecursively()
        }
    }

    /**
     * Puts [file] in the place of [target] through root or Shizuku. It is written beside it first,
     * so that a full storage does not leave the archive cut, and it keeps the owner, the
     * permissions and the SELinux context: an app would not open its own file otherwise.
     */
    private fun putBack(file: File, target: Path) {
        val attributes = target.readAttributes(PosixFileAttributes::class.java)
        val temp = target.resolveSibling(".${target.fileName}.om-tmp")
        try {
            temp.newOutputStream().use { output -> file.inputStream().use { it.copyTo(output) } }
            // The shell cannot give files away, and shared storage has owners of its own.
            runCatching { attributes.owner()?.let { temp.setOwner(it) } }
            runCatching { attributes.group()?.let { temp.setGroup(it) } }
            runCatching { attributes.mode()?.let { temp.setMode(it) } }
            runCatching { attributes.seLinuxContext()?.let { temp.setSeLinuxContext(it) } }
            temp.moveTo(target, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: IOException) {
            runCatching { temp.deleteIfExists() }
            throw e
        }
    }

    private fun entryName(path: Path): String =
        (0 until path.nameCount).joinToString("/") { path.getName(it).toString() }

    @Throws(IOException::class)
    fun write(context: Context, path: Path, bytes: ByteArray): Result {
        val archive = archiveOf(path)
        val result = change(context, archive) { writeIn(context, it, entryName(path), bytes) }
        runCatching { path.archiveRefresh() }
        return result.copy(archive = archive.toFile())
    }

    private fun writeIn(context: Context, archive: File, name: String, bytes: ByteArray): Result {
        val isApk = archive.extension.equals("apk", true)
        var compiled = false
        var signatureRemoved = false
        val module = ApkModule.loadApkFile(archive)
        archive.parentFile?.let { SdCardAccess.requirePermission(it) }
        val temp = try {
            File.createTempFile(".${archive.name}.", ".om-tmp", archive.parentFile)
        } catch (_: IOException) {
            File.createTempFile("archive_", ".om-tmp", context.cacheDir)
        }
        try {
            val map = module.zipEntryMap
            val old = map.getInputSource(name)
            var data = bytes
            if (old != null && XmlCompiler.isCompiledXmlPath(name) && XmlCompiler.isTextXml(bytes)) {
                val oldBytes = old.openStream().use { it.readBytes() }
                if (AxmlDecoder.isAxml(oldBytes)) {
                    val arsc = map.getInputSource("resources.arsc")?.openStream()?.use { it.readBytes() }
                    // A protected APK's resources.arsc may not parse ("Offset … is out of
                    // range", a350) while Android still reads it: the XML is then compiled with
                    // the framework only (android:… attributes and @android: references), and
                    // resources.arsc stays as it is.
                    val table = try {
                        XmlCompiler.loadTable(arsc)
                    } catch (e: Exception) {
                        android.util.Log.w("OMWriteBack", "resources.arsc unreadable, framework only", e)
                        XmlCompiler.loadTable(null as ByteArray?)
                    }
                    data = XmlCompiler.compile(String(bytes, Charsets.UTF_8), table)
                    compiled = true
                }
            }
            val source = ByteInputSource(data, name)
            source.method = old?.method ?: ZipEntry.DEFLATED
            map.add(source)
            signatureRemoved = removeStaleSignature(archive, map, listOf(name))
            if (isApk) runCatching { module.setApkSignatureBlock(null) }
            module.createApkFileWriter(temp).use { writer ->
                writer.zipAligner = if (isApk) {
                    ZipAligner.apkAligner().apply {
                        clearFileAlignment()
                        setDefaultAlignment(4)
                        setFileAlignment(ZipAligner.PREDICATE_NATIVE_LIBS, 16384)
                    }
                } else {
                    ZipAligner.noAlignment()
                }
                writer.write()
            }
        } catch (t: Throwable) {
            temp.delete()
            throw if (t is IOException) t else IOException(t.message ?: t.javaClass.simpleName, t)
        } finally {
            runCatching { module.close() }
        }
        // Same folder: an atomic rename; otherwise copy over the archive.
        SdCardAccess.replace(temp, archive)
        return Result(archive, name, isApk, compiled, signatureRemoved)
    }

    data class AddResult(val archive: File, val names: List<String>, val isApk: Boolean)

    data class TransferResult(
        val targetArchive: File,
        val targetNames: List<String>,
        val targetIsApk: Boolean,
        val sourceArchive: File?,
        val removedFromSource: List<String>,
        val sourceIsApk: Boolean
    )

    /** The entry name of [name] made in the folder [targetDir] of an archive: "dir/name[/]". */
    fun newEntryName(targetDir: Path, name: String, directory: Boolean): String {
        val prefix = entryName(targetDir).trim('/').let { if (it.isEmpty()) "" else "$it/" }
        return prefix + name.trim('/') + if (directory) "/" else ""
    }

    /**
     * "New" inside a ZIP-family archive: a folder (an entry "name/") or a file holding [data]
     * (empty by default) in [targetDir]. The other entries are not rewritten, the archive is
     * replaced atomically and the listing refreshed.
     */
    @Throws(IOException::class)
    fun createEntry(
        context: Context,
        targetDir: Path,
        name: String,
        directory: Boolean,
        data: ByteArray = ByteArray(0)
    ): AddResult {
        if (!isSupported(targetDir)) throw IOException("not inside a ZIP, APK, JAR or AAR")
        if (name.isEmpty() || name == "." || name == ".." || name.contains('/')) {
            throw IOException("invalid name: $name")
        }
        val entry = newEntryName(targetDir, name, directory)
        change(context, targetDir.archiveFile) {
            ZipEntryAppender.add(it, entry, if (directory) ByteArray(0) else data, context.cacheDir)
        }
        runCatching { targetDir.archiveRefresh() }
        return result(targetDir.archiveFile, listOf(entry))
    }

    /**
     * Zip method for a new entry: an APK keeps resources.arsc and native libraries stored (Android
     * maps them in place: targetSdk 30+ refuses a compressed resources.arsc), the rest deflated.
     */
    fun methodFor(name: String, isApk: Boolean): Int =
        if (isApk && (name == "resources.arsc" || (name.startsWith("lib/") && name.endsWith(".so")))) {
            ZipEntry.STORED
        } else {
            ZipEntry.DEFLATED
        }

    /** The entry names [sources] get inside [targetDir]: folders walked, "dir/sub/file". */
    fun entryNamesFor(targetDir: Path, sources: List<Path>): List<Pair<Path, String>> {
        val prefix = entryName(targetDir).trim('/').let { if (it.isEmpty()) "" else "$it/" }
        val out = mutableListOf<Pair<Path, String>>()
        fun walk(src: Path, name: String) {
            if (Files.isDirectory(src)) {
                val children = mutableListOf<Path>()
                Files.newDirectoryStream(src).use { stream ->
                    for (child in stream) children.add(child)
                }
                if (children.isEmpty()) {
                    out += src to "${name.trimEnd('/')}/"
                } else {
                    for (child in children) walk(child, "$name/${child.fileName}")
                }
            } else {
                out += src to name
            }
        }
        for (source in sources) walk(source, prefix + source.fileName.toString())
        return out
    }

    /**
     * Copies files and folders into a folder of a ZIP-family archive, as MT Manager does (user
     * report a612: copying index.android.bundle into an APK's assets was refused). An entry with
     * the same name is replaced and keeps its compression; the other entries stay as they are.
     */
    @Throws(IOException::class)
    fun addFiles(
        context: Context, targetDir: Path, sources: List<Path>, progress: ArchiveEditProgress? = null
    ): AddResult {
        val target = archiveOf(targetDir)
        if (sources.isNotEmpty() && sources.all { isSupported(it) }) {
            val source = sources.first().archiveFile
            if (sources.all { it.archiveFile == source } &&
                source.toFile().canonicalFile != target.toFile().canonicalFile) {
                val names = transferBetweenArchives(context, sources, targetDir, false, progress).targetNames
                return result(target, names)
            }
        }
        val names = change(context, target) { addFilesIn(context, it, targetDir, sources, progress) }
        runCatching { targetDir.archiveRefresh() }
        return result(target, names)
    }

    private fun addFilesIn(
        context: Context, archive: File, targetDir: Path, sources: List<Path>, progress: ArchiveEditProgress?
    ): List<String> {
        val isApk = archive.extension.equals("apk", true)
        val entries = entryNamesFor(targetDir, sources)
        val fileEntries = entries.filterNot { it.second.endsWith("/") }
        val emptyDirNames = entries.filter { it.second.endsWith("/") }.map { it.second }
        if (fileEntries.isNotEmpty()) {
            val module = ApkModule.loadApkFile(archive)
            val copies = mutableListOf<File>()
            archive.parentFile?.let { SdCardAccess.requirePermission(it) }
            val temp = try {
                File.createTempFile(".${archive.name}.", ".om-tmp", archive.parentFile)
            } catch (_: IOException) {
                File.createTempFile("archive_", ".om-tmp", context.cacheDir)
            }
            try {
                val map = module.zipEntryMap
                var newBytes = 0L
                for ((src, name) in fileEntries) {
                    // A readable local file is read in place while writing; anything else (root only,
                    // another archive, a server) is copied to the cache first.
                    val local = (src as? LinuxPath)?.toFile()?.takeIf { it.isFile && it.canRead() }
                    val file = local ?: File.createTempFile("add_", ".om-tmp", context.cacheDir).also { copy ->
                        copies += copy
                        progress?.preparing(name.substringAfterLast('/'))
                        Files.newInputStream(src).use { input -> copy.outputStream().use { input.copyTo(it) } }
                    }
                    val old = map.getInputSource(name)
                    val source = CountedFileSource(file, name, progress)
                    source.method = old?.method ?: methodFor(name, isApk)
                    map.add(source)
                    newBytes += file.length()
                }
                removeStaleSignature(archive, map, fileEntries.map { it.second })
                module.uncompressedFiles.addPath(map)
                if (isApk) runCatching { module.setApkSignatureBlock(null) }
                progress?.begin(archive, temp, newBytes)
                module.createApkFileWriter(temp).use { writer ->
                    writer.zipAligner = if (isApk) {
                        ZipAligner.apkAligner().apply {
                            clearFileAlignment()
                            setDefaultAlignment(4)
                            setFileAlignment(ZipAligner.PREDICATE_NATIVE_LIBS, 16384)
                        }
                    } else {
                        ZipAligner.noAlignment()
                    }
                    writer.write()
                }
                progress?.throwIfStopped()
            } catch (t: Throwable) {
                temp.delete()
                ArchiveEditProgress.bufferOf(temp).delete()
                throw if (t is IOException) t else IOException(t.message ?: t.javaClass.simpleName, t)
            } finally {
                runCatching { module.close() }
                for (copy in copies) copy.delete()
            }
            SdCardAccess.replace(temp, archive)
        }
        for (dirName in emptyDirNames) {
            try {
                ZipEntryAppender.add(archive, dirName, ByteArray(0), context.cacheDir)
            } catch (_: java8.nio.file.FileAlreadyExistsException) {
            }
        }
        return entries.map { it.second }
    }

    /**
     * Transfers files and folders directly between two ZIP-family archives without extracting to a
     * user folder. When [move] is true, the entries are removed from [sourceArchive] only after
     * [targetArchive] has been rewritten cleanly.
     */
    @Throws(IOException::class)
    fun transferBetweenZipFiles(
        sourceArchive: File,
        sourceEntries: List<String>,
        targetArchive: File,
        targetDirEntry: String,
        move: Boolean,
        tempDir: File,
        progress: ArchiveEditProgress? = null
    ): TransferResult {
        if (sourceEntries.isEmpty()) throw IOException("nothing to transfer")
        if (sourceArchive.canonicalFile == targetArchive.canonicalFile) {
            throw IOException("source and target archive are the same")
        }
        val targetPrefix = targetDirEntry.trim('/').let { if (it.isEmpty()) "" else "$it/" }
        val targetIsApk = targetArchive.extension.equals("apk", true)
        val sourceIsApk = sourceArchive.extension.equals("apk", true)

        data class StagedEntry(val destAlias: String, val tempFile: File?, val origMethod: Int)

        val staged = LinkedHashMap<String, StagedEntry>()
        val temps = mutableListOf<File>()
        try {
            ZipFile(sourceArchive).use { zip ->
                val allZipEntries = zip.entries().asSequence().toList()
                for (rawEntry in sourceEntries) {
                    val bare = rawEntry.trim('/')
                    if (bare.isEmpty()) throw IOException("the archive root cannot be transferred")
                    val baseName = bare.substringAfterLast('/')
                    for (entry in allZipEntries) {
                        val alias = entry.name
                        val destAlias = when {
                            alias == bare -> targetPrefix + baseName
                            alias == "$bare/" -> "$targetPrefix$baseName/"
                            alias.startsWith("$bare/") -> targetPrefix + baseName + alias.substring(bare.length)
                            else -> null
                        } ?: continue
                        if (destAlias in staged) continue
                        if (entry.isDirectory || destAlias.endsWith("/")) {
                            val dirAlias = if (destAlias.endsWith("/")) destAlias else "$destAlias/"
                            staged[dirAlias] = StagedEntry(dirAlias, null, ZipEntry.STORED)
                        } else {
                            val tmp = File.createTempFile("xfer_", ".om-tmp", tempDir).also { temps += it }
                            progress?.preparing(destAlias.substringAfterLast('/'))
                            zip.getInputStream(entry).use { ins -> tmp.outputStream().use { ins.copyTo(it) } }
                            val method = if (entry.method == ZipEntry.STORED) ZipEntry.STORED else ZipEntry.DEFLATED
                            staged[destAlias] = StagedEntry(destAlias, tmp, method)
                        }
                    }
                }
            }

            if (staged.isEmpty()) throw java8.nio.file.NoSuchFileException(sourceEntries.first())

            val fileItems = staged.values.filter { it.tempFile != null }
            val emptyDirs = staged.values
                .filter { it.tempFile == null }
                .map { it.destAlias }
                .filter { dir -> fileItems.none { it.destAlias.startsWith(dir) } }

            if (fileItems.isNotEmpty()) {
                rewrite(targetArchive, tempDir, progress) { map ->
                    for (item in fileItems) {
                        val old = map.getInputSource(item.destAlias)
                        val src = CountedFileSource(item.tempFile!!, item.destAlias, progress)
                        src.method = old?.method ?: if (targetIsApk && methodFor(item.destAlias, true) == ZipEntry.STORED) {
                            ZipEntry.STORED
                        } else {
                            item.origMethod
                        }
                        map.add(src)
                    }
                }
            }
            for (dirAlias in emptyDirs) {
                try {
                    ZipEntryAppender.add(targetArchive, dirAlias, ByteArray(0), tempDir)
                } catch (_: java8.nio.file.FileAlreadyExistsException) {
                }
            }

            val removedNames = if (move) {
                if (fileItems.isNotEmpty()) {
                    deleteIn(sourceArchive, sourceEntries, tempDir, progress)
                } else {
                    rewrite(sourceArchive, tempDir) {}
                    emptyDirs
                }
            } else {
                emptyList()
            }
            val writtenNames = fileItems.map { it.destAlias } + emptyDirs
            return TransferResult(
                targetArchive = targetArchive,
                targetNames = writtenNames,
                targetIsApk = targetIsApk,
                sourceArchive = if (move) sourceArchive else null,
                removedFromSource = removedNames,
                sourceIsApk = sourceIsApk
            )
        } finally {
            for (tmp in temps) tmp.delete()
        }
    }

    /** Transfers entries directly from one ZIP-family archive path to a folder inside another. */
    @Throws(IOException::class)
    fun transferBetweenArchives(
        context: Context,
        sources: List<Path>,
        targetDir: Path,
        move: Boolean,
        progress: ArchiveEditProgress? = null
    ): TransferResult {
        val target = archiveOf(targetDir)
        val source = sameArchive(sources)
        fun transfer(sourceArchive: File) = change(context, target) { targetArchive ->
            transferBetweenZipFiles(
                sourceArchive = sourceArchive,
                sourceEntries = sources.map { entryNameOf(it) },
                targetArchive = targetArchive,
                targetDirEntry = entryNameOf(targetDir),
                move = move && isEditedInPlace(source.toFile()),
                tempDir = context.cacheDir,
                progress = progress
            )
        }
        var result = read(context, source) { transfer(it) }.copy(targetArchive = target.toFile())
        if (move) {
            if (!isEditedInPlace(source.toFile())) {
                // Taken out of the source only once the target is in its place.
                val removed = change(context, source) { archive ->
                    deleteIn(archive, sources.map { entryNameOf(it) }, context.cacheDir, progress)
                }
                result = result.copy(removedFromSource = removed)
            }
            result = result.copy(sourceArchive = source.toFile())
        }
        runCatching { targetDir.archiveRefresh() }
        if (move && sources.isNotEmpty()) {
            runCatching { sources.first().archiveRefresh() }
        }
        return result
    }

    /** The archive file of [path] when it is inside a ZIP, APK, JAR or AAR this class edits. */
    private fun archiveOf(path: Path): Path {
        if (!isSupported(path)) throw IOException("not inside a ZIP, APK, JAR or AAR")
        return path.archiveFile
    }

    /** The entry name of [path] (no trailing '/'). */
    fun entryNameOf(path: Path): String = entryName(path).trim('/')

    /**
     * The entries under [names] that [from] (a file, or a folder and all inside it) becomes when
     * named [to]: old name to new name. A folder without its own "dir/" entry still moves.
     */
    fun renames(names: Collection<String>, from: String, to: String): Map<String, String> {
        val bare = from.trim('/')
        val target = to.trim('/')
        val out = LinkedHashMap<String, String>()
        for (name in names) {
            when {
                name == bare -> out[name] = target
                name.startsWith("$bare/") -> out[name] = target + name.substring(bare.length)
            }
        }
        return out
    }

    /** The entries under [names] that deleting [targets] (files or folders) removes. */
    fun removals(names: Collection<String>, targets: Collection<String>): List<String> {
        val bare = targets.map { it.trim('/') }.filter { it.isNotEmpty() }
        return names.filter { name -> bare.any { name == it || name.startsWith("$it/") } }
    }

    /**
     * Rewrites [archive] with [change] applied to its entries (every other entry is copied as it
     * is), drops an APK's signature, keeps APK alignment, then replaces the file atomically.
     */
    private fun newFiles(map: com.reandroid.archive.ZipEntryMap): Long =
        map.listInputSources().sumOf { if (it is CountedFileSource) it.getLength() else 0L }

    private fun rewrite(
        archive: File, tempDir: File, progress: ArchiveEditProgress? = null,
        change: (com.reandroid.archive.ZipEntryMap) -> Unit
    ) {
        val isApk = archive.extension.equals("apk", true)
        val module = ApkModule.loadApkFile(archive)
        archive.parentFile?.let { SdCardAccess.requirePermission(it) }
        val temp = try {
            File.createTempFile(".${archive.name}.", ".om-tmp", archive.parentFile)
        } catch (_: IOException) {
            File.createTempFile("archive_", ".om-tmp", tempDir)
        }
        try {
            val before = module.zipEntryMap.listInputSources().associateBy { it.alias }
            change(module.zipEntryMap)
            // What this change puts there itself (a signature that is copied) stays.
            val put = module.zipEntryMap.listInputSources().filter { before[it.alias] !== it }.map { it.alias }
            removeStaleSignature(archive, module.zipEntryMap, put)
            module.uncompressedFiles.addPath(module.zipEntryMap)
            if (isApk) runCatching { module.setApkSignatureBlock(null) }
            progress?.begin(archive, temp, newFiles(module.zipEntryMap))
            module.createApkFileWriter(temp).use { writer ->
                writer.zipAligner = if (isApk) {
                    ZipAligner.apkAligner().apply {
                        clearFileAlignment()
                        setDefaultAlignment(4)
                        setFileAlignment(ZipAligner.PREDICATE_NATIVE_LIBS, 16384)
                    }
                } else {
                    ZipAligner.noAlignment()
                }
                writer.write()
            }
            progress?.throwIfStopped()
        } catch (t: Throwable) {
            temp.delete()
            ArchiveEditProgress.bufferOf(temp).delete()
            throw if (t is IOException) t else IOException(t.message ?: t.javaClass.simpleName, t)
        } finally {
            runCatching { module.close() }
        }
        SdCardAccess.replace(temp, archive)
    }

    private fun sameArchive(paths: List<Path>): Path {
        val archive = archiveOf(paths.firstOrNull() ?: throw IOException("nothing to change"))
        if (paths.any { archiveOf(it) != archive }) throw IOException("entries of different archives")
        return archive
    }

    private fun result(archive: Path, names: List<String>): AddResult {
        val file = archive.toFile()
        return AddResult(file, names, file.extension.equals("apk", true))
    }

    /** Deletes files and folders inside a ZIP-family archive (all in the same archive). */
    @Throws(IOException::class)
    fun deleteEntries(context: Context, paths: List<Path>, progress: ArchiveEditProgress? = null): AddResult {
        val archive = sameArchive(paths)
        val removed = change(context, archive) { file ->
            deleteIn(file, paths.map { entryNameOf(it) }, context.cacheDir, progress)
        }
        runCatching { paths.first().archiveRefresh() }
        return result(archive, removed)
    }

    /** Renames a file or folder inside a ZIP-family archive (a folder takes all inside it). */
    @Throws(IOException::class)
    fun renameEntry(
        context: Context, path: Path, newName: String, progress: ArchiveEditProgress? = null
    ): AddResult {
        val archive = archiveOf(path)
        val moved = change(context, archive) {
            renameIn(it, entryNameOf(path), newName, context.cacheDir, progress)
        }
        runCatching { path.archiveRefresh() }
        return result(archive, moved)
    }

    /** Moves files and folders to [targetDir], all inside the same ZIP-family archive. */
    @Throws(IOException::class)
    fun moveEntries(
        context: Context, sources: List<Path>, targetDir: Path, progress: ArchiveEditProgress? = null
    ): AddResult {
        val archive = sameArchive(sources + targetDir)
        val moved = change(context, archive) { file ->
            moveIn(file, sources.map { entryNameOf(it) }, entryNameOf(targetDir), context.cacheDir, progress)
        }
        runCatching { targetDir.archiveRefresh() }
        return result(archive, moved)
    }

    /**
     * Copies files and folders to [targetDir], all inside the same ZIP-family archive; a copy into
     * the folder it is in gets " (1)", " (2)"… as MT Manager does.
     */
    @Throws(IOException::class)
    fun copyEntries(
        context: Context, sources: List<Path>, targetDir: Path, progress: ArchiveEditProgress? = null
    ): AddResult {
        val archive = sameArchive(sources + targetDir)
        val copied = change(context, archive) { file ->
            copyIn(file, sources.map { entryNameOf(it) }, entryNameOf(targetDir), context.cacheDir, progress)
        }
        runCatching { targetDir.archiveRefresh() }
        return result(archive, copied)
    }

    /**
     * Writes modified local files (e.g. reassembled `classes*.dex`) back into the same ZIP/APK
     * archive atomically in one pass, keeping APK alignment and clearing outdated signatures.
     */
    @Throws(IOException::class)
    fun writeFiles(context: Context, entries: List<Pair<Path, File>>): AddResult {
        if (entries.isEmpty()) throw IOException("nothing to change")
        val paths = entries.map { it.first }
        val archive = sameArchive(paths)
        val isApk = archive.toFile().extension.equals("apk", true)
        val writtenNames = mutableListOf<String>()
        change(context, archive) { file ->
            rewrite(file, context.cacheDir) { map ->
                for ((path, localFile) in entries) {
                    val name = entryNameOf(path)
                    val old = map.getInputSource(name)
                    val source = FileInputSource(localFile, name)
                    source.method = old?.method ?: methodFor(name, isApk)
                    map.add(source)
                    writtenNames += name
                }
            }
        }
        runCatching { entries.first().first.archiveRefresh() }
        return result(archive, writtenNames)
    }

    /** Removes [targets] (entry names of files or folders) from [archive]; the names removed. */
    @Throws(IOException::class)
    fun deleteIn(
        archive: File, targets: List<String>, tempDir: File, progress: ArchiveEditProgress? = null
    ): List<String> {
        if (targets.isEmpty() || targets.any { it.trim('/').isEmpty() }) {
            throw IOException("the archive root cannot be deleted")
        }
        var removed = emptyList<String>()
        rewrite(archive, tempDir, progress) { map ->
            removed = removals(map.listInputSources().map { it.alias }, targets)
            if (removed.isEmpty()) throw java8.nio.file.NoSuchFileException(targets.first())
            for (name in removed) map.remove(name)
        }
        return removed
    }

    /** Renames the entry [from] (a file or a folder) of [archive] to [newName] in its folder. */
    @Throws(IOException::class)
    fun renameIn(
        archive: File, from: String, newName: String, tempDir: File, progress: ArchiveEditProgress? = null
    ): List<String> {
        if (newName.isEmpty() || newName == "." || newName == ".." || newName.contains('/')) {
            throw IOException("invalid name: $newName")
        }
        val bare = from.trim('/')
        if (bare.isEmpty()) throw IOException("the archive root cannot be renamed")
        return moveTo(archive, listOf(bare), bare.substringBeforeLast('/', ""), tempDir, progress) { newName }
    }

    /** Moves the entries [froms] (files or folders) of [archive] into its folder [dir]. */
    @Throws(IOException::class)
    fun moveIn(
        archive: File, froms: List<String>, dir: String, tempDir: File, progress: ArchiveEditProgress? = null
    ): List<String> {
        val target = dir.trim('/')
        val bare = froms.map { it.trim('/') }
        for (from in bare) {
            if (from.isEmpty() || target == from || target.startsWith("$from/")) {
                throw IOException("cannot move $from into itself")
            }
        }
        return moveTo(archive, bare, target, tempDir, progress) { it.substringAfterLast('/') }
    }

    private fun moveTo(
        archive: File,
        froms: List<String>,
        dir: String,
        tempDir: File,
        progress: ArchiveEditProgress?,
        newName: (String) -> String
    ): List<String> {
        val moved = mutableListOf<String>()
        rewrite(archive, tempDir, progress) { map ->
            val names = map.listInputSources().map { it.alias }
            val plan = LinkedHashMap<String, String>()
            for (from in froms) {
                val to = (if (dir.isEmpty()) "" else "$dir/") + newName(from)
                if (to == from) continue
                val renames = renames(names, from, to)
                if (renames.isEmpty()) throw java8.nio.file.NoSuchFileException(from)
                if (ZipEntryAppender.exists(names - renames.keys, to)) {
                    throw java8.nio.file.FileAlreadyExistsException(to)
                }
                plan.putAll(renames)
            }
            val sources = plan.keys.mapNotNull { name -> map.remove(name)?.let { name to it } }
            for ((old, source) in sources) {
                val to = plan.getValue(old)
                source.alias = to
                map.add(source)
                moved += to
            }
        }
        return moved
    }

    /** Copies the entries [froms] of [archive] into its folder [dir] (" (1)" when taken). */
    @Throws(IOException::class)
    fun copyIn(
        archive: File, froms: List<String>, dir: String, tempDir: File, progress: ArchiveEditProgress? = null
    ): List<String> {
        val target = dir.trim('/')
        val bare = froms.map { it.trim('/') }
        for (from in bare) {
            if (from.isEmpty() || target == from || target.startsWith("$from/")) {
                throw IOException("cannot copy $from into itself")
            }
        }
        val copied = mutableListOf<String>()
        val temps = mutableListOf<File>()
        try {
            rewrite(archive, tempDir, progress) { map ->
                val names = map.listInputSources().map { it.alias }.toMutableList()
                for (from in bare) {
                    val to = copyName(names, if (target.isEmpty()) "" else "$target/", from.substringAfterLast('/'))
                    val renames = renames(names, from, to)
                    if (renames.isEmpty()) throw java8.nio.file.NoSuchFileException(from)
                    for ((old, new) in renames) {
                        val source = map.getInputSource(old) ?: continue
                        // A copy of the bytes: one source cannot be written under two names.
                        val temp = File.createTempFile("copy_", ".om-tmp", tempDir).also { temps += it }
                        source.openStream().use { input -> temp.outputStream().use { input.copyTo(it) } }
                        val copy = CountedFileSource(temp, new, progress)
                        copy.method = source.method
                        map.add(copy)
                        names += new
                        copied += new
                    }
                }
            }
        } finally {
            for (temp in temps) temp.delete()
        }
        return copied
    }

    /** [name] in [prefix], or "base (1).ext", "base (2).ext"… when that is taken. */
    fun copyName(names: Collection<String>, prefix: String, name: String): String {
        if (!ZipEntryAppender.exists(names, prefix + name)) return prefix + name
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        val base = name.substring(0, dot)
        val ext = name.substring(dot)
        var i = 1
        while (ZipEntryAppender.exists(names, "$prefix$base ($i)$ext")) i++
        return "$prefix$base ($i)$ext"
    }
}
