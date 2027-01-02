/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.terminal

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalFontsTest {
    @Test
    fun letters_of_one_width_are_monospaced() {
        assertTrue(TerminalFonts.sameWidths { 60f })
        assertTrue(TerminalFonts.sameWidths { if (it == "W") 60.5f else 60f })
    }

    @Test
    fun narrow_letters_are_not_monospaced() {
        assertFalse(TerminalFonts.sameWidths { if (it == "i" || it == "l") 25f else 60f })
        assertFalse(TerminalFonts.sameWidths { if (it == "W") 90f else 60f })
        assertFalse(TerminalFonts.sameWidths { 0f })
    }
}
