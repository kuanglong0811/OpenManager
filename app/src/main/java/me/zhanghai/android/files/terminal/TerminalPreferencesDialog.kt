/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.terminal

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.SwitchCompat
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java8.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.filelist.FileListActivity
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import me.zhanghai.android.files.ui.bindToLifecycle
import me.zhanghai.android.files.viewer.text.FontFiles

class TerminalPreferencesDialog : DialogFragment() {

    var onSettingsChanged: (() -> Unit)? = null

    private var textFontValue: TextView? = null

    private val pickFont = registerForActivityResult(FileListActivity.OpenFileContract()) { path ->
        path?.let(::importFont)
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val ctx = requireContext()
        val builder = MaterialAlertDialogBuilder(ctx)
        builder.setTitle(R.string.terminal_pref_title)

        val container = LayoutInflater.from(ctx).inflate(
            R.layout.terminal_preferences_dialog,
            null,
            false
        )
        val palette = OpenManagerPalette.from(ctx)
        palette.applyToDialogSurface(container)
        applyCardTheme(container, palette)

        val textStartPathValue = container.findViewById<TextView>(R.id.textStartPathValue)
        val textFontSizeValue = container.findViewById<TextView>(R.id.textFontSizeValue)
        val textExpansionValue = container.findViewById<TextView>(R.id.textExpansionValue)
        val switchBlackTheme = container.findViewById<SwitchCompat>(R.id.switchBlackTheme)
        val switchRootSession = container.findViewById<SwitchCompat>(R.id.switchRootSession)

        // Init values
        textStartPathValue.text = TerminalSettings.getStartPath(ctx)
        textFontSizeValue.text = "${TerminalSettings.getFontSize(ctx)}sp"
        switchBlackTheme.isChecked = TerminalSettings.isKeepBlackTheme(ctx)
        switchRootSession.isChecked = TerminalSettings.isRootSession(ctx)

        fun updateExpansionStatus() {
            val isInstalled = TerminalExpansionManager.isTermexInstalled(ctx)
            if (isInstalled) {
                val ver = TerminalExpansionManager.getTermexVersion(ctx) ?: "v3.8 arm64"
                textExpansionValue.text = getString(R.string.terminal_pref_expansion_installed) + " ($ver)"
                textExpansionValue.setTextColor(Color.parseColor(if (palette.isDark) "#4CAF50" else "#2E7D32"))
            } else {
                textExpansionValue.text = getString(R.string.terminal_pref_expansion_not_installed)
                textExpansionValue.setTextColor(Color.parseColor(if (palette.isDark) "#FF9800" else "#E65100"))
            }
        }
        updateExpansionStatus()

        // Start path click
        container.findViewById<View>(R.id.layoutStartPath).setOnClickListener {
            val edit = EditText(ctx).apply {
                setText(TerminalSettings.getStartPath(ctx))
                setSelection(text.length)
            }
            val frame = FrameLayout(ctx).apply {
                val pad = (16 * resources.displayMetrics.density).toInt()
                setPadding(pad, 0, pad, 0)
                addView(edit)
            }
            MaterialAlertDialogBuilder(ctx)
                .setTitle(R.string.terminal_pref_start_path)
                .setView(frame)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    val path = edit.text.toString().trim()
                    if (path.isNotEmpty()) {
                        TerminalSettings.setStartPath(ctx, path)
                        textStartPathValue.text = path
                        onSettingsChanged?.invoke()
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

        // Font click
        textFontValue = container.findViewById(R.id.textFontValue)
        updateFontValue(ctx)
        container.findViewById<View>(R.id.layoutFont).setOnClickListener {
            val fonts = TerminalFonts.ALL
            val names = fonts.map { fontName(ctx, it, R.string.om_editor_font_custom) }.toTypedArray()
            MaterialAlertDialogBuilder(ctx)
                .setTitle(R.string.terminal_pref_font)
                .setSingleChoiceItems(names, fonts.indexOf(TerminalSettings.getFont(ctx))) { dialog, which ->
                    dialog.dismiss()
                    if (fonts[which] == TerminalFonts.CUSTOM) {
                        pickFont.launch(listOf(MimeType.ANY))
                    } else {
                        TerminalSettings.setFont(ctx, fonts[which])
                        updateFontValue(ctx)
                        onSettingsChanged?.invoke()
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

        // Font size click
        container.findViewById<View>(R.id.layoutFontSize).setOnClickListener {
            val sizes = arrayOf("11sp", "12sp", "13sp", "14sp", "15sp", "16sp", "18sp", "20sp", "24sp")
            val current = TerminalSettings.getFontSize(ctx)
            var selectedIdx = sizes.indexOfFirst { it.startsWith(current.toString()) }
            if (selectedIdx < 0) selectedIdx = 3

            MaterialAlertDialogBuilder(ctx)
                .setTitle(R.string.terminal_pref_font_size)
                .setSingleChoiceItems(sizes, selectedIdx) { dialog, which ->
                    val sizeVal = sizes[which].replace("sp", "").toIntOrNull() ?: 14
                    TerminalSettings.setFontSize(ctx, sizeVal)
                    textFontSizeValue.text = "${sizeVal}sp"
                    onSettingsChanged?.invoke()
                    dialog.dismiss()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

        val switchInstantTyping = container.findViewById<SwitchCompat>(R.id.switchInstantTyping)
        val switchPredictiveEcho = container.findViewById<SwitchCompat>(R.id.switchPredictiveEcho)
        switchInstantTyping.isChecked = TerminalSettings.isInstantTyping(ctx)
        switchPredictiveEcho.isChecked = TerminalSettings.isPredictiveEcho(ctx)
        switchInstantTyping.setOnCheckedChangeListener { _, isChecked ->
            TerminalSettings.setInstantTyping(ctx, isChecked)
            onSettingsChanged?.invoke()
        }
        switchPredictiveEcho.setOnCheckedChangeListener { _, isChecked ->
            TerminalSettings.setPredictiveEcho(ctx, isChecked)
            onSettingsChanged?.invoke()
        }

        // Black theme toggle
        switchBlackTheme.setOnCheckedChangeListener { _, isChecked ->
            TerminalSettings.setKeepBlackTheme(ctx, isChecked)
            onSettingsChanged?.invoke()
        }

        // Session and path bar toggle
        val switchStatusBar = container.findViewById<SwitchCompat>(R.id.switchStatusBar)
        switchStatusBar.isChecked = TerminalSettings.isStatusBar(ctx)
        switchStatusBar.setOnCheckedChangeListener { _, isChecked ->
            TerminalSettings.setStatusBar(ctx, isChecked)
            onSettingsChanged?.invoke()
        }

        // Root session toggle
        switchRootSession.setOnCheckedChangeListener { buttonView, isChecked ->
            if (isChecked) {
                if (!TerminalExpansionManager.isRootAvailable()) {
                    buttonView.isChecked = false
                    Toast.makeText(ctx, R.string.terminal_pref_root_not_found, Toast.LENGTH_LONG).show()
                    return@setOnCheckedChangeListener
                }
            }
            TerminalSettings.setRootSession(ctx, isChecked)
            onSettingsChanged?.invoke()
        }

        // Expansion pack click: shows complete installer dialog if not installed
        container.findViewById<View>(R.id.layoutExpansion).setOnClickListener {
            if (!TerminalExpansionManager.isTermexInstalled(ctx)) {
                TerminalExpansionManager.showExpansionInstallerDialog(requireActivity()) {
                    updateExpansionStatus()
                    onSettingsChanged?.invoke()
                }
            } else {
                Toast.makeText(ctx, R.string.om_termex_already_installed, Toast.LENGTH_SHORT).show()
            }
        }

        builder.setView(container)
        builder.setPositiveButton(android.R.string.ok, null)
        return builder.create().bindToLifecycle(this)
    }

    private fun fontName(context: Context, font: String, custom: Int): String = context.getString(
        when (font) {
            TerminalFonts.SYSTEM -> R.string.om_editor_font_system_mono
            TerminalFonts.CUSTOM -> custom
            else -> R.string.terminal_pref_font_default
        }
    )

    private fun updateFontValue(context: Context) {
        textFontValue?.text = fontName(context, TerminalSettings.getFont(context), R.string.om_editor_font_custom_name)
    }

    private fun importFont(path: Path) {
        val context = requireContext().applicationContext
        lifecycleScope.launch {
            val file = TerminalFonts.customFile(context)
            val fixedWidth = withContext(Dispatchers.IO) {
                if (FontFiles.copy(path, file)) TerminalFonts.isFixedWidth(Typeface.createFromFile(file)) else null
            }
            if (fixedWidth == null) {
                Toast.makeText(context, R.string.om_editor_font_invalid, Toast.LENGTH_SHORT).show()
                return@launch
            }
            TerminalSettings.setFont(context, TerminalFonts.CUSTOM)
            updateFontValue(context)
            onSettingsChanged?.invoke()
            if (!fixedWidth) Toast.makeText(context, R.string.om_term_font_not_mono, Toast.LENGTH_LONG).show()
        }
    }

    private fun applyCardTheme(container: View, palette: OpenManagerPalette) {
        val density = resources.displayMetrics.density
        val strokePx = (1f * density).toInt().coerceAtLeast(1)
        val radiusPx = 12f * density
        val cardIds = intArrayOf(
            R.id.cardEnvSection,
            R.id.cardDisplaySection,
            R.id.cardSystemSection
        )
        for (id in cardIds) {
            val card = container.findViewById<ViewGroup>(id) ?: continue
            card.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = radiusPx
                setColor(palette.cardBg)
                setStroke(strokePx, palette.dividerLineColor)
            }
            for (i in 0 until card.childCount) {
                val child = card.getChildAt(i)
                if (child.tag == "om_divider") {
                    child.setBackgroundColor(palette.dividerLineColor)
                }
            }
        }
        val headerIds = intArrayOf(
            R.id.labelEnvSection,
            R.id.labelDisplaySection,
            R.id.labelSystemSection
        )
        for (id in headerIds) {
            container.findViewById<TextView>(id)?.setTextColor(palette.accentColor)
        }
        container.findViewById<TextView>(R.id.textFontSizeValue)?.setTextColor(palette.accentColor)
        container.findViewById<TextView>(R.id.textFontValue)?.setTextColor(palette.accentColor)
    }
}
