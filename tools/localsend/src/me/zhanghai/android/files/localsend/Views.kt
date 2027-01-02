/*
 * Copyright (c) 2027 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.localsend

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import androidx.core.graphics.PathParser
import com.google.android.material.chip.ChipGroup
import me.zhanghai.android.files.theme.custom.OpenManagerPalette

/** The pieces of [LocalSendScreen]. */
internal class Views(private val activity: Activity) {
    /** From Material Icons (Apache 2.0): the numbers of the resources of the app change with each version, and this code does not. */
    enum class Icon(val path: String, val side: Float = 24f) {
        PHONE("M15.5,1h-8C6.12,1 5,2.12 5,3.5v17C5,21.88 6.12,23 7.5,23h8c1.38,0 2.5,-1.12 2.5,-2.5v-17C18,2.12 16.88,1 15.5,1zM11.5,22c-0.83,0 -1.5,-0.67 -1.5,-1.5s0.67,-1.5 1.5,-1.5 1.5,0.67 1.5,1.5 -0.67,1.5 -1.5,1.5zM16,18H7V4h9v14z"),
        COMPUTER("M20,18c1.1,0 1.99,-0.9 1.99,-2L22,6c0,-1.1 -0.9,-2 -2,-2H4c-1.1,0 -2,0.9 -2,2v10c0,1.1 0.9,2 2,2H0v2h24v-2h-4zM4,6h16v10H4V6z"),
        WIFI("M1,9l2,2c4.97,-4.97 13.03,-4.97 18,0l2,-2C16.93,2.93 7.08,2.93 1,9zM9,17l3,3 3,-3c-1.65,-1.66 -4.34,-1.66 -6,0zM5,13l2,2c2.76,-2.76 7.24,-2.76 10,0l2,-2C15.14,9.14 8.87,9.14 5,13z"),
        FILES("M10,4H4c-1.1,0 -1.99,0.9 -1.99,2L2,18c0,1.1 0.9,2 2,2h16c1.1,0 2,-0.9 2,-2V8c0,-1.1 -0.9,-2 -2,-2h-8l-2,-2z"),
        EDIT("M3,17.25V21h3.75L17.81,9.94l-3.75,-3.75L3,17.25zM20.71,7.04c0.39,-0.39 0.39,-1.02 0,-1.41l-2.34,-2.34c-0.39,-0.39 -1.02,-0.39 -1.41,0l-1.83,1.83 3.75,3.75 1.83,-1.83z"),
        LOCK("M18,8h-1V6c0,-2.76 -2.24,-5 -5,-5S7,3.24 7,6v2H6c-1.1,0 -2,0.9 -2,2v10c0,1.1 0.9,2 2,2h12c1.1,0 2,-0.9 2,-2V10c0,-1.1 -0.9,-2 -2,-2zM12,17c-1.1,0 -2,-0.9 -2,-2s0.9,-2 2,-2 2,0.9 2,2 -0.9,2 -2,2zM15.1,8H8.9V6c0,-1.71 1.39,-3.1 3.1,-3.1 1.71,0 3.1,1.39 3.1,3.1v2z"),
        REFRESH("M17.65,6.35C16.2,4.9 14.21,4 12,4c-4.42,0 -7.99,3.58 -7.99,8s3.57,8 7.99,8c3.73,0 6.84,-2.55 7.73,-6h-2.08c-0.82,2.33 -3.04,4 -5.65,4 -3.31,0 -6,-2.69 -6,-6s2.69,-6 6,-6c1.66,0 3.14,0.69 4.22,1.78L13,11h7V4l-2.35,2.35z"),
        ADD("M19,13h-6v6h-2v-6H5v-2h6V5h2v6h6v2z"),
        CLOSE("M19,6.41L17.59,5 12,10.59 6.41,5 5,6.41 10.59,12 5,17.59 6.41,19 12,13.41 17.59,19 19,17.59 13.41,12z"),
        UP("M9,16h6v-6h4l-7,-7 -7,7h4zM5,18h14v2H5z"),
        DOWN("M19,9h-4V3H9v6H5l7,7 7,-7zM5,18v2h14v-2H5z"),
        SEND("M2.01,21L23,12 2.01,3 2,10l15,2 -15,2z"),
        SETTINGS("M19.14,12.94c0.04,-0.3 0.06,-0.61 0.06,-0.94c0,-0.32 -0.02,-0.64 -0.07,-0.94l2.03,-1.58c0.18,-0.14 0.23,-0.41 0.12,-0.61l-1.92,-3.32c-0.12,-0.22 -0.37,-0.29 -0.59,-0.22l-2.39,0.96c-0.5,-0.38 -1.03,-0.7 -1.62,-0.94L14.4,2.81c-0.04,-0.24 -0.24,-0.41 -0.48,-0.41h-3.84c-0.24,0 -0.43,0.17 -0.47,0.41L9.25,5.35C8.66,5.59 8.12,5.92 7.63,6.29L5.24,5.33c-0.22,-0.08 -0.47,0 -0.59,0.22L2.74,8.87C2.62,9.08 2.66,9.34 2.86,9.48l2.03,1.58C4.84,11.36 4.8,11.69 4.8,12s0.02,0.64 0.07,0.94l-2.03,1.58c-0.18,0.14 -0.23,0.41 -0.12,0.61l1.92,3.32c0.12,0.22 0.37,0.29 0.59,0.22l2.39,-0.96c0.5,0.38 1.03,0.7 1.62,0.94l0.36,2.54c0.05,0.24 0.24,0.41 0.48,0.41h3.84c0.24,0 0.44,-0.17 0.47,-0.41l0.36,-2.54c0.59,-0.24 1.13,-0.56 1.62,-0.94l2.39,0.96c0.22,0.08 0.47,0 0.59,-0.22l1.92,-3.32c0.12,-0.22 0.07,-0.47 -0.12,-0.61L19.14,12.94zM12,15.6c-1.98,0 -3.6,-1.62 -3.6,-3.6s1.62,-3.6 3.6,-3.6s3.6,1.62 3.6,3.6S13.98,15.6 12,15.6z"),
        FILE("M14,2H6c-1.1,0 -1.99,0.9 -1.99,2L4,20c0,1.1 0.89,2 1.99,2H18c1.1,0 2,-0.9 2,-2V8l-6,-6zM16,18H8v-2h8v2zM16,14H8v-2h8v2zM13,9V3.5L18.5,9H13z"),
        MEDIA("M21,19V5c0,-1.1 -0.9,-2 -2,-2H5c-1.1,0 -2,0.9 -2,2v14c0,1.1 0.9,2 2,2h14c1.1,0 2,-0.9 2,-2zM8.5,13.5l2.5,3.01L14.5,12l4.5,6H5l3.5,-4.5z"),
        PASTE("M19,2h-4.18C14.4,0.84 13.3,0 12,0c-1.3,0 -2.4,0.84 -2.82,2H5c-1.1,0 -2,0.9 -2,2v16c0,1.1 0.9,2 2,2h14c1.1,0 2,-0.9 2,-2V4c0,-1.1 -0.9,-2 -2,-2zM12,2c0.55,0 1,0.45 1,1s-0.45,1 -1,1 -1,-0.45 -1,-1 0.45,-1 1,-1zM19,20H5V4h2v3h10V4h2v16z"),
        TEXT("M14,17H4v2h10v-2zM20,9H4v2h16V9zM4,15h16v-2H4v2zM4,5v2h16V5H4z"),
        APPS("M4,8h4V4H4v4zM10,20h4v-4h-4v4zM4,20h4v-4H4v4zM4,14h4v-4H4v4zM10,14h4v-4h-4v4zM16,4v4h4V4h-4zM10,8h4V4h-4v4zM16,14h4v-4h-4v4zM16,20h4v-4h-4v4z"),
        TARGET("M12,8c-2.21,0 -4,1.79 -4,4s1.79,4 4,4 4,-1.79 4,-4 -1.79,-4 -4,-4zM20.94,11c-0.46,-4.17 -3.77,-7.48 -7.94,-7.94V1h-2v2.06C6.83,3.52 3.52,6.83 3.06,11H1v2h2.06c0.46,4.17 3.77,7.48 7.94,7.94V23h2v-2.06c4.17,-0.46 7.48,-3.77 7.94,-7.94H23v-2h-2.06zM12,19c-3.87,0 -7,-3.13 -7,-7s3.13,-7 7,-7 7,3.13 7,7 -3.13,7 -7,7z"),
        /** The logo of LocalSend, that says what this is compatible with. */
        LOGO("M256.1 118.2c76.2 0 137.8 61.9 137.7 138.3-.1 75.9-61.9 137.4-137.9 137.4-76.2 0-137.8-61.9-137.7-138.3.1-75.9 61.9-137.5 137.9-137.4m-71.6-108c47.5-13.6 94.9-13.5 143.3 0-2.8 13.3-10.5 22.2-22.2 27.9-9.1 4.4-18.6 2.8-28.3 2.6-17-.4-34-.3-51 .9-19.4 1.5-38.1-11.7-41.8-31.4M10.2 327.5C-3.4 280-3.3 232.5 10 185c13.7.4 28.2 14 30.6 29.6 1 6.8-.1 13.9 0 20.8.2 16.6-.3 33.2 1 49.7 1.6 19.8-11.6 38.9-31.4 42.4m491.6-143c13.6 47.5 13.5 95 .2 142.5-13.8-.5-28.2-14-30.6-29.7-1-6.8.1-13.9 0-20.8-.2-16.8.1-33.6-1.1-50.3-1.4-19.3 12-38.3 31.5-41.7M327.7 501.8c-48 13.6-95.5 13.6-143 .1 2.5-18.8 21.6-33.6 40.7-31.4 20.5 2.4 40.9 2.4 61.4-.1 18.8-2.1 36.5 11.7 40.9 31.4m-194.6-470c10.7 16.3 7.8 38.7-7.1 50.7-16.1 13-30.5 27.4-43.5 43.5-12 14.9-32.7 17.6-50.4 7.4 16.4-35.6 58.6-80.2 101-101.6m245.6-.1c37.5 17.9 83.4 63.7 101.3 101-13.2 11.2-37.8 8.7-50.1-6.2-13.4-16.3-28-31.1-44.4-44.4-14.6-11.9-16.9-32.4-6.8-50.4M31.6 379.2c16.1-11.1 39-8.1 51.3 7.2 12.8 15.9 27.1 30.2 43 43 15.2 12.3 18 34 7.1 51.2-43.5-24.3-77.2-58.1-101.4-101.4M379 480.5c-10.8-16.8-8-39 7-51.1 16.1-13 30.5-27.4 43.5-43.5 12.1-14.9 32.8-17.5 51-7-24.1 43.5-57.8 77.2-101.5 101.6", 512f)
    }

    val palette = OpenManagerPalette.from(activity)

    fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()

    private fun drawable(icon: Icon, color: Int, size: Int): Drawable = IconDrawable(PathParser.createPathFromPathData(icon.path), icon.side, color, dp(size)).apply { setBounds(0, 0, dp(size), dp(size)) }

    fun text(value: CharSequence, size: Float = 13f, color: Int = palette.textSecondary, isBold: Boolean = false) = TextView(activity).apply {
        text = value
        textSize = size
        setTextColor(color)
        if (isBold) typeface = Typeface.DEFAULT_BOLD
    }

    fun column(vararg views: View) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        for (view in views) addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    fun card(vararg views: View) = column(*views).apply {
        setPadding(dp(14), dp(6), dp(14), dp(6))
        background = box(palette.cardBg, 14, true)
    }

    private fun box(color: Int, radius: Int, hasBorder: Boolean) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (hasBorder) setStroke(1, palette.dividerLineColor)
    }

    /** An icon, a title with a detail below and, at the end, [end]. */
    fun row(icon: Icon, title: String, detail: String?, end: View? = null, onClick: (() -> Unit)? = null) = LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(52)
        setPadding(0, dp(6), 0, dp(6))
        addView(ImageView(activity).apply { setImageDrawable(drawable(icon, palette.accentColor, 24)) }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(14) })
        val texts = column()
        if (title.isNotEmpty()) texts.addView(text(title, 15f, palette.textPrimary, true))
        if (!detail.isNullOrEmpty()) texts.addView(text(detail, 12.5f))
        addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (end != null) addView(end, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })
        if (onClick != null) {
            setOnClickListener { onClick() }
            setBackgroundResource(ripple())
        }
    }

    private fun ripple(isRound: Boolean = false): Int = TypedValue().also {
        activity.theme.resolveAttribute(if (isRound) android.R.attr.selectableItemBackgroundBorderless else android.R.attr.selectableItemBackground, it, true)
    }.resourceId

    /** Only an icon: [label] is for who cannot see it. */
    fun iconButton(icon: Icon, label: String, onClick: () -> Unit) = ImageView(activity).apply {
        setImageDrawable(drawable(icon, palette.iconTint, 22))
        scaleType = ImageView.ScaleType.CENTER
        contentDescription = label
        minimumWidth = dp(44)
        minimumHeight = dp(44)
        setBackgroundResource(ripple(true))
        setOnClickListener { onClick() }
    }

    /** A heading with its buttons next to it. */
    fun heading(title: String, vararg buttons: View) = LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(4), dp(6), 0, 0)
        addView(text(title, 13.5f, palette.accentColor, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        for (button in buttons) addView(button)
    }

    /** Side by side, all of the same width. */
    fun tiles(vararg all: View) = LinearLayout(activity).apply {
        all.forEachIndexed { i, tile ->
            addView(tile, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { if (i > 0) marginStart = dp(8) })
        }
    }

    fun tile(icon: Icon, label: String, onClick: () -> Unit) = text(label, 13f, palette.textPrimary, true).apply {
        gravity = Gravity.CENTER
        minHeight = dp(72)
        setPadding(dp(4), dp(12), dp(4), dp(10))
        setCompoundDrawablesRelative(null, drawable(icon, palette.accentColor, 26), null, null)
        compoundDrawablePadding = dp(6)
        background = box(palette.cardBg, 14, true)
        setOnClickListener { onClick() }
    }

    /** What the others see of this device. */
    fun self(name: String, detail: String, isOn: Boolean) = column(
        ImageView(activity).apply {
            setImageDrawable(drawable(Icon.LOGO, if (isOn) palette.accentColor else palette.textSecondary, 148))
            alpha = if (isOn) 1f else 0.45f
            setPadding(0, dp(28), 0, dp(20))
        },
        text(name, 28f, palette.textPrimary).apply { gravity = Gravity.CENTER },
        text(detail, 14f).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(22))
        }
    )

    inner class AppRow : LinearLayout(activity) {
        private val icon = ImageView(activity)
        private val title = text("", 15f, palette.textPrimary)
        private val detail = text("", 12f)

        init {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(8), dp(4), dp(8))
            addView(icon, LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(14) })
            addView(column(title, detail), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }

        fun show(label: String, name: String, image: Drawable?) {
            title.text = label
            detail.text = name
            icon.setImageDrawable(image)
        }
    }

    /** The pages, at the bottom. */
    inner class Tabs(private val all: List<Pair<Icon, String>>, onSelect: (Int) -> Unit) {
        private val labels = all.mapIndexed { i, (_, label) ->
            text(label, 11.5f).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, dp(8), 0, 0)
                compoundDrawablePadding = dp(2)
                setBackgroundResource(ripple())
                setOnClickListener { onSelect(i) }
            }
        }
        val view = LinearLayout(activity).apply {
            setBackgroundColor(palette.bottomBarBg)
            for (label in labels) addView(label, LinearLayout.LayoutParams(0, dp(56), 1f))
        }

        fun select(index: Int) = labels.forEachIndexed { i, label ->
            val color = if (i == index) palette.accentColor else palette.textSecondary
            label.isSelected = i == index
            label.setTextColor(color)
            label.setCompoundDrawablesRelative(null, drawable(all[i].first, color, 22), null, null)
        }
    }

    fun switch(icon: Icon, title: String, detail: String, isOn: Boolean, onChanged: (Boolean) -> Unit): View {
        val mark = SwitchCompat(activity).apply {
            isChecked = isOn
            contentDescription = title
            setOnCheckedChangeListener { _, checked -> onChanged(checked) }
        }
        return row(icon, title, detail, mark) { mark.toggle() }
    }

    /** What it says and how far it is: [Progress.show] changes it without making it again. */
    inner class Progress(icon: Icon, title: String, onCancel: (() -> Unit)?) {
        private val detail = text("", 12.5f)
        private val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressTintList = ColorStateList.valueOf(palette.accentColor)
        }
        private val texts = column(text(title, 15f, palette.textPrimary, true), detail)
        val view: View = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(6))
            addView(ImageView(activity).apply { setImageDrawable(drawable(icon, palette.accentColor, 24)) }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(14) })
            if (onCancel != null) texts.addView(bar)
            addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (onCancel != null) addView(ImageView(activity).apply {
                setImageDrawable(drawable(Icon.CLOSE, palette.textSecondary, 20))
                scaleType = ImageView.ScaleType.CENTER
                contentDescription = Texts.CANCEL.get()
                setOnClickListener { onCancel() }
            }, LinearLayout.LayoutParams(dp(44), dp(44)))
        }

        fun show(text: String, part: Float?) {
            detail.text = text
            bar.isIndeterminate = part == null
            if (part != null) bar.progress = (part * 1000).toInt()
        }
    }

    fun button(icon: Icon, label: String, onClick: () -> Unit) = TextView(activity).apply {
        text = label
        textSize = 13.5f
        gravity = Gravity.CENTER_VERTICAL
        minHeight = dp(40)
        setTextColor(palette.textPrimary)
        setPadding(dp(12), dp(8), dp(14), dp(8))
        setCompoundDrawablesRelative(drawable(icon, palette.textPrimary, 18), null, null, null)
        compoundDrawablePadding = dp(8)
        background = box(palette.screenBg, 10, true)
        setOnClickListener { onClick() }
    }

    /** Those that do not fit go below. */
    fun buttons(vararg all: View) = ChipGroup(activity).apply {
        chipSpacingHorizontal = dp(8)
        chipSpacingVertical = dp(8)
        setPadding(0, dp(8), 0, dp(4))
        for (button in all) addView(button)
    }

    private class IconDrawable(private val path: Path, private val side: Float, color: Int, private val size: Int) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }

        override fun draw(canvas: Canvas) {
            val saved = canvas.save()
            canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
            canvas.scale(bounds.width() / side, bounds.height() / side)
            canvas.drawPath(path, paint)
            canvas.restoreToCount(saved)
        }

        override fun getIntrinsicWidth(): Int = size
        override fun getIntrinsicHeight(): Int = size
        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
            invalidateSelf()
        }

        override fun setColorFilter(filter: ColorFilter?) {
            paint.colorFilter = filter
            invalidateSelf()
        }

        @Suppress("OVERRIDE_DEPRECATION")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
