/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.fileproperties

import android.app.Dialog
import android.os.Bundle
import android.text.TextUtils
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import androidx.appcompat.app.AppCompatDialogFragment
import androidx.fragment.app.Fragment
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.parcelize.Parcelize
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.file.asFileSize
import me.zhanghai.android.files.filejob.FolderCount
import me.zhanghai.android.files.filelist.FileIconHelper
import me.zhanghai.android.files.filelist.FileItemSet
import me.zhanghai.android.files.filelist.name
import me.zhanghai.android.files.filelist.toUserFriendlyString
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import me.zhanghai.android.files.ui.dismissSafely
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.putArgs
import me.zhanghai.android.files.util.show
import me.zhanghai.android.files.util.viewModels

/** What several selected files and folders take, all together and each of them. */
class SelectionPropertiesDialogFragment : AppCompatDialogFragment() {
    private val args by args<Args>()

    private val viewModel by viewModels { { SelectionViewModel(args.files.toList()) } }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val context = requireContext()
        val files = args.files.toList()
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_mt_file_properties, null)
        val palette = OpenManagerPalette.from(context)
        files.firstOrNull()?.let {
            view.findViewById<ImageView>(R.id.ivPropIcon).setImageResource(FileIconHelper.getIconRes(it))
        }
        view.findViewById<TextView>(R.id.tvPropTitle).text = getString(R.string.om_items_selected, files.size)
        view.findViewById<TextView>(R.id.tvPropSubtitle).apply {
            // In the results of a search they may come from several folders.
            val parents = files.map { it.path.parent }.distinct()
            text = parents.singleOrNull()?.toUserFriendlyString()
            ellipsize = TextUtils.TruncateAt.MIDDLE
            visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
        }

        val table = view.findViewById<TableLayout>(R.id.tableProperties)
        val padding = (4 * resources.displayMetrics.density).toInt()
        fun addRow(label: String, value: String, isValueWide: Boolean): TextView {
            fun cell(content: String, isWide: Boolean) = TextView(context).apply {
                layoutParams = TableRow.LayoutParams(
                    if (isWide) 0 else TableRow.LayoutParams.WRAP_CONTENT, TableRow.LayoutParams.WRAP_CONTENT,
                    if (isWide) 1f else 0f
                )
                text = content
                textSize = 13f
                setPaddingRelative(0, padding, 3 * padding, padding)
            }
            val labelCell = cell(label, !isValueWide).apply {
                setTextColor(palette.textSecondary)
                if (!isValueWide) {
                    isSingleLine = true
                    ellipsize = TextUtils.TruncateAt.MIDDLE
                }
            }
            val valueCell = cell(value, isValueWide).apply { setTextColor(palette.textPrimary) }
            table.addView(TableRow(context).apply {
                addView(labelCell)
                addView(valueCell)
            })
            return valueCell
        }

        val calculating = getString(R.string.om_prop_calculating)
        val totalText = addRow(getString(R.string.file_properties_basic_contents), calculating, true)
        val sizeTexts = files.take(SHOWN_MAX).map { addRow(it.name, "…", false) }
        if (files.size > SHOWN_MAX) addRow("+${files.size - SHOWN_MAX}", "", false)

        viewModel.count.observe(this) { count ->
            val size = count.total.bytes.asFileSize().formatHumanReadable(context)
            totalText.text =
                getString(R.string.om_props_folders_files_size, count.total.folders, count.total.files, size) +
                    if (count.isDone) "" else " …"
            for ((text, bytes) in sizeTexts.zip(count.sizes)) {
                text.text = bytes.asFileSize().formatHumanReadable(context)
            }
        }

        val dialog = MaterialAlertDialogBuilder(context).setView(view).create()
        view.findViewById<Button>(R.id.btnPropAction4).apply {
            setText(android.R.string.ok)
            setOnClickListener { dialog.dismissSafely() }
        }
        palette.applyToDialogSurface(view)
        return dialog
    }

    /** [sizes]: of the first files, in their order, as far as they are known. */
    class Count(val total: FolderCount, val sizes: List<Long>, val isDone: Boolean)

    /** Counts once, also when the screen turns meanwhile. */
    class SelectionViewModel(files: List<FileItem>) : ViewModel() {
        private val _count = MutableLiveData<Count>()
        val count: LiveData<Count>
            get() = _count

        init {
            viewModelScope.launch(Dispatchers.IO) {
                var total = FolderCount()
                val sizes = ArrayList<Long>(files.size)
                for (file in files) {
                    if (!isActive) return@launch
                    val attributes = file.attributesNoFollowLinks
                    val item = if (attributes.isDirectory) {
                        val inside = FolderCount.of(file.path) {
                            _count.postValue(Count(total + it + FolderCount(folders = 1), sizes.toList(), false))
                            isActive
                        }
                        inside + FolderCount(folders = 1)
                    } else {
                        FolderCount(files = 1, bytes = attributes.size().coerceAtLeast(0))
                    }
                    total += item
                    if (sizes.size < SHOWN_MAX) sizes += item.bytes
                }
                _count.postValue(Count(total, sizes, true))
            }
        }
    }

    @Parcelize
    class Args(val files: FileItemSet) : ParcelableArgs

    companion object {
        private const val SHOWN_MAX = 100

        fun show(files: FileItemSet, fragment: Fragment) {
            SelectionPropertiesDialogFragment().putArgs(Args(files)).show(fragment)
        }
    }
}
