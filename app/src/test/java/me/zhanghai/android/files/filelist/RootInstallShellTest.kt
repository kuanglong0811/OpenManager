/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import me.zhanghai.android.files.util.inSubshell
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * libsu keeps one root shell open, writes each command to it and then asks for the exit code. The
 * install scripts ended with "exit", which closed that shell: the app was installed and the user
 * read "Failed to install with Root: Error code: -1" (user report, 3.8.10).
 */
class RootInstallShellTest {

    @get:Rule
    val folder = TemporaryFolder()

    /** What an open shell answers to [script] and then to the question for its exit code. */
    private fun answer(script: String, pm: String): List<String> {
        val bin = folder.newFolder()
        File(bin, "pm").apply { writeText("#!/bin/sh\n$pm\n"); setExecutable(true) }
        val process = ProcessBuilder("sh").redirectErrorStream(true).apply {
            environment()["PATH"] = "${bin.path}:${System.getenv("PATH")}"
        }.start()
        runCatching { process.outputStream.use { it.write("$script\necho \"code=$?\"\n".toByteArray()) } }
        return process.inputStream.bufferedReader().readLines().also { process.waitFor() }
    }

    private fun apkScript(apk: File, tmp: File) =
        ApkInstallHelper.buildApkPmScript(apk.path, tmp.path, "pm install '${tmp.path}'")

    @Test
    fun installedApkIsReportedAsInstalled() {
        val apk = folder.newFile("it's an app.apk").apply { writeText("apk") }
        val tmp = File(folder.root, "tmp.apk")
        val script = apkScript(apk, tmp)
        assertEquals(listOf("Success", "code=0"), answer(script.inSubshell(), "echo Success"))
        assertFalse("the copy is removed", tmp.exists())
        // Without the subshell the question is never answered: the bug.
        assertEquals(listOf("Success"), answer(script, "echo Success"))
    }

    @Test
    fun failedInstallKeepsItsReasonAndLeavesNoCopy() {
        val apk = folder.newFile("app.apk").apply { writeText("apk") }
        val tmp = File(folder.root, "tmp.apk")
        val answer = answer(apkScript(apk, tmp).inSubshell(), "echo 'Failure [INSTALL_FAILED_X]'; exit 1")
        assertEquals(listOf("Failure [INSTALL_FAILED_X]", "code=1"), answer)
        assertFalse("the copy is removed", tmp.exists())
    }

    /** Android closes the app in the middle of its own installation, and with it the shell that asked. */
    @Test
    fun theAppIsInstalledAndOpenedAgainWhenItsShellIsClosed() {
        val apk = folder.newFile("om.apk").apply { writeText("apk") }
        val done = File(folder.root, "done")
        val opened = File(folder.root, "opened")
        val bin = folder.newFolder()
        fun program(name: String, text: String) = File(bin, name).apply { writeText("#!/bin/sh\n$text\n"); setExecutable(true) }
        program("pm", "sleep 2; echo Success; touch '${done.path}'")
        program("am", "echo \"$*\" > '${opened.path}'")
        val work = File(folder.root, "work")
        val script = ApkInstallHelper.buildSelfInstallScript(apkScript(apk, File(folder.root, "tmp.apk")), work.path, "com.y.om/.Main")
        val pid = File(folder.root, "pid")
        val process = ProcessBuilder("setsid", "sh", "-c", "echo \$\$ > '${pid.path}'\n$script").apply {
            environment()["PATH"] = "${bin.path}:${System.getenv("PATH")}"
        }.start()
        Thread.sleep(1000)
        ProcessBuilder("sh", "-c", "kill -s KILL -- -${pid.readText().trim()}").start().waitFor()
        process.waitFor()
        assertFalse(done.exists())
        for (i in 0 until 100) if (opened.length() == 0L) Thread.sleep(100)
        assertTrue(done.exists())
        assertEquals("start -n com.y.om/.Main", opened.readText().trim())
    }

    @Test
    fun aFailedInstallOfTheAppKeepsItsReason() {
        val apk = folder.newFile("om.apk").apply { writeText("apk") }
        val work = File(folder.root, "work")
        val script = ApkInstallHelper.buildSelfInstallScript(apkScript(apk, File(folder.root, "tmp.apk")), work.path, "com.y.om/.Main")
        val answer = answer(script.inSubshell(), "echo 'Failure [INSTALL_FAILED_X]'; exit 1")
        assertEquals(listOf("Failure [INSTALL_FAILED_X]", "code=1"), answer)
    }

    @Test
    fun splitApksAreReportedAsInstalled() {
        val staging = folder.newFolder("staging")
        File(staging, "0_base.apk").writeText("apk")
        val script = ApkInstallHelper.buildMultiApkPmSessionScript(staging.path, listOf("0_base.apk" to 3L), 34)
        val pm = "case \"$1\" in install-create) echo 'Success: created install session [7]';; install-commit) echo Success;; esac"
        val answer = answer(script.inSubshell(), pm)
        assertEquals(listOf("Success", "code=0"), answer.takeLast(2))
        assertFalse("the staged files are removed", staging.exists())
        assertTrue(answer(script, pm).none { it.startsWith("code=") })
    }
}
