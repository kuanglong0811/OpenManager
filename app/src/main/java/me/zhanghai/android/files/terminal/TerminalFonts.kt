/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.terminal

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import java.io.File
import kotlin.math.abs

/**
 * The font of the terminal. Each letter is drawn as wide as its cell, so with letters of different
 * widths the narrow ones ("i", "l") come out stretched.
 */
object TerminalFonts {
    const val DEFAULT = "default"
    const val SYSTEM = "system"
    const val CUSTOM = "custom"
    val ALL = listOf(DEFAULT, SYSTEM, CUSTOM)

    private const val CUSTOM_FILE = "terminal_font.ttf"

    /** Some phones, ColorOS with a font of its store among them, put a proportional font in place of the monospaced one. */
    private val systemIsFixedWidth by lazy { isFixedWidth(Typeface.MONOSPACE) }

    private var bundled: Typeface? = null
    private var custom: Typeface? = null
    private var customStamp = 0L

    fun customFile(context: Context): File = File(context.filesDir, CUSTOM_FILE)

    /** The same object while nothing changes: the terminal measures a new one again. */
    fun typeface(context: Context): Typeface = when (TerminalSettings.getFont(context)) {
        SYSTEM -> Typeface.MONOSPACE
        CUSTOM -> customTypeface(context) ?: defaultTypeface(context)
        else -> defaultTypeface(context)
    }

    private fun defaultTypeface(context: Context): Typeface {
        if (systemIsFixedWidth) return Typeface.MONOSPACE
        return bundled ?: try {
            Typeface.createFromAsset(context.assets, "Mono.ttf").also { bundled = it }
        } catch (e: Exception) {
            Typeface.MONOSPACE
        }
    }

    private fun customTypeface(context: Context): Typeface? {
        val file = customFile(context)
        val stamp = file.lastModified()
        if (custom == null || stamp != customStamp) {
            custom = try {
                Typeface.createFromFile(file)
            } catch (e: Exception) {
                null
            }
            customStamp = stamp
        }
        return custom
    }

    fun isFixedWidth(typeface: Typeface): Boolean {
        val paint = Paint().apply {
            this.typeface = typeface
            textSize = 100f
        }
        return sameWidths { paint.measureText(it) }
    }

    internal fun sameWidths(measure: (String) -> Float): Boolean {
        val width = measure("X")
        return width > 0f && listOf("i", "l", ".", "W", "m", "0").all { abs(measure(it) - width) <= width * 0.02f }
    }
}
