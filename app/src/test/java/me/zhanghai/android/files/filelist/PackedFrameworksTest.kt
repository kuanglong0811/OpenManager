package me.zhanghai.android.files.filelist

import com.reandroid.apk.AndroidFrameworks
import com.reandroid.apk.FrameworkApk
import com.reandroid.apk.framework.InternalFrameworks
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.File
import java.util.zip.ZipInputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.tukaani.xz.XZInputStream

class PackedFrameworksTest {
    private val asset = listOf("src/main/assets", "app/src/main/assets")
        .map { File(it, PackedFrameworks.ASSET) }.first { it.exists() }
    private val packed = PackedFrameworks { asset.inputStream() }

    private fun entries(bytes: ByteArray): Map<String, ByteArray> =
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            generateSequence { zip.nextEntry }.associate { it.name to zip.readBytes() }
        }

    /** Fails after an update of APKEditor until tools/apk-size/pack-frameworks.py is run again. */
    @Test
    fun theyAreTheOnesOfTheJar() {
        val versions = mutableListOf<Int>()
        DataInputStream(XZInputStream(asset.inputStream().buffered())).use { input ->
            while (true) {
                val version = input.readInt()
                val bytes = ByteArray(input.readInt()).also { input.readFully(it) }
                if (version == 0) break
                versions += version
                val original = AndroidFrameworks::class.java
                    .getResourceAsStream("/frameworks/android/android-$version.apk")!!.use { it.readBytes() }
                val expected = entries(original)
                val actual = entries(bytes)
                assertEquals(expected.keys, actual.keys)
                for ((name, content) in expected) assertArrayEquals("$version $name", content, actual[name])
            }
        }
        assertEquals((36 downTo 23).toList(), versions)
    }

    @Test
    fun sameVersionAsApkEditorForEachTarget() {
        for (version in 1..45) {
            assertEquals(
                "$version", InternalFrameworks.INSTANCE.getNearestVersion(version), packed.getNearestVersion(version)
            )
        }
        assertEquals(InternalFrameworks.INSTANCE.latestVersion, packed.getLatestVersion())
    }

    @Test
    fun aFrameworkIsReadAndKept() {
        val latest: FrameworkApk = packed.getLatest()
        assertEquals(36, latest.versionCode)
        assertEquals("android", latest.packageName)
        assertEquals(latest, packed.getBestMatch(99))
        assertEquals(23, packed.getBestMatch(21).versionCode)
    }
}
