/*
 * Copyright (c) 2027 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.linux

import java8.nio.file.Path
import java8.nio.file.StandardCopyOption
import me.zhanghai.android.files.provider.common.PosixFileAttributes
import me.zhanghai.android.files.provider.common.deleteIfExists
import me.zhanghai.android.files.provider.common.moveTo
import me.zhanghai.android.files.provider.common.newOutputStream
import me.zhanghai.android.files.provider.common.readAttributes
import me.zhanghai.android.files.provider.common.setGroup
import me.zhanghai.android.files.provider.common.setMode
import me.zhanghai.android.files.provider.common.setOwner
import me.zhanghai.android.files.provider.common.setSeLinuxContext
import java.io.File
import java.io.IOException

/**
 * The file itself, for what only works with java.io, when the app can read it. Null when it has to
 * be read through its path: in an archive, in a server, or where only root or Shizuku can.
 */
fun Path.toReadableFile(): File? =
    if (isLinuxPath) toFile().takeIf { it.canRead() } else null

/** Whether the app itself can put another file in the place of this one. */
fun File.isReplaceable(): Boolean = parentFile?.canWrite() == true || SdCardAccess.isWritable(this)

/**
 * Puts [file] in the place of [target] through root or Shizuku. It is written beside it first,
 * so that a full storage does not leave the target cut, and it keeps the owner, the permissions
 * and the SELinux context: an app would not open its own file otherwise.
 */
@Throws(IOException::class)
internal fun replaceWithPrivileges(file: File, target: Path) {
    val attributes = target.readAttributes(PosixFileAttributes::class.java)
    val temp = target.resolveSibling(".${target.fileName}.om-tmp")
    try {
        temp.newOutputStream().use { output -> file.inputStream().use { it.copyTo(output) } }
        temp.copyOwnershipFrom(attributes)
        temp.moveTo(target, StandardCopyOption.REPLACE_EXISTING)
    } catch (e: IOException) {
        runCatching { temp.deleteIfExists() }
        throw e
    }
}

/** The shell cannot give files away, and shared storage has owners of its own: each one is tried. */
internal fun Path.copyOwnershipFrom(attributes: PosixFileAttributes) {
    runCatching { attributes.owner()?.let { setOwner(it) } }
    runCatching { attributes.group()?.let { setGroup(it) } }
    runCatching { attributes.mode()?.let { setMode(it) } }
    runCatching { attributes.seLinuxContext()?.let { setSeLinuxContext(it) } }
}
