/*
 * Copyright (c) 2027 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.root

import java8.nio.file.FileSystemException
import java8.nio.file.Path
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.application
import java.io.File

/** DFRoot protection refused to change [path]. Nothing was written. */
class DfrootProtectedException(path: String, private val explanation: String) : FileSystemException(path) {
    override val message: String
        get() = explanation
}

/**
 * DFRoot protection where every change made with root or Shizuku goes through. The screens ask
 * before they start and can show their own dialog, but each one had to remember to do it: editors,
 * translators and archives wrote to the system without it. Here none of them can forget.
 */
internal object DfrootWriteGuard {

    /** @param followLinks the change is made to what a link points to, and not to the link. */
    @Throws(DfrootProtectedException::class)
    fun check(path: Path, followLinks: Boolean) {
        if (isRunningAsRoot) return
        val text = path.toString()
        if (!isOfSystem(text, followLinks) || !DeadManProtectionManager.isDfrootProtectionActive(application)) return
        throw DfrootProtectedException(text, application.getString(R.string.om_guard_dfroot_blocked_toast, text))
    }

    /** Whether [path] is of the OS or of what starts it, by its name or by where it really is. */
    fun isOfSystem(
        path: String,
        followLinks: Boolean,
        canonicalPath: (String) -> String? = { runCatching { File(it).canonicalPath }.getOrNull() }
    ): Boolean {
        val place = CommandGuard.normalize("/", path)
        if (isSystemZone(place)) return true
        // There are no links in the shared storage, and most of the work is there.
        if (place.startsWith("/storage/") || place.startsWith("/sdcard/")) return false
        // To delete or replace a link does nothing to what it points to.
        val real = if (followLinks) {
            canonicalPath(place)
        } else {
            canonicalPath(place.substringBeforeLast('/').ifEmpty { "/" })
                ?.let { it + "/" + place.substringAfterLast('/') }
        }
        return real != null && isSystemZone(CommandGuard.normalize("/", real))
    }

    private fun isSystemZone(path: String): Boolean = when (CommandGuard.classify(path)) {
        CommandGuard.Zone.ROOT, CommandGuard.Zone.SYSTEM, CommandGuard.Zone.BOOT_CRITICAL -> true
        else -> false
    }
}
