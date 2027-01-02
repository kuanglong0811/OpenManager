/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.music

import android.app.Activity
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import me.zhanghai.android.files.theme.custom.OpenManagerPalette

/** The pieces that [MusicScreen] is made of, in the colors of the app. */
internal class MusicViews(val activity: Activity) {
    val palette = OpenManagerPalette.from(activity)

    fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()

    fun text(size: Float = 13f, color: Int = palette.textSecondary, isBold: Boolean = false, lines: Int = 1) = TextView(activity).apply {
        textSize = size
        setTextColor(color)
        if (isBold) typeface = Typeface.DEFAULT_BOLD
        if (lines == 1) isSingleLine = true else maxLines = lines
        ellipsize = TextUtils.TruncateAt.END
    }

    /** What is seen when something is touched. */
    fun ripple(isRound: Boolean = false): Drawable? {
        val value = TypedValue()
        val attribute = if (isRound) android.R.attr.selectableItemBackgroundBorderless else android.R.attr.selectableItemBackground
        activity.theme.resolveAttribute(attribute, value, true)
        return if (value.resourceId != 0) activity.getDrawable(value.resourceId) else null
    }

    fun box(color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }

    fun icon(icon: MusicIcon, color: Int = palette.iconTint, sizeDp: Int = 24): Drawable = icon.drawable(activity, color, sizeDp)

    fun iconButton(icon: MusicIcon, label: String, color: Int = palette.iconTint, onClick: () -> Unit) = ImageView(activity).apply {
        setImageDrawable(icon(icon, color))
        scaleType = ImageView.ScaleType.CENTER
        contentDescription = label
        background = ripple(true)
        setOnClickListener { onClick() }
    }

    fun pill(button: Button, isMain: Boolean) = text(13.5f, if (isMain) palette.onAccentColor else palette.textPrimary, true).apply {
        gravity = Gravity.CENTER
        minHeight = dp(40)
        setPadding(dp(16), 0, dp(18), 0)
        background = box(if (isMain) palette.accentColor else palette.cardBg, 20)
        foreground = ripple()
        clipToOutline = true
        paint(this, button, isMain)
    }

    fun paint(view: TextView, button: Button, isMain: Boolean) {
        view.text = button.label
        val color = if (isMain) palette.onAccentColor else palette.textPrimary
        view.setCompoundDrawablesRelativeWithIntrinsicBounds(button.icon?.let { icon(it, color, 20) }, null, null, null)
        view.compoundDrawablePadding = dp(6)
        view.setOnClickListener { button.onClick() }
    }

    fun cover(sizeDp: Int) = ImageView(activity).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
        setBackgroundColor(palette.cardBg)
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                // Artists are round.
                val radius = if (view.isActivated) view.width / 2f else dp(6).toFloat()
                outline.setRoundRect(0, 0, view.width, view.height, radius)
            }
        }
    }

    fun field(hint: String, onType: (String) -> Unit, onSearch: (String) -> Unit) = EditText(activity).apply {
        this.hint = hint
        textSize = 15f
        setTextColor(palette.textPrimary)
        setHintTextColor(palette.textSecondary)
        inputType = InputType.TYPE_CLASS_TEXT
        imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        background = null
        setPadding(dp(16), 0, dp(8), 0)
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable) = onType(s.toString())
        })
        setOnEditorActionListener { view, _, _ ->
            onSearch(view.text.toString())
            true
        }
    }

    fun fieldRow(field: EditText, onSearch: () -> Unit): View {
        val box = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = box(palette.cardBg, 24)
            addView(field, LinearLayout.LayoutParams(0, dp(48), 1f))
            addView(iconButton(MusicIcon.SEARCH, MusicTexts.SEARCH.get()) { onSearch() }, LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        return LinearLayout(activity).apply {
            setPadding(dp(12), dp(10), dp(12), dp(6))
            addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)))
        }
    }

    inner class Tabs(private val all: List<Pair<MusicIcon, MusicTexts>>, onSelect: (Int) -> Unit) {
        private val labels = all.mapIndexed { i, (_, label) ->
            text(11.5f).apply {
                text = label.get()
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, dp(8), 0, 0)
                compoundDrawablePadding = dp(2)
                background = ripple()
                setOnClickListener { onSelect(i) }
            }
        }

        val view = LinearLayout(activity).apply {
            setBackgroundColor(palette.bottomBarBg)
            for (label in labels) addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        }

        fun select(index: Int) = labels.forEachIndexed { i, label ->
            val color = if (i == index) palette.accentColor else palette.textSecondary
            label.isSelected = i == index
            label.setTextColor(color)
            label.setCompoundDrawablesRelativeWithIntrinsicBounds(null, icon(all[i].first, color, 22), null, null)
        }
    }

    fun tabs(all: List<Pair<MusicIcon, MusicTexts>>, onSelect: (Int) -> Unit) = Tabs(all, onSelect)

    /** Nothing under the bars of the system or the keyboard, that takes the place of [tabs]. */
    fun fitSystemBars(frame: View, root: View, tabs: View) {
        ViewCompat.setOnApplyWindowInsetsListener(frame) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            root.setPadding(bars.left, bars.top, bars.right, 0)
            frame.setPadding(0, 0, 0, maxOf(bars.bottom, keyboard))
            tabs.visibility = if (keyboard > bars.bottom) View.GONE else View.VISIBLE
            insets
        }
        ViewCompat.requestApplyInsets(frame)
    }
}
