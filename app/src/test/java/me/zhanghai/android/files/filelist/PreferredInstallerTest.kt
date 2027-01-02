/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import me.zhanghai.android.files.app.installersInUse
import me.zhanghai.android.files.filelist.ApkInstallHelper.Installer
import me.zhanghai.android.files.filelist.DhizukuInstaller.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreferredInstallerTest {
    private fun check(expected: Installer, shizuku: Boolean, root: Boolean, usesShizuku: Boolean = true, usesRoot: Boolean = true) =
        assertEquals(expected, ApkInstallHelper.chooseInstaller(shizuku, root, usesShizuku, usesRoot))

    @Test
    fun `Shizuku goes before root, and root before the system`() {
        check(Installer.SHIZUKU, shizuku = true, root = true)
        check(Installer.SHIZUKU, shizuku = true, root = false)
        check(Installer.ROOT, shizuku = false, root = true)
        check(Installer.SYSTEM, shizuku = false, root = false)
    }

    @Test
    fun `what is turned off in Settings is not used`() {
        check(Installer.SYSTEM, shizuku = true, root = true, usesShizuku = false, usesRoot = false)
        check(Installer.SYSTEM, shizuku = true, root = false, usesShizuku = false)
        check(Installer.ROOT, shizuku = true, root = true, usesShizuku = false)
        check(Installer.SYSTEM, shizuku = false, root = true, usesRoot = false)
    }

    @Test
    fun `the update keeps installing as before`() {
        assertEquals(true to true, installersInUse(prefersShizuku = false, prefersRoot = false))
        assertEquals(true to true, installersInUse(prefersShizuku = true, prefersRoot = false))
        assertEquals(true to true, installersInUse(prefersShizuku = true, prefersRoot = true))
        assertEquals(false to true, installersInUse(prefersShizuku = false, prefersRoot = true))
    }

    @Test
    fun anAppChosenInSettingsGoesFirst() {
        assertEquals(Installer.APP, ApkInstallHelper.chooseInstaller(true, true, true, true, true))
        assertEquals(Installer.APP, ApkInstallHelper.chooseInstaller(false, false, false, false, true))
    }

    @Test
    fun dhizukuGoesFirstOnlyWhenChosen() {
        assertEquals(Installer.DHIZUKU, ApkInstallHelper.chooseInstaller(true, true, true, true, false, true))
        assertEquals(Installer.DHIZUKU, ApkInstallHelper.chooseInstaller(false, false, false, false, false, true))
        assertEquals(Installer.SYSTEM, ApkInstallHelper.chooseInstaller(false, false, false, false, false, false))
    }

    @Test
    fun theStatusOfDhizukuSaysWhatIsMissing() {
        fun check(expected: Status, isInstalled: Boolean, isOwner: Boolean, isAuthorized: Boolean?) =
            assertEquals(expected, DhizukuInstaller.statusOf(isInstalled, isOwner, isAuthorized))
        check(Status.NOT_INSTALLED, isInstalled = false, isOwner = false, isAuthorized = null)
        check(Status.NOT_ACTIVE, isInstalled = true, isOwner = false, isAuthorized = null)
        check(Status.NOT_RESPONDING, isInstalled = true, isOwner = true, isAuthorized = null)
        check(Status.NOT_AUTHORIZED, isInstalled = true, isOwner = true, isAuthorized = false)
        check(Status.READY, isInstalled = true, isOwner = true, isAuthorized = true)
        // Another app that does the work of Dhizuku.
        check(Status.READY, isInstalled = false, isOwner = false, isAuthorized = true)
    }

    @Test
    fun theNormalInstallerFollowsByItselfUnlessItWouldFailToo() {
        fun isFailureOfApk(status: Int, message: String) = DhizukuInstaller.isFailureOfApk(
            SplitApkInstallReceiver.classifyPackageInstallerFailure(status, message)
        )
        // The values of PackageInstaller.STATUS_FAILURE_*.
        assertTrue(isFailureOfApk(5, "INSTALL_FAILED_UPDATE_INCOMPATIBLE: signatures do not match"))
        assertTrue(isFailureOfApk(4, "INSTALL_FAILED_VERSION_DOWNGRADE: Downgrade detected"))
        assertTrue(isFailureOfApk(6, "INSTALL_FAILED_INSUFFICIENT_STORAGE"))
        assertFalse(isFailureOfApk(2, "INSTALL_FAILED_VERIFICATION_FAILURE"))
        assertFalse(isFailureOfApk(1, "INSTALL_FAILED_INTERNAL_ERROR"))
    }

    @Test
    fun bundlesAreNotGivenAsAnApkToTheInstallerOfTheSystem() {
        val apk = "application/vnd.android.package-archive"
        val system = "com.google.android.packageinstaller"
        assertEquals(listOf(apk), ApkInstallerApps.mimeTypes("a.apk", system))
        assertEquals(listOf(apk), ApkInstallerApps.mimeTypes("a.apk", "com.example.installer"))
        for (name in listOf("a.apks", "a.XAPK", "a.apkm")) {
            assertFalse(apk in ApkInstallerApps.mimeTypes(name, system))
            assertEquals(apk, ApkInstallerApps.mimeTypes(name, "com.example.installer").last())
        }
    }
}
