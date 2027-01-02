/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.diskanalysis

import android.os.Bundle
import android.os.Environment
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.widget.Toolbar
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java8.nio.file.Path
import java8.nio.file.Paths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.loadFileItem
import me.zhanghai.android.files.filejob.FileJobService
import me.zhanghai.android.files.filelist.ConfirmDeleteFilesDialogFragment
import me.zhanghai.android.files.filelist.FileItemSet
import me.zhanghai.android.files.filelist.FileListActivity
import me.zhanghai.android.files.filelist.fileItemSetOf
import me.zhanghai.android.files.filelist.isInsideRecycleBin
import me.zhanghai.android.files.provider.root.DeadManProtectionManager
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import me.zhanghai.android.files.ui.applyEdgeToEdgeInsets
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.valueCompat
import java.io.File
import java.io.IOException

class DiskAnalysisFragment : Fragment(), ConfirmDeleteFilesDialogFragment.Listener, DiskAnalysisAdapter.Listener {
    private lateinit var viewModel: DiskAnalysisViewModel
    private lateinit var toolbar: Toolbar
    private lateinit var adapter: DiskAnalysisAdapter
    private lateinit var recyclerView: RecyclerView
    private lateinit var refreshItem: MenuItem

    private val leaveFolderCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            viewModel.leaveFolder()
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val context = requireContext()
        val palette = OpenManagerPalette.from(context)
        val density = resources.displayMetrics.density
        toolbar = Toolbar(context).apply {
            setBackgroundColor(palette.toolbarBg)
            setTitleTextColor(palette.textPrimary)
            setSubtitleTextColor(palette.textSecondary)
            setTitle(R.string.om_disk_analysis_title)
            setNavigationIcon(R.drawable.arrow_back_icon_white_24dp)
            navigationIcon?.setTint(palette.iconTint)
            setNavigationOnClickListener { requireActivity().finish() }
            minimumHeight = (56 * density).toInt()
            menu.add(R.string.om_disk_choose).apply {
                setIcon(R.drawable.sd_card_icon_white_24dp)
                icon?.mutate()?.setTint(palette.iconTint)
                setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                setOnMenuItemClickListener { chooseFolder(); true }
            }
            refreshItem = menu.add(Menu.NONE, Menu.NONE, Menu.NONE, R.string.refresh).apply {
                setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
                setOnMenuItemClickListener { viewModel.analyzeAgain(); true }
            }
        }
        adapter = DiskAnalysisAdapter(palette, this)
        recyclerView = RecyclerView(context).apply {
            id = R.id.diskAnalysisList
            layoutManager = LinearLayoutManager(context)
            adapter = this@DiskAnalysisFragment.adapter
            itemAnimator = null
            clipToPadding = false
        }
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.screenBg)
            addView(toolbar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(recyclerView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            toolbar.applyEdgeToEdgeInsets(applyTop = true, applyHorizontal = true)
            recyclerView.applyEdgeToEdgeInsets(applyBottom = true, applyHorizontal = true)
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewModel = ViewModelProvider(this)[DiskAnalysisViewModel::class.java]
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, leaveFolderCallback)
        var shownFolder: String? = null
        viewModel.state.observe(viewLifecycleOwner) { state ->
            toolbar.subtitle = state.path
            refreshItem.isEnabled = !state.isRunning
            leaveFolderCallback.isEnabled = state.trail.size > 1
            adapter.show(state, requireContext())
            val folder = state.trail.lastOrNull()?.path
            if (shownFolder != null && folder != null && folder != shownFolder) {
                // Its folders, not wherever the ones before were scrolled to.
                val position = adapter.foldersPosition
                if (position >= 0) {
                    (recyclerView.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(position, 0)
                }
            }
            shownFolder = folder
        }
        if (viewModel.state.value == null) {
            viewModel.analyze(arguments?.getString(DiskAnalysisActivity.EXTRA_PATH) ?: internalStorage)
        }
    }

    @Suppress("DEPRECATION")
    private val internalStorage: String get() = Environment.getExternalStorageDirectory().path

    /** The storages of the phone and the folder of the file list. */
    private fun chooseFolder() {
        val choices = LinkedHashMap<String, String>()
        choices[internalStorage] = getString(R.string.om_nav_internal_storage)
        for (directory in requireContext().getExternalFilesDirs(null)) {
            val volume = directory?.path?.substringBefore("/Android/data", "").orEmpty()
            if (volume.isNotEmpty() && volume !in choices) {
                choices[volume] = getString(R.string.om_sd_card_named, volume.substringAfterLast('/'))
            }
        }
        arguments?.getString(DiskAnalysisActivity.EXTRA_CURRENT_FOLDER)?.let {
            if (it !in choices) choices[it] = getString(R.string.om_disk_current_folder, it)
        }
        val paths = choices.keys.toList()
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.om_disk_choose)
            .setItems(choices.values.toTypedArray()) { _, which -> viewModel.analyze(paths[which]) }
            .show()
    }

    override fun onCancelAnalysis() = viewModel.cancel()

    override fun onOpenFolder(folder: FolderUsage) = viewModel.openFolder(folder)

    override fun onLeaveFolder() {
        viewModel.leaveFolder()
    }

    override fun onFolderOptions(folder: FolderUsage) = showOptions(folder.path, folder.name)

    override fun onFileOptions(file: LargeFile) = showOptions(file.path, file.name)

    override fun onShowUnreadable(usage: DiskUsage) {
        val more = usage.unreadableCount - usage.unreadable.size
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.om_disk_unreadable_title)
            .setMessage(usage.unreadable.joinToString("\n") + if (more > 0) "\n… +$more" else "")
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun showOptions(path: String, name: String) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(name)
            .setItems(arrayOf(getString(R.string.om_smart_open_location), getString(R.string.delete))) { _, which ->
                if (which == 0) openLocation(path) else confirmDelete(Paths.get(path))
            }
            .show()
    }

    /** In the file list this screen was opened from, with the file or folder in view. */
    private fun openLocation(path: String) {
        startActivity(FileListActivity.createLocateFileIntent(requireContext(), Paths.get(path)))
    }

    /** The same question as in the file list, and here always: it is easy to tap the wrong row. */
    private fun confirmDelete(path: Path) {
        if (DeadManProtectionManager.refuseWholeTree(requireActivity(), listOf(path), "rm -rf")) return
        if (DeadManProtectionManager.isDfrootProtectionActive(requireContext()) &&
            DeadManProtectionManager.isProtectedFromModification(path)
        ) {
            DeadManProtectionManager.showDirtyFlagProtectionDialog(requireActivity())
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val file = try {
                withContext(Dispatchers.IO) { path.loadFileItem() }
            } catch (e: IOException) {
                showToast(e.message ?: e.toString())
                return@launch
            }
            if (!childFragmentManager.isStateSaved) {
                ConfirmDeleteFilesDialogFragment.show(fileItemSetOf(file), this@DiskAnalysisFragment)
            }
        }
    }

    override fun deleteFiles(files: FileItemSet) {
        deleteFiles(files, Settings.isRecycleBinActive && Settings.MOVE_TO_RECYCLE_BIN_DEFAULT.valueCompat)
    }

    override fun deleteFiles(files: FileItemSet, moveToRecycleBin: Boolean) {
        val paths = files.map { it.path }
        val toRecycleBin = moveToRecycleBin && Settings.isRecycleBinActive && files.none { it.isInsideRecycleBin }
        if (toRecycleBin) {
            val recycleBin = Settings.recycleBinDirectory
            File(recycleBin.toString()).apply {
                mkdirs()
                runCatching { File(this, ".nomedia").createNewFile() }
            }
            FileJobService.move(paths, recycleBin, requireContext())
            showToast(getString(R.string.files_moved_to_recycle_bin_toast))
        } else {
            FileJobService.delete(paths, requireContext())
        }
        val usage = viewModel.state.value?.usage
        for (path in paths) {
            // In the recycle bin it still takes space, only somewhere else.
            val file = if (toRecycleBin) null else usage?.largestFiles?.firstOrNull { it.path == path.toString() }
            viewModel.onDeleting(path.toString(), file)
        }
    }
}
