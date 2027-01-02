/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.root

import java8.nio.file.Path
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.valueCompat
import java.io.IOException

interface RootablePath {
    fun isRootRequired(isAttributeAccess: Boolean): Boolean
}

private val rootStrategy: RootStrategy
    get() {
        if (isRunningAsRoot) return RootStrategy.NEVER
        val requestRoot = Settings.REQUEST_ROOT_PERMISSION.valueCompat
        val shizukuReady = isShizukuReady()
        if (!requestRoot && !shizukuReady) {
            return RootStrategy.NEVER
        }
        if (!shizukuReady && LibSuFileServiceLauncher.isInFailureCooldown()) {
            return RootStrategy.NEVER
        }
        return Settings.ROOT_STRATEGY.valueCompat
    }

@Volatile
private var shizukuReadyUntil = 0L

/**
 * This is asked for each file of a folder, and each answer takes three calls to Shizuku. Only a yes
 * is kept, for a moment: if Shizuku ends meanwhile the file is read without it, as after any error.
 */
private fun isShizukuReady(): Boolean {
    val now = System.nanoTime() / 1_000_000
    if (now < shizukuReadyUntil) return true
    val isReady = ShizukuManager.ready()
    shizukuReadyUntil = if (isReady) now + SHIZUKU_READY_MILLIS else 0L
    return isReady
}

private const val SHIZUKU_READY_MILLIS = 1000L

/** Whether [callRootable] is now getting its answers from the file service, when it needs them. */
internal val isFileServiceInUse: Boolean
    get() = rootStrategy != RootStrategy.NEVER && RootFileService.isReady()

@Throws(IOException::class)
fun <T, R> callRootable(
    path: Path,
    isAttributeAccess: Boolean,
    localObject: T,
    rootObject: T, block: T.() -> R
): R {
    path as? RootablePath ?: throw IllegalArgumentException("$path is not a RootablePath")
    return when (rootStrategy) {
        RootStrategy.NEVER -> localObject.block()
        RootStrategy.AUTOMATIC ->
            if (path.isRootRequired(isAttributeAccess)) {
                try {
                    rootObject.block()
                } catch (e: DfrootProtectedException) {
                    throw e
                } catch (e: Exception) {
                    try {
                        localObject.block()
                    } catch (_: Exception) {
                        throw e
                    }
                }
            } else {
                try {
                    localObject.block()
                } catch (e: Exception) {
                    if (isAttributeAccess && !RootFileService.isReady()) {
                        throw e
                    }
                    try {
                        rootObject.block()
                    } catch (e2: DfrootProtectedException) {
                        // It says why nothing was done; the other one, only that it was denied.
                        throw e2
                    } catch (e2: Exception) {
                        if (e2 !== e) e.addSuppressed(e2)
                        throw e
                    }
                }
            }
        RootStrategy.ALWAYS -> {
            try {
                rootObject.block()
            } catch (e: DfrootProtectedException) {
                throw e
            } catch (e: Exception) {
                localObject.block()
            }
        }
    }
}

@Throws(IOException::class)
fun <T, R> callRootable(
    path1: Path,
    path2: Path,
    isAttributeAccess: Boolean,
    localObject: T,
    rootObject: T,
    block: T.() -> R
): R {
    path1 as? RootablePath ?: throw IllegalArgumentException("$path1 is not a RootablePath")
    path2 as? RootablePath ?: throw IllegalArgumentException("$path2 is not a RootablePath")
    return when (rootStrategy) {
        RootStrategy.NEVER ->
            localObject.block()
        RootStrategy.AUTOMATIC ->
            if (path1.isRootRequired(isAttributeAccess)
                || path2.isRootRequired(isAttributeAccess)) {
                try {
                    rootObject.block()
                } catch (e: DfrootProtectedException) {
                    throw e
                } catch (e: Exception) {
                    try {
                        localObject.block()
                    } catch (_: Exception) {
                        throw e
                    }
                }
            } else {
                try {
                    localObject.block()
                } catch (e: Exception) {
                    try {
                        rootObject.block()
                    } catch (e2: DfrootProtectedException) {
                        // It says why nothing was done; the other one, only that it was denied.
                        throw e2
                    } catch (e2: Exception) {
                        if (e2 !== e) e.addSuppressed(e2)
                        throw e
                    }
                }
            }
        RootStrategy.ALWAYS -> {
            try {
                rootObject.block()
            } catch (e: DfrootProtectedException) {
                throw e
            } catch (e: Exception) {
                localObject.block()
            }
        }
    }
}
