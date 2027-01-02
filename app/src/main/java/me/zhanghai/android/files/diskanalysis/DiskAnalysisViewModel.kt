/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.diskanalysis

import android.os.Build
import android.os.StatFs
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java8.nio.file.DirectoryIteratorException
import java8.nio.file.LinkOption
import java8.nio.file.Paths
import java8.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.filelist.FolderVisitor
import me.zhanghai.android.files.filelist.LocalFolderReader
import me.zhanghai.android.files.provider.common.newDirectoryStream
import me.zhanghai.android.files.provider.common.readAttributes
import me.zhanghai.android.files.provider.linux.AppStoragePaths
import me.zhanghai.android.files.provider.root.isFileServiceInUse
import java.io.File
import java.io.IOException

/** Runs the analysis and keeps where the user is in its folders, also across rotations. */
class DiskAnalysisViewModel : ViewModel() {
    class State(
        val path: String,
        val progress: DiskAnalyzer.Progress? = null,
        val usage: DiskUsage? = null,
        /** The folders opened, from the analyzed one to the one on screen. */
        val trail: List<FolderUsage> = emptyList(),
        /** Used and total bytes of the storage, when [path] is a whole one. */
        val space: Pair<Long, Long>? = null,
        val isCancelled: Boolean = false,
        val error: String? = null
    ) {
        val isRunning: Boolean get() = progress != null

        fun copy(
            progress: DiskAnalyzer.Progress? = this.progress,
            usage: DiskUsage? = this.usage,
            trail: List<FolderUsage> = this.trail,
            isCancelled: Boolean = this.isCancelled,
            error: String? = this.error
        ) = State(path, progress, usage, trail, space, isCancelled, error)
    }

    private val _state = MutableLiveData<State>()
    val state: LiveData<State> get() = _state

    private var job: Job? = null

    /** [reopen]: the folders to be in again once it is done. */
    fun analyze(path: String, reopen: List<String> = emptyList()) {
        job?.cancel()
        job = viewModelScope.launch {
            val space = withContext(Dispatchers.IO) { spaceOf(path) }
            _state.value = State(path, DiskAnalyzer.Progress(0, 0, 0), space = space)
            run(path) { usage ->
                val trail = arrayListOf(usage.root)
                for (folder in reopen) trail.add(usage.root.find(folder)?.takeIf { it.folders != null } ?: break)
                _state.value = State(path, usage = usage, trail = trail, space = space)
            }
        }
    }

    fun analyzeAgain() {
        val state = _state.value ?: return
        analyze(state.path, state.trail.drop(1).map { it.path })
    }

    fun openFolder(folder: FolderUsage) {
        val state = _state.value ?: return
        if (state.isRunning) return
        if (folder.folders != null) {
            _state.value = state.copy(trail = state.trail + folder)
            return
        }
        // What it holds was not kept: it is small, so this takes a moment.
        job?.cancel()
        job = viewModelScope.launch {
            _state.value = state.copy(progress = DiskAnalyzer.Progress(0, 0, 0))
            run(folder.path) { _state.value = state.copy(progress = null, trail = state.trail + it.root) }
        }
    }

    /** Whether there was a folder to leave. */
    fun leaveFolder(): Boolean {
        val state = _state.value ?: return false
        if (state.trail.size < 2) return false
        if (!state.isRunning) _state.value = state.copy(trail = state.trail.dropLast(1))
        return true
    }

    fun cancel() {
        val state = _state.value ?: return
        if (!state.isRunning) return
        job?.cancel()
        // With a result already on screen only the folder being opened is given up.
        _state.value = state.copy(progress = null, isCancelled = state.usage == null)
    }

    private suspend fun run(path: String, onResult: (DiskUsage) -> Unit) {
        val analyzer = DiskAnalyzer(LocalReader)
        try {
            val usage = withContext(Dispatchers.IO) {
                val scope = this
                val updates = launch {
                    while (isActive) {
                        delay(PROGRESS_INTERVAL_MILLIS)
                        withContext(Dispatchers.Main) {
                            _state.value?.takeIf { it.isRunning }?.let { _state.value = it.copy(progress = analyzer.progress) }
                        }
                    }
                }
                try {
                    analyzer.analyze(path) { !scope.isActive }
                } finally {
                    updates.cancel()
                }
            }
            if (usage != null) onResult(usage)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.value = _state.value?.copy(progress = null, error = e.message ?: e.toString())
        }
    }

    /**
     * Deleting is a job of its own, in the background: once [path] is gone the numbers are
     * corrected ([file], deleted for good) or taken again.
     */
    fun onDeleting(path: String, file: LargeFile?) {
        viewModelScope.launch {
            repeat(DELETE_CHECKS) {
                delay(DELETE_CHECK_INTERVAL_MILLIS)
                if (withContext(Dispatchers.IO) { File(path).exists() }) return@repeat
                val state = _state.value ?: return@launch
                val usage = state.usage
                if (file != null && usage != null && !state.isRunning) {
                    _state.value = state.copy(usage = usage.without(file), trail = state.trail.map { it.without(file) })
                } else {
                    analyzeAgain()
                }
                return@launch
            }
        }
    }

    private object LocalReader : DiskAnalyzer.Reader {
        override fun read(folder: String, visitor: FolderVisitor): Boolean {
            if (LocalFolderReader.isVirtual(folder)) return true
            if (isOfAnotherApp(folder) && readAsExplorer(folder, visitor)) return true
            return LocalFolderReader.read(folder, visitor) && !hidesOtherApps(folder)
        }

        private fun isOfAnotherApp(folder: String): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            AppStoragePaths.isOfAnotherApp(folder, application.packageName)

        /** With root or Shizuku, as the file list does (#77); false, and nothing visited, without them. */
        private fun readAsExplorer(folder: String, visitor: FolderVisitor): Boolean {
            val paths = try {
                Paths.get(folder).newDirectoryStream().use { it.toList() }
            } catch (_: IOException) {
                return false
            } catch (_: DirectoryIteratorException) {
                return false
            }
            // Otherwise this is only what the app sees by itself.
            if (!isFileServiceInUse) return false
            for (path in paths) {
                val attributes = try {
                    path.readAttributes(BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                } catch (_: IOException) {
                    // Gone meanwhile.
                    continue
                }
                val name = path.fileName.toString()
                if (attributes.isDirectory) {
                    visitor.onFolder(name)
                } else {
                    visitor.onFile(name, if (attributes.isRegularFile) attributes.size() else 0)
                }
            }
            return true
        }

        /** Since Android 11 these list only what is of this app, without any error. */
        private fun hidesOtherApps(folder: String): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            (folder.endsWith("/Android/data") || folder.endsWith("/Android/obb"))
    }

    companion object {
        private const val PROGRESS_INTERVAL_MILLIS = 250L
        private const val DELETE_CHECK_INTERVAL_MILLIS = 500L
        private const val DELETE_CHECKS = 1200

        private val STORAGE_ROOT = Regex("/storage/emulated/\\d+|/storage/[^/]+|/sdcard")

        private fun spaceOf(path: String): Pair<Long, Long>? {
            if (!STORAGE_ROOT.matches(path.trimEnd('/'))) return null
            return try {
                val stat = StatFs(path)
                stat.totalBytes - stat.availableBytes to stat.totalBytes
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }
}
