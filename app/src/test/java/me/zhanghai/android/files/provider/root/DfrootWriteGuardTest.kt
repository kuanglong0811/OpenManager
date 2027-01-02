/*
 * Copyright (c) 2027 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.root

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DfrootWriteGuardTest {
    /** /data/local/tmp/link is a link to /system/app, and no other folder is one. */
    private fun isOfSystem(path: String, followLinks: Boolean) = DfrootWriteGuard.isOfSystem(path, followLinks) {
        it.replaceFirst("/data/local/tmp/link", "/system/app")
    }

    @Test
    fun theSystemAndWhatStartsItAreProtected() {
        for (path in listOf(
            "/", "/system/framework/a.dex", "/vendor/etc/fstab.qcom", "/data/adb/modules/x", "/dev/block/by-name/boot",
            "/data/../system/build.prop", "/mnt/vendor/efs/imei", "/init.rc"
        )) {
            assertTrue(path, isOfSystem(path, true))
            assertTrue(path, isOfSystem(path, false))
        }
    }

    @Test
    fun theFilesOfAppsAndOfTheUserAreNot() {
        for (path in listOf(
            "/data/data/com.example/files/a.dex", "/data/app/x/base.apk", "/data/local/tmp/system/a",
            "/storage/emulated/0/system/boot.img", "/storage/emulated/0/Android/data/a/b", "/sdcard/vendor/x"
        )) {
            assertFalse(path, isOfSystem(path, true))
            assertFalse(path, isOfSystem(path, false))
        }
    }

    @Test
    fun aLinkIsFollowedOnlyWhenTheChangeIsMadeThroughIt() {
        assertTrue(isOfSystem("/data/local/tmp/link", true))
        // Deleting the link leaves the system as it was.
        assertFalse(isOfSystem("/data/local/tmp/link", false))
        // What is inside the folder it points to is the system, in both cases.
        assertTrue(isOfSystem("/data/local/tmp/link/a.apk", false))
    }
}
