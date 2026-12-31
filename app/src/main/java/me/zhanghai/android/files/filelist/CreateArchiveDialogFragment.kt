/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.app.ActivityManager
import android.app.Dialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import androidx.annotation.StringRes
import androidx.appcompat.widget.ListPopupWindow
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputLayout
import kotlinx.parcelize.Parcelize
import me.zhanghai.android.files.R
import me.zhanghai.android.files.filejob.NativeExtractor
import me.zhanghai.android.files.databinding.CreateArchiveDialogBinding
import me.zhanghai.android.files.databinding.NameDialogNameIncludeBinding
import me.zhanghai.android.files.provider.archive.archiver.ArchiveFormat
import me.zhanghai.android.files.provider.archive.archiver.CompressionLevels
import me.zhanghai.android.files.provider.archive.archiver.SplitNames
import me.zhanghai.android.files.provider.archive.archiver.VolumeSizes
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.dpToDimensionPixelSize
import me.zhanghai.android.files.util.hideTextInputLayoutErrorOnTextChange
import me.zhanghai.android.files.util.putArgs
import me.zhanghai.android.files.util.setTextWithSelection
import me.zhanghai.android.files.util.show
import me.zhanghai.android.files.util.showSoftInput
import me.zhanghai.android.files.util.takeIfNotEmpty
import me.zhanghai.android.files.util.valueCompat
import me.zhanghai.android.libarchive.Archive

class CreateArchiveDialogFragment : FileNameDialogFragment() {
    private val args by args<Args>()

    override val binding: Binding
        get() = super.binding as Binding

    private val views: CreateArchiveDialogBinding
        get() = binding.views

    override val listener: Listener
        get() = super.listener as Listener

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val dialog = super.onCreateDialog(savedInstanceState)

        if (savedInstanceState == null) {
            val files = args.files
            var name: String? = null
            if (files.size == 1) {
                name = files.single().path.fileName.toString()
            } else {
                val parent = files.mapTo(mutableSetOf()) { it.path.parent }.singleOrNull()
                if (parent != null && parent.nameCount > 0) {
                    name = parent.fileName.toString()
                }
            }
            name?.let { binding.nameEdit.setTextWithSelection(it) }
            selectedLevel = Settings.CREATE_ARCHIVE_LEVEL.valueCompat
                .coerceIn(0, CompressionLevels.COUNT - 1)
        } else {
            selectedLevel = savedInstanceState.getInt(STATE_LEVEL, CompressionLevels.NORMAL)
            selectedVolume = savedInstanceState.getInt(STATE_VOLUME, VOLUME_OFF)
            selectedUnit = savedInstanceState.getInt(STATE_UNIT, UNIT_SIZES.indexOf(VolumeSizes.MB))
        }
        // The line these keep for a message is room for the formats: an error brings it back.
        binding.nameLayout.isHelperTextEnabled = false
        binding.nameLayout.isErrorEnabled = false
        // It did nothing, and the extension that the archive will get needs the room.
        binding.nameLayout.startIconDrawable = null

        val units = resources.getStringArray(R.array.om_archive_split_units)
        val volumes = buildList {
            add(getString(R.string.om_archive_split_off))
            VolumeSizes.PRESETS.mapTo(this) { size ->
                val unit = UNIT_SIZES.indexOfLast { size % it == 0L }
                "${size / UNIT_SIZES[unit]} ${units[unit]}"
            }
            add(getString(R.string.om_archive_split_custom))
        }.toTypedArray()
        views.levelEdit.setUpList(
            views.levelLayout, resources.getStringArray(R.array.file_create_archive_level_entries), selectedLevel
        ) { selectedLevel = it }
        views.volumeEdit.setUpList(views.volumeLayout, volumes, selectedVolume) {
            selectedVolume = it
            updateViews()
            if (it == VOLUME_CUSTOM) {
                views.volumeSizeEdit.requestFocus()
                views.volumeSizeEdit.post { if (isAdded) views.volumeSizeEdit.showSoftInput() }
            }
        }
        views.volumeUnitEdit.setUpList(views.volumeUnitLayout, units, selectedUnit) {
            selectedUnit = it
            views.volumeSizeLayout.error = null
        }
        views.volumeSizeEdit.hideTextInputLayoutErrorOnTextChange(views.volumeSizeLayout)
        // The compressors that hold one file and no names. Not a link: it is archived as a link.
        val isSingleFile = args.files.singleOrNull()?.attributesNoFollowLinks?.isRegularFile == true
        for ((id, format) in FORMATS) {
            if (format.isSingleFile) views.typeGroup.setOffered(id, isSingleFile)
        }
        views.typeGroup.isExpanded = savedInstanceState?.getBoolean(STATE_EXPANDED) == true
        views.typeGroup.setOnCheckedChangeListener { _, _ -> updateViews() }
        updateViews()
        return dialog
    }

    /**
     * Shows [items] when tapped, with [selected] chosen. The list is a window of its own above the
     * keyboard: the one of the field needed the keyboard closed first, so it took a moment to open
     * and the dialog fell to the middle of the screen (TG #1335).
     */
    private fun MaterialAutoCompleteTextView.setUpList(
        layout: TextInputLayout,
        items: Array<String>,
        selected: Int,
        onSelected: (Int) -> Unit
    ) {
        // onSaveInstanceState() has it.
        isSaveEnabled = false
        isFocusable = false
        setText(items[selected], false)
        var checked = selected
        val popup = ListPopupWindow(requireContext()).apply {
            setAdapter(ArrayAdapter(requireContext(), R.layout.create_archive_list_item, items))
            anchorView = layout
            isModal = true
            inputMethodMode = ListPopupWindow.INPUT_METHOD_NOT_NEEDED
            // The fields are side by side: some levels are longer than half of the dialog.
            width = dpToDimensionPixelSize(LIST_WIDTH_DP)
        }
        popup.setOnItemClickListener { _, _, position, _ ->
            popup.dismiss()
            checked = position
            setText(items[position], false)
            onSelected(position)
        }
        val show = View.OnClickListener {
            if (popup.isShowing) return@OnClickListener
            popup.show()
            popup.setSelection(checked)
        }
        setOnClickListener(show)
        layout.setEndIconOnClickListener(show)
        setOnTouchListener { view, event ->
            // Before the field, which would open its own list.
            if (event.actionMasked == MotionEvent.ACTION_UP) view.performClick()
            true
        }
        lists += popup
    }

    private val lists = mutableListOf<ListPopupWindow>()

    override fun onDestroyView() {
        super.onDestroyView()

        lists.forEach { it.dismiss() }
        lists.clear()
    }

    /**
     * As wide as the screen: the dialog has more in it than the ones that ask only for a name, and
     * most of it had to be scrolled (TG #1302).
     */
    override fun onPrepareDialogBuilder(builder: MaterialAlertDialogBuilder) {
        val inset = dpToDimensionPixelSize(INSET_DP)
        builder.setBackgroundInsetStart(inset).setBackgroundInsetEnd(inset)
    }

    override fun onStart() {
        super.onStart()

        dialog?.window?.setLayout(
            minOf(resources.displayMetrics.widthPixels, dpToDimensionPixelSize(MAX_WIDTH_DP)),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    private var selectedLevel = CompressionLevels.NORMAL

    /** [VOLUME_OFF], one of [VolumeSizes.PRESETS] from 1 on, or [VOLUME_CUSTOM]. */
    private var selectedVolume = VOLUME_OFF

    private var selectedUnit = UNIT_SIZES.indexOf(VolumeSizes.MB)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (args.files.isEmpty()) {
            // The selection was too large to save and the process died: there is nothing to act on.
            dismissAllowingStateLoss()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // Without a dialog there are no views yet.
        dialog?.let { outState.putBoolean(STATE_EXPANDED, views.typeGroup.isExpanded) }
        outState.putInt(STATE_LEVEL, selectedLevel)
        outState.putInt(STATE_VOLUME, selectedVolume)
        outState.putInt(STATE_UNIT, selectedUnit)
    }

    @StringRes
    override val titleRes: Int = R.string.file_create_archive_title

    override fun onInflateBinding(inflater: LayoutInflater): NameDialogFragment.Binding =
        Binding.inflate(inflater)

    /** Null for MDict, which om-extract writes. */
    private val format: ArchiveFormat?
        get() {
            val checkedId = views.typeGroup.checkedRadioButtonId
            if (checkedId == R.id.mdictRadio) return null
            return FORMATS[checkedId] ?: throw AssertionError(checkedId)
        }

    override val name: String
        get() {
            // MdxBuilder text (dict.txt) -> dict.mdx; files and folders -> .mdd.
            val format = format ?: return if (isMdxSource) {
                "${super.name.removeSuffix(".txt").removeSuffix(".TXT")}.mdx"
            } else {
                "${super.name}.mdd"
            }
            return "${super.name}.${format.extension}"
        }

    private val isMdxSource: Boolean
        get() = args.files.singleOrNull()?.let {
            !it.attributes.isDirectory && it.path.fileName.toString().endsWith(".txt", ignoreCase = true)
        } == true

    /** [VolumeSizes.NONE] when it is not split, null when the size that was typed is not valid. */
    private val volumeSize: Long?
        get() = when {
            format?.isSplitSupported != true || selectedVolume == VOLUME_OFF -> VolumeSizes.NONE
            selectedVolume == VOLUME_CUSTOM ->
                VolumeSizes.parse(views.volumeSizeEdit.text.toString(), UNIT_SIZES[selectedUnit])
            else -> VolumeSizes.PRESETS[selectedVolume - 1]
        }

    private fun updateViews() {
        val format = format
        // What a format does not have is turned off in its place: hiding it made the dialog jump
        // each time another format was chosen (TG #1335).
        views.passwordLayout.isEnabled = format?.isPasswordSupported == true
        views.levelLayout.isEnabled = format?.hasLevel == true
        val isSplitSupported = format?.isSplitSupported == true
        views.volumeLayout.isEnabled = isSplitSupported
        // Text packed as MDict changes its extension instead of getting one more.
        binding.nameLayout.suffixText = when {
            format != null -> ".${format.extension}"
            isMdxSource -> null
            else -> ".mdd"
        }
        views.volumeSizeRow.isVisible = isSplitSupported && selectedVolume == VOLUME_CUSTOM
        views.mdictHint.isGone = format != null
    }

    override fun isNameValid(name: String): Boolean {
        val volumeSize = volumeSize
        if (volumeSize == null) {
            views.volumeSizeLayout.error = getString(R.string.om_archive_split_size_error)
            views.volumeSizeEdit.requestFocus()
            return false
        }
        // "a.7z" itself is not made when it is split.
        return super.isNameValid(
            if (volumeSize != VolumeSizes.NONE) SplitNames.numberedName(name, 0) else name
        )
    }

    override fun onOk(name: String) {
        val format = format
        if (format == null) {
            listener.archive(
                args.files, name, NativeExtractor.FORMAT_MDICT, Archive.FILTER_NONE, null,
                CompressionLevels.LIBARCHIVE_DEFAULT, VolumeSizes.NONE
            )
            return
        }
        val password = if (format.isPasswordSupported) {
            views.passwordEdit.text!!.toString().takeIfNotEmpty()
        } else {
            null
        }
        Settings.CREATE_ARCHIVE_LEVEL.putValue(selectedLevel)
        val totalRam = ActivityManager.MemoryInfo().also {
            requireContext().getSystemService(ActivityManager::class.java)?.getMemoryInfo(it)
        }.totalMem
        val level = CompressionLevels.libarchiveLevel(
            selectedLevel, format.format, format.filter, totalRam
        )
        listener.archive(
            args.files, name, format.format, format.filter, password, level,
            volumeSize ?: VolumeSizes.NONE
        )
    }

    companion object {
        private const val STATE_EXPANDED = "om_create_archive_types_expanded"
        private const val STATE_LEVEL = "om_create_archive_level"
        private const val STATE_VOLUME = "om_create_archive_volume"
        private const val STATE_UNIT = "om_create_archive_volume_unit"

        private const val INSET_DP = 8
        private const val LIST_WIDTH_DP = 224
        private const val MAX_WIDTH_DP = 560

        /** In the order of R.array.om_archive_split_units. */
        private val UNIT_SIZES = listOf(VolumeSizes.KB, VolumeSizes.MB, VolumeSizes.GB)

        private const val VOLUME_OFF = 0
        private val VOLUME_CUSTOM = VolumeSizes.PRESETS.size + 1

        private val FORMATS = mapOf(
            R.id.zipRadio to ArchiveFormat.ZIP,
            R.id.sevenZRadio to ArchiveFormat.SEVEN_Z,
            R.id.omRadio to ArchiveFormat.OM,
            R.id.tarRadio to ArchiveFormat.TAR,
            R.id.tarGzRadio to ArchiveFormat.TAR_GZ,
            R.id.tarXzRadio to ArchiveFormat.TAR_XZ,
            R.id.tarZstRadio to ArchiveFormat.TAR_ZST,
            R.id.tarBz2Radio to ArchiveFormat.TAR_BZ2,
            R.id.tarLz4Radio to ArchiveFormat.TAR_LZ4,
            R.id.gzRadio to ArchiveFormat.GZ,
            R.id.xzRadio to ArchiveFormat.XZ,
            R.id.zstRadio to ArchiveFormat.ZST,
            R.id.bz2Radio to ArchiveFormat.BZ2,
            R.id.lz4Radio to ArchiveFormat.LZ4
        )

        fun show(files: FileItemSet, fragment: Fragment) {
            CreateArchiveDialogFragment().putArgs(Args(files)).show(fragment)
        }
    }

    @Parcelize
    class Args(val files: FileItemSet) : ParcelableArgs

    protected class Binding private constructor(
        val views: CreateArchiveDialogBinding,
        nameBinding: NameDialogNameIncludeBinding
    ) : NameDialogFragment.Binding(views.root, nameBinding.nameLayout, nameBinding.nameEdit) {
        companion object {
            fun inflate(inflater: LayoutInflater): Binding {
                val views = CreateArchiveDialogBinding.inflate(inflater)
                return Binding(views, NameDialogNameIncludeBinding.bind(views.root))
            }
        }
    }

    interface Listener : FileNameDialogFragment.Listener {
        fun archive(
            files: FileItemSet, name: String, format: Int, filter: Int, password: String?, level: Int,
            volumeSize: Long
        )
    }
}
