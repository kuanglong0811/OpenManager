/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist.duplicate

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * What a picture looks like: which of 16 x 16 areas are brighter or darker than the one on their
 * right. Another size, quality or format of the same picture changes few of them.
 */
class PictureHash private constructor(
    /** Areas that are clearly brighter, and clearly darker. */
    private val clear: Array<LongArray>,
    /** The same, with those that are so only a bit: no proof of a difference. */
    private val slight: Array<LongArray>,
    private val colors: IntArray,
    private val aspect: Float
) {
    /** From 0 (they look the same) to 1, over the areas that say something in any of the two. */
    fun distanceTo(other: PictureHash): Float {
        // Another shape is another picture, or a part of it.
        if (max(aspect, other.aspect) > min(aspect, other.aspect) * ASPECT_TOLERANCE) return 1f
        for (i in colors.indices) if (abs(colors[i] - other.colors[i]) > COLOR_TOLERANCE) return 1f
        var different = 0
        var total = 0
        for (word in 0 until WORDS) {
            var differentBits = 0L
            var clearBits = 0L
            for (sign in 0..1) {
                val mine = clear[sign][word]
                val others = other.clear[sign][word]
                clearBits = clearBits or mine or others
                differentBits = differentBits or
                    (mine and other.slight[sign][word].inv()) or (others and slight[sign][word].inv())
            }
            different += java.lang.Long.bitCount(differentBits)
            total += java.lang.Long.bitCount(clearBits)
        }
        return different / total.toFloat()
    }

    /** The pixels that an area covers on one side, and how much of each. */
    private class Span(count: Int, areas: Int, index: Int) {
        private val start = index * count / areas.toDouble()
        private val end = (index + 1) * count / areas.toDouble()
        val first = start.toInt()
        val weights = DoubleArray(min(ceil(end).toInt(), count) - first) {
            max(0.0, min(first + it + 1.0, end) - max(first + it.toDouble(), start))
        }
    }

    companion object {
        private const val SIDE = 16
        private const val WORDS = SIDE * SIDE / 64

        private const val CONTRAST_CLEAR = 4.0

        /** Less than this is noise of the compression, as in a plain sky. */
        private const val CONTRAST_SLIGHT = 1.0

        /** Fewer areas than these that differ say nothing: a black photo is like any other. */
        private const val DETAIL_MIN = 16

        private const val COLOR_TOLERANCE = 24
        private const val ASPECT_TOLERANCE = 1.04f

        /** From ARGB [pixels], a picture of at least 17 x 16; null when it is too plain to tell. */
        fun of(pixels: IntArray, width: Int, height: Int): PictureHash? {
            if (width <= SIDE || height < SIDE) return null
            // Exact areas: with whole pixels, those of a small copy were moved by a quarter.
            val rows = List(SIDE) { Span(height, SIDE, it) }
            val columns = List(SIDE + 1) { Span(width, SIDE + 1, it) }
            val areaSize = height / SIDE.toDouble() * (width / (SIDE + 1).toDouble())
            val total = DoubleArray(3)
            val clear = Array(2) { LongArray(WORDS) }
            val slight = Array(2) { LongArray(WORDS) }
            var detail = 0
            rows.forEachIndexed { row, rowSpan ->
                var previous = 0.0
                columns.forEachIndexed { column, columnSpan ->
                    var red = 0.0
                    var green = 0.0
                    var blue = 0.0
                    for (y in rowSpan.weights.indices) {
                        val line = (rowSpan.first + y) * width + columnSpan.first
                        for (x in columnSpan.weights.indices) {
                            val pixel = pixels[line + x]
                            val weight = rowSpan.weights[y] * columnSpan.weights[x]
                            red += (pixel ushr 16 and 0xFF) * weight
                            green += (pixel ushr 8 and 0xFF) * weight
                            blue += (pixel and 0xFF) * weight
                        }
                    }
                    total[0] += red / areaSize
                    total[1] += green / areaSize
                    total[2] += blue / areaSize
                    val gray = (0.299 * red + 0.587 * green + 0.114 * blue) / areaSize
                    if (column > 0) {
                        val difference = previous - gray
                        val sign = if (difference > 0) 0 else 1
                        val index = row * SIDE + column - 1
                        val bit = 1L shl index % 64
                        if (abs(difference) > CONTRAST_SLIGHT) {
                            slight[sign][index / 64] = slight[sign][index / 64] or bit
                        }
                        if (abs(difference) > CONTRAST_CLEAR) {
                            clear[sign][index / 64] = clear[sign][index / 64] or bit
                            ++detail
                        }
                    }
                    previous = gray
                }
            }
            if (detail < DETAIL_MIN) return null
            val areas = SIDE * (SIDE + 1)
            return PictureHash(
                clear, slight, IntArray(3) { (total[it] / areas).toInt() }, width.toFloat() / height
            )
        }
    }
}
