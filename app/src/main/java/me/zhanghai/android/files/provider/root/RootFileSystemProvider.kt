/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.root

import java8.nio.channels.SeekableByteChannel
import java8.nio.file.CopyOption
import java8.nio.file.FileSystem
import java8.nio.file.LinkOption
import java8.nio.file.OpenOption
import java8.nio.file.Path
import java8.nio.file.StandardOpenOption
import java8.nio.file.attribute.FileAttribute
import java8.nio.file.attribute.FileAttributeView
import me.zhanghai.android.files.provider.remote.RemoteFileSystemProvider
import me.zhanghai.android.files.provider.remote.RemoteInterface
import java.io.IOException
import java.io.OutputStream
import java.net.URI

open class RootFileSystemProvider(scheme: String) : RemoteFileSystemProvider(
    RemoteInterface { RootFileService.getRemoteFileSystemProviderInterface(scheme) }
) {
    override fun getScheme(): String {
        throw AssertionError()
    }

    override fun newFileSystem(uri: URI, env: Map<String, *>): FileSystem {
        throw AssertionError()
    }

    override fun getFileSystem(uri: URI): FileSystem {
        throw AssertionError()
    }

    override fun getPath(uri: URI): Path {
        throw AssertionError()
    }

    override fun <V : FileAttributeView> getFileAttributeView(
        path: Path,
        type: Class<V>,
        vararg options: LinkOption
    ): V? {
        throw AssertionError()
    }

    // Every change made as root goes through here: DFRoot protection is asked first.

    @Throws(IOException::class)
    override fun newOutputStream(file: Path, vararg options: OpenOption): OutputStream {
        DfrootWriteGuard.check(file, true)
        return super.newOutputStream(file, *options)
    }

    @Throws(IOException::class)
    override fun newByteChannel(
        file: Path,
        options: Set<OpenOption>,
        vararg attributes: FileAttribute<*>
    ): SeekableByteChannel {
        if (options.any { it in WRITE_OPTIONS }) DfrootWriteGuard.check(file, true)
        return super.newByteChannel(file, options, *attributes)
    }

    @Throws(IOException::class)
    override fun createDirectory(directory: Path, vararg attributes: FileAttribute<*>) {
        DfrootWriteGuard.check(directory, false)
        super.createDirectory(directory, *attributes)
    }

    @Throws(IOException::class)
    override fun createSymbolicLink(link: Path, target: Path, vararg attributes: FileAttribute<*>) {
        DfrootWriteGuard.check(link, false)
        super.createSymbolicLink(link, target, *attributes)
    }

    @Throws(IOException::class)
    override fun createLink(link: Path, existing: Path) {
        DfrootWriteGuard.check(link, false)
        super.createLink(link, existing)
    }

    @Throws(IOException::class)
    override fun delete(path: Path) {
        DfrootWriteGuard.check(path, false)
        super.delete(path)
    }

    @Throws(IOException::class)
    override fun copy(source: Path, target: Path, vararg options: CopyOption) {
        DfrootWriteGuard.check(target, false)
        super.copy(source, target, *options)
    }

    @Throws(IOException::class)
    override fun move(source: Path, target: Path, vararg options: CopyOption) {
        DfrootWriteGuard.check(source, false)
        DfrootWriteGuard.check(target, false)
        super.move(source, target, *options)
    }

    @Throws(IOException::class)
    override fun setAttribute(path: Path, attribute: String, value: Any, vararg options: LinkOption) {
        DfrootWriteGuard.check(path, LinkOption.NOFOLLOW_LINKS !in options)
        super.setAttribute(path, attribute, value, *options)
    }

    private companion object {
        val WRITE_OPTIONS = setOf<OpenOption>(
            StandardOpenOption.WRITE, StandardOpenOption.APPEND, StandardOpenOption.CREATE,
            StandardOpenOption.CREATE_NEW, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.DELETE_ON_CLOSE
        )
    }
}
