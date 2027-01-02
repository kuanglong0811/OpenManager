/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import me.zhanghai.android.files.R
import me.zhanghai.android.files.storage.FileSystemRoot
import me.zhanghai.android.files.storage.PrimaryStorageVolume
import me.zhanghai.android.files.storage.SecondaryStorageVolume
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The app icon styles (3.0.2): Classic, 3D and Modern for the side bar and the bars. */
class UiIconStylesTest {

    @Test
    fun styleValuesAreReadSafely() {
        assertEquals(UiIconStyles.CLASSIC, UiIconStyles.parse(null))
        assertEquals(UiIconStyles.CLASSIC, UiIconStyles.parse("9"))
        assertEquals(UiIconStyles.THREE_D, UiIconStyles.parse("1"))
        assertEquals(UiIconStyles.MODERN, UiIconStyles.parse(" 2 "))
        assertEquals(UiIconStyles.SIMPLE, UiIconStyles.parse("3"))
        assertEquals(UiIconStyles.LINEAR, UiIconStyles.parse("4"))
        assertEquals(UiIconStyles.SATIN, UiIconStyles.parse("5"))
        assertEquals(UiIconStyles.LINEAR_FULL, UiIconStyles.parse("6"))
    }

    @Test
    fun everySideBarRowAndBarButtonHasItsOwn3dAndModernIcon() {
        val rows = intArrayOf(
            R.id.drawerItemRoot, R.id.drawerItemInternal, R.id.drawerItemDownloads, R.id.drawerItemAndroidData,
            R.id.drawerItemAddStorage, R.id.drawerItemApktool, R.id.drawerItemInstalledApps,
            R.id.drawerItemRunningApps, R.id.drawerItemTextEditor, R.id.drawerItemTerminal,
            R.id.drawerItemConnections, R.id.drawerItemStore, R.id.drawerItemRecycleBin,
            R.id.drawerItemDiskAnalysis
        )
        for (style in listOf(UiIconStyles.THREE_D, UiIconStyles.MODERN, UiIconStyles.SIMPLE, UiIconStyles.LINEAR, UiIconStyles.SATIN)) {
            val icons = rows.map { UiIconStyles.drawerIcon(it, style) }
            assertTrue("a row has no icon in style $style", icons.all { it != null })
            assertEquals("two rows share an icon in style $style", icons.size, icons.toSet().size)
        }
        for (row in rows) {
            assertNotEquals(UiIconStyles.drawerIcon(row, UiIconStyles.CLASSIC), UiIconStyles.drawerIcon(row, UiIconStyles.THREE_D))
            assertNotEquals(UiIconStyles.drawerIcon(row, UiIconStyles.THREE_D), UiIconStyles.drawerIcon(row, UiIconStyles.MODERN))
            assertNotEquals(UiIconStyles.drawerIcon(row, UiIconStyles.CLASSIC), UiIconStyles.drawerIcon(row, UiIconStyles.SIMPLE))
        }
        val buttons = intArrayOf(R.id.btnBottomBack, R.id.btnBottomForward, R.id.btnBottomAdd, R.id.btnBottomSwap, R.id.btnBottomHome)
        for (style in listOf(UiIconStyles.THREE_D, UiIconStyles.MODERN, UiIconStyles.SIMPLE, UiIconStyles.LINEAR, UiIconStyles.SATIN)) {
            val icons = buttons.map { UiIconStyles.barIcon(it, style) }
            assertTrue(icons.all { it != null })
            assertEquals(icons.size, icons.toSet().size)
        }
        assertEquals(R.drawable.arrow_back_chevron_white_24dp, UiIconStyles.barIcon(R.id.btnBottomBack, UiIconStyles.CLASSIC))
    }

    private val main = File("src/main").takeIf { it.isDirectory } ?: File("app/src/main")
    private val styles = listOf(
        UiIconStyles.CLASSIC, UiIconStyles.THREE_D, UiIconStyles.MODERN, UiIconStyles.SIMPLE, UiIconStyles.LINEAR,
        UiIconStyles.SATIN
    )

    private fun idOf(name: String): Int = R.id::class.java.getField(name).getInt(null)

    private fun drawableOf(name: String): Int = R.drawable::class.java.getField(name).getInt(null)

    /** An own icon in every style: none missing, and none the same as in another style. */
    private fun assertStyled(name: String, icon: (Int) -> Int?) {
        val icons = styles.map { style -> icon(style).also { assertNotNull("$name has no icon in style $style", it) } }
        assertEquals("$name keeps its icon in two styles", styles.size, icons.toSet().size)
    }

    /**
     * User report: "Plugins and themes" and the SD card kept their icon in every style. The rows
     * come from the layout, so a new one without its icons fails here.
     */
    @Test
    fun everyEntryOfTheSideBarLayoutChangesWithTheStyle() {
        val layout = File(main, "res/layout/file_list_activity.xml").readText()
        val names = Regex("@\\+id/((?:drawerItem|btnDrawer)\\w+)").findAll(layout).map { it.groupValues[1] }.toSet()
        assertTrue("side bar entries not found: $names", names.size >= 17 && "drawerItemStore" in names)
        for (name in names) {
            val id = idOf(name)
            assertStyled(name) { UiIconStyles.drawerIcon(id, it) ?: UiIconStyles.drawerButtonIcon(id, it) }
        }
        assertStyled("btnDrawerNightMode in the dark theme") {
            UiIconStyles.drawerButtonIcon(R.id.btnDrawerNightMode, it, isDark = true)
        }
    }

    /** The glyphs of the storages and of every row the side bar adds, read from the sources. */
    @Test
    fun everyStorageAndAddedRowChangesWithTheStyle() {
        val glyph = Regex("R\\.drawable\\.(\\w+)")
        val sources = File(main, "java/me/zhanghai/android/files")
        val storageGlyphs = File(sources, "storage").listFiles { f -> f.name.endsWith(".kt") }!!.flatMap { file ->
            Regex("val iconRes: Int\\n[\\s\\S]*?\\n\\n").findAll(file.readText())
                .flatMap { getter -> glyph.findAll(getter.value).map { it.groupValues[1] } }.toList()
        }.toSet()
        for (name in listOf("sd_card_icon_white_24dp", "directory_icon_white_24dp", "computer_icon_white_24dp")) {
            assertTrue("$name not found in $storageGlyphs", name in storageGlyphs)
        }
        val activity = File(sources, "filelist/FileListActivity.kt").readText()
        val rowGlyphs = Regex("applyAddedRowIcon\\(\\w+, (.*)\\)\\n").findAll(activity)
            .flatMap { call -> glyph.findAll(call.groupValues[1]).map { it.groupValues[1] } }.toSet()
        assertTrue("rows not found: $rowGlyphs", "bookmark_icon_white_24dp" in rowGlyphs && "ic_history_24dp" in rowGlyphs)
        // The one of the system storage is the glyph of its own row.
        for (name in storageGlyphs + rowGlyphs - "device_icon_white_24dp") {
            assertStyled(name) { UiIconStyles.addedRowIcon(drawableOf(name), it) }
        }
        // No row sets its icon past the style.
        assertFalse(activity.contains("R.id.ivStorageIcon"))
        assertStyled("system storage") { UiIconStyles.storageIcon(FileSystemRoot(null, true), it) }
        assertStyled("internal storage") { UiIconStyles.storageIcon(PrimaryStorageVolume(null, true), it) }
        assertStyled("SD card") { UiIconStyles.storageIcon(SecondaryStorageVolume("1234-5678", null, true), it) }
    }

    /** A change of style redraws the side bar at once: its rows, the added ones and its buttons. */
    @Test
    fun changingTheStyleRedrawsTheWholeSideBar() {
        val activity = File(main, "java/me/zhanghai/android/files/filelist/FileListActivity.kt").readText()
        assertTrue(activity.contains("Settings.UI_ICON_STYLE.observe(this) { applyUiIconStyle() }"))
        val apply = activity.substringAfter("private fun applyUiIconStyle(").substringBefore("\n    }\n")
        for (part in listOf(
            "in UiIconStyles.drawerRows", "layoutCustomStorages", "R.id.layoutDrawerBookmarks", "R.id.layoutDrawerRecents",
            "applyDrawerButtonIcons(palette)"
        )) {
            assertTrue(part, apply.contains(part))
        }
    }

    @Test
    fun simpleUsesBackgroundFreeDuotoneIcons() {
        assertFalse(UiIconStyles.usesClassicGlyphs(UiIconStyles.SIMPLE))
        assertEquals(R.drawable.uisimple_terminal, UiIconStyles.drawerIcon(R.id.drawerItemTerminal, UiIconStyles.SIMPLE))
        assertEquals(R.drawable.uisimple_bar_home, UiIconStyles.barIcon(R.id.btnBottomHome, UiIconStyles.SIMPLE))
        val res = File("src/main/res").takeIf { it.isDirectory } ?: File("app/src/main/res")
        val drawn = File(res, "drawable").listFiles { f -> f.name.startsWith("uisimple_") && f.name.endsWith(".xml") }!!
        assertEquals(29, drawn.size)
        assertFalse(File(res, "drawable/ui_style_simple.xml").exists())
        assertFalse(File(res, "drawable-v24/ui_style_simple.xml").exists())
        for (file in drawn) {
            val text = file.readText()
            assertFalse("${file.name} must not have gradient/aapt:attr", text.contains("aapt:attr") || text.contains("<gradient"))
            for (path in Regex("pathData=\"([^\"]*)\"").findAll(text)) {
                assertTrue("${file.name}: bad path ${path.groupValues[1]}", Regex("^[MmLlHhVvCcSsQqTtAaZz0-9.,\\- ]+$").matches(path.groupValues[1]))
            }
        }
    }

    @Test
    fun drawnIconsWorkOnAndroid6AndThe3dOnesHaveTheirGradientsFromAndroid7() {
        val res = File("src/main/res").takeIf { it.isDirectory } ?: File("app/src/main/res")
        val drawn = File(res, "drawable").listFiles { f -> f.name.startsWith("ui3d_") || f.name.startsWith("uimodern_") || f.name.startsWith("uisatin_") }!!
        assertTrue("drawn app icons missing: ${drawn.size}", drawn.size >= 3 * 28)
        for (file in drawn) {
            assertFalse("${file.name} has a gradient in drawable/ (needs API 24)", file.readText().contains("aapt:attr"))
            assertTrue("${file.name} has no drawable-v24 version", File(res, "drawable-v24/${file.name}").isFile)
        }
        assertTrue(File(res, "drawable-v24/ui3d_terminal.xml").readText().contains("<gradient"))
    }

    @Test
    fun linearUsesLucideStrokesTintedByTheApp() {
        assertTrue(UiIconStyles.isTintedLineStyle(UiIconStyles.LINEAR))
        assertFalse(UiIconStyles.usesClassicGlyphs(UiIconStyles.LINEAR))
        val res = File("src/main/res").takeIf { it.isDirectory } ?: File("app/src/main/res")
        val drawn = File(res, "drawable").listFiles { f -> f.name.startsWith("uilucide_") }!!
        assertEquals(67, drawn.size)
        for (file in drawn) {
            val text = file.readText()
            // One stroke width everywhere, white (the app tints it), never a fill.
            assertTrue(file.name, text.contains("android:strokeWidth=\"2\""))
            assertFalse(file.name, Regex("strokeWidth=\"(?!2\")").containsMatchIn(text))
            assertFalse(file.name, text.contains("fillColor"))
            assertTrue(file.name, text.contains("#FFFFFFFF"))
        }
    }

    @Test
    fun linearFullHasNoTilesAndALineIconForEveryGlyph() {
        val full = UiIconStyles.LINEAR_FULL
        for (style in 0..5) {
            assertFalse(UiIconStyles.hidesTiles(style))
            assertEquals(null, UiIconStyles.lineIcon(R.drawable.shield_icon_white_24dp, style))
        }
        assertTrue(UiIconStyles.hidesTiles(full))
        assertTrue(UiIconStyles.isTintedLineStyle(full))
        // The side bar and the bottom bar are those of Linear.
        for (row in UiIconStyles.drawerRows) {
            assertEquals(UiIconStyles.drawerIcon(row, UiIconStyles.LINEAR), UiIconStyles.drawerIcon(row, full))
        }
        // No screen with tiles shows a glyph of Classic among the line icons.
        // Shizuku's own mark, already a line drawing of one color, and the preview of the classic folders.
        val kept = setOf("ic_shizuku", "file_directory_icon")
        val java = File("src/main/java").takeIf { it.isDirectory } ?: File("app/src/main/java")
        val sources = listOf(
            "settings/SettingsIconHelper.kt", "settings/SettingsFragment.kt",
            "terminal/remote/ConnectionsActivity.kt", "storage/AddStorageDialogFragment.kt"
        )
        val preview = Regex("(ui|file)([a-z0-9]+)_|ui_style_|launcher_|omedit_|om_store_")
        var checked = 0
        for (source in sources) {
            val text = File(java, "me/zhanghai/android/files/$source").readText()
            for (match in Regex("R\\.drawable\\.([a-z0-9_]+)").findAll(text)) {
                val name = match.groupValues[1]
                if (name in kept || preview.matchesAt(name, 0) || name.startsWith("drawer_icon_circle")) continue
                val glyph = R.drawable::class.java.getField(name).getInt(null)
                assertTrue("$source: $name has no line icon", UiIconStyles.lineIcon(glyph, full) != null)
                checked++
            }
        }
        assertTrue("glyphs checked: $checked", checked > 100)
    }
}
