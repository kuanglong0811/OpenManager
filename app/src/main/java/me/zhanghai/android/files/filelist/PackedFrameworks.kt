package me.zhanghai.android.files.filelist

import com.reandroid.apk.AndroidFrameworks
import com.reandroid.apk.FrameworkApk
import com.reandroid.apk.framework.FrameworkManager
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import kotlin.math.abs
import org.tukaani.xz.XZInputStream

/**
 * The frameworks of Android that APKEditor builds APKs against, from one asset instead of the 14
 * files of its jar, which are nearly the same one: 0.6 MB and not 2.4 MB. The asset is made by
 * tools/apk-size/pack-frameworks.py; everything else is as in the InternalFrameworks of APKEditor.
 */
class PackedFrameworks(
    private val onLoaded: (version: Int, millis: Long) -> Unit = { _, _ -> },
    private val open: () -> InputStream
) : FrameworkManager() {
    // As in APKEditor: what it has is only given for the nearest version.
    override fun get(version: Int): FrameworkApk? = null

    override fun getBestMatch(version: Int): FrameworkApk =
        synchronized(AndroidFrameworks::class.java) {
            val nearest = getNearestVersion(version)
            getCurrent()?.takeIf { it.versionCode == nearest } ?: load(nearest)
        }

    /** The newer one of two that are as near. */
    override fun getNearestVersion(version: Int): Int = VERSIONS.minByOrNull { abs(it - version) }!!

    override fun getLatestVersion(): Int = VERSIONS.first()

    override fun getLatest(): FrameworkApk =
        synchronized(AndroidFrameworks::class.java) {
            getCurrent()?.takeIf { it.versionCode == getLatestVersion() } ?: load(getLatestVersion()).also { setCurrent(it) }
        }

    private fun load(version: Int): FrameworkApk {
        val start = System.nanoTime()
        return read(version).also { onLoaded(version, (System.nanoTime() - start) / 1_000_000) }
    }

    private fun read(version: Int): FrameworkApk =
        try {
            DataInputStream(XZInputStream(open().buffered())).use { input ->
                while (true) {
                    val next = input.readInt()
                    val size = input.readInt()
                    if (next == 0) throw IOException("No framework for version $version")
                    val bytes = ByteArray(size)
                    input.readFully(bytes)
                    if (next == version) {
                        return FrameworkApk.loadApkBuffer("android-$version", ByteArrayInputStream(bytes))
                    }
                }
                @Suppress("UNREACHABLE_CODE")
                error("unreachable")
            }
        } catch (e: IOException) {
            throw RuntimeException(e)
        }

    companion object {
        const val ASSET = "frameworks.xz"

        private val VERSIONS = 36 downTo 23
    }
}
