/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.navigation

import org.junit.Assert.assertEquals
import org.junit.Test

class DrawerItemsTest {
    private val listed = listOf("a", "b", "c")

    @Test
    fun hidesWhatIsUnchecked() {
        assertEquals(setOf("b"), DrawerItems.hiddenAfter(emptySet(), listed, setOf("a", "c")))
    }

    @Test
    fun showsAgainWhatIsChecked() {
        assertEquals(emptySet<String>(), DrawerItems.hiddenAfter(setOf("a", "b"), listed, setOf("a", "b", "c")))
    }

    @Test
    fun keepsWhatWasNotListed() {
        // The recycle bin is not listed while it is turned off: it is still hidden once it is on.
        assertEquals(setOf("bin", "a"), DrawerItems.hiddenAfter(setOf("bin"), listed, setOf("b", "c")))
    }
}
