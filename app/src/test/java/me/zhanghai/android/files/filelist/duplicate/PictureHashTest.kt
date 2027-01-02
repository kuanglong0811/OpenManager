/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist.duplicate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

class PictureHashTest {
    /** The same scene at any size: [noise] is what a compression changes. */
    private fun scene(width: Int, height: Int, seed: Int, noise: Int = 0): PictureHash? {
        val random = Random(seed)
        val waves = List(6) { DoubleArray(4) { random.nextDouble(-9.0, 9.0) } }
        return picture(width, height, noise) { x, y ->
            waves.sumOf { (a, b, c, d) -> sin(a * x + b * y + c) * cos(d * x) } * 20 + 128
        }
    }

    /** Three spots on a plain background. */
    private fun spots(width: Int, height: Int, seed: Int, noise: Int = 0): PictureHash? {
        val random = Random(seed)
        val spots = List(3) {
            doubleArrayOf(
                random.nextDouble(0.1, 0.9), random.nextDouble(0.1, 0.9), random.nextDouble(0.08, 0.14),
                if (random.nextBoolean()) 60.0 else -60.0
            )
        }
        return picture(width, height, noise) { x, y ->
            128 + spots.sumOf { (a, b, size, light) ->
                light * maxOf(0.0, 1 - ((x - a) * (x - a) + (y - b) * (y - b)) / (size * size))
            }
        }
    }

    private fun picture(width: Int, height: Int, noise: Int, light: (Double, Double) -> Double): PictureHash? {
        val changes = Random(width)
        val pixels = IntArray(width * height) {
            val value = light((it % width) / width.toDouble(), (it / width) / height.toDouble())
            val gray = (value.toInt() + if (noise > 0) changes.nextInt(-noise, noise + 1) else 0).coerceIn(0, 255)
            0xFF shl 24 or (gray shl 16) or (gray shl 8) or gray
        }
        return PictureHash.of(pixels, width, height)
    }

    @Test
    fun `the same picture at another size and quality is similar`() {
        for (seed in 1..20) {
            val distance = scene(128, 96, seed)!!.distanceTo(scene(70, 52, seed, noise = 6)!!)
            assertTrue("seed $seed: $distance", distance <= 0.10f)
        }
    }

    @Test
    fun `other pictures are not`() {
        for (seed in 1..20) {
            val distance = scene(128, 96, seed)!!.distanceTo(scene(128, 96, seed + 100)!!)
            assertTrue("seed $seed: $distance", distance > 0.14f)
        }
    }

    @Test
    fun `nearly plain pictures are told apart`() {
        val pictures = (1..20).mapNotNull { seed -> spots(128, 96, seed)?.let { seed to it } }
        assertTrue("${pictures.size}", pictures.size >= 15)
        for ((seed, picture) in pictures) {
            spots(70, 52, seed, noise = 6)?.let {
                assertTrue("seed $seed: ${picture.distanceTo(it)}", picture.distanceTo(it) <= 0.10f)
            }
            for ((otherSeed, other) in pictures) if (otherSeed != seed) {
                assertTrue("$seed and $otherSeed: ${picture.distanceTo(other)}", picture.distanceTo(other) > 0.14f)
            }
        }
    }

    @Test
    fun `a part of a picture is another`() {
        assertEquals(1f, scene(128, 96, 1)!!.distanceTo(scene(96, 96, 1)!!))
    }

    @Test
    fun `a plain or tiny picture is like no other`() {
        assertNull(PictureHash.of(IntArray(64 * 64) { 0xFF shl 24 }, 64, 64))
        assertNull(PictureHash.of(IntArray(16 * 16), 16, 16))
        assertNotNull(scene(17, 16, 1))
    }

    @Test
    fun `similar files count what all but the biggest take`() {
        fun item(size: Long) = DuplicateFileItem(java.io.File("a$size"), size, 0, "/a$size")
        val files = mutableListOf(item(50), item(900), item(200))
        assertEquals(250, DuplicateGroup("", 0, files, isSimilar = true).wastedBytes)
        assertEquals(20, DuplicateGroup("", 10, files).wastedBytes)
    }
}
