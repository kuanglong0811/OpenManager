/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.theme.custom

import android.content.Context
import android.util.AttributeSet
import com.takisoft.preferencex.PreferenceFragmentCompat
import me.zhanghai.android.files.colorpicker.ColorPreferenceDialogFragment

/** The color that the backgrounds take. The first one is that of the theme, without any. */
class BackgroundColorPreference(context: Context, attrs: AttributeSet?) : ThemeColorPreference(context, attrs) {
    init {
        val isDark = OpenManagerPalette.isDarkModeActive(context)
        entryValues = entryValues.copyOf().also {
            it[0] = OpenManagerPalette.compute(isDark, false, it[0]).activePanelBg
        }
    }

    companion object {
        init {
            PreferenceFragmentCompat.registerPreferenceFragment(
                BackgroundColorPreference::class.java, ColorPreferenceDialogFragment::class.java
            )
        }
    }
}
