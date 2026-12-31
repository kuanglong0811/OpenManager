/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShellFileServiceStarterTest {
    @Test
    fun quotesForTheShell() {
        assertEquals("'/data/app/~~a==/base.apk'", ShellFileServiceStarter.quote("/data/app/~~a==/base.apk"))
        assertEquals("'it'\\''s'", ShellFileServiceStarter.quote("it's"))
    }

    @Test
    fun aServiceNobodyAskedForIsRefused() {
        assertNull(ShellFileServiceStarter.attach("token", null))
        assertNull(ShellFileServiceStarter.attach(null, null))
    }
}
