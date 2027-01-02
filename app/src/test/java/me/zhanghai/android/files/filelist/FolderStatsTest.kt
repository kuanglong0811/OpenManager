/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor

/** Items and size of the folders in the list (#46): what is measured, when, and what is kept. */
class FolderStatsTest {
    /** Runs what it is given when told to, so that each step can be looked at. */
    private class ManualExecutor : Executor {
        val tasks = ArrayDeque<Runnable>()
        override fun execute(command: Runnable) {
            tasks.addLast(command)
        }

        fun runAll() {
            while (tasks.isNotEmpty()) tasks.removeFirst().run()
        }
    }

    private class FakeMeasurer : FolderStats.Measurer {
        var bytes = 100L
        val counted = ArrayList<String>()
        val measured = ArrayList<String>()
        var duringMeasure: () -> Unit = {}

        override fun countItems(path: String): Int? {
            counted.add(path)
            return if (path.endsWith("locked")) null else 3
        }

        override fun measureBytes(path: String, isCancelled: () -> Boolean): Long? {
            measured.add(path)
            duringMeasure()
            return if (isCancelled()) null else bytes
        }
    }

    private val counts = ManualExecutor()
    private val sizes = ManualExecutor()
    private val measurer = FakeMeasurer()
    private var now = 0L
    private val stats = FolderStats(counts, sizes, { it.run() }, measurer, maxEntries = 3, maxAgeMillis = 1000) { now }

    private fun runAll() {
        counts.runAll()
        sizes.runAll()
    }

    @Test
    fun theCountComesFirstAndThenTheSize() {
        val seen = ArrayList<FolderStats.Stats?>()
        stats.request("row", "/a", 1) { seen.add(stats.get("/a")) }
        assertNull(stats.get("/a"))
        counts.runAll()
        assertEquals(listOf<FolderStats.Stats?>(FolderStats.Stats(3, null)), seen)
        sizes.runAll()
        assertEquals(FolderStats.Stats(3, 100), seen.last())
        // Known now: nothing is measured again.
        stats.request("row", "/a", 1) {}
        runAll()
        assertEquals(1, measurer.measured.size)
    }

    @Test
    fun aRowThatLeavesTheScreenCancelsItsFolder() {
        stats.request("row", "/a", 1) { throw AssertionError("cancelled") }
        stats.cancel("row", "/a")
        runAll()
        assertTrue(measurer.counted.isEmpty())

        stats.request("row", "/b", 1) {}
        measurer.duringMeasure = { stats.cancel("row", "/b") }
        runAll()
        assertEquals(FolderStats.Stats(3, null), stats.get("/b"))
        // It was not finished: the next time it is measured.
        measurer.duringMeasure = {}
        stats.request("row", "/b", 1) {}
        runAll()
        assertEquals(FolderStats.Stats(3, 100), stats.get("/b"))
    }

    @Test
    fun bothPanelsShareAFolderBeingMeasured() {
        var calls = 0
        stats.request("left", "/a", 1) { calls++ }
        stats.request("right", "/a", 1) { calls++ }
        stats.cancel("left", "/a")
        runAll()
        assertEquals(1, measurer.measured.size)
        assertEquals(2, calls)
    }

    @Test
    fun aChangeInsideMeasuresTheFoldersAboveAgain() {
        for (path in listOf("/a", "/a/b", "/ab")) stats.request("row", path, 1) {}
        runAll()
        measurer.measured.clear()
        measurer.bytes = 50
        stats.invalidate("/a/b/c")
        // The old numbers stay until there are new ones.
        assertEquals(FolderStats.Stats(3, 100), stats.get("/a"))
        for (path in listOf("/a", "/a/b", "/ab")) stats.request("row", path, 1) {}
        counts.runAll()
        assertEquals(FolderStats.Stats(3, 100), stats.get("/a"))
        sizes.runAll()
        assertEquals(listOf("/a", "/a/b"), measurer.measured)
        assertEquals(FolderStats.Stats(3, 50), stats.get("/a"))
    }

    @Test
    fun anotherModificationTimeOrAgeMeasuresAgain() {
        stats.request("row", "/a", 1) {}
        runAll()
        stats.request("row", "/a", 2) {}
        runAll()
        assertEquals(2, measurer.measured.size)
        now = 1000
        stats.request("row", "/a", 2) {}
        runAll()
        assertEquals(3, measurer.measured.size)
    }

    @Test
    fun whatIsKeptIsBoundedAndUnreadableFoldersAreNotTriedAgain() {
        for (i in 1..10) stats.request("row", "/$i", 1) {}
        runAll()
        assertNull(stats.get("/1"))
        assertEquals(FolderStats.Stats(3, 100), stats.get("/10"))
        stats.request("row", "/locked", 1) {}
        runAll()
        stats.request("row", "/locked", 1) {}
        runAll()
        assertEquals(1, measurer.counted.count { it == "/locked" })
        assertEquals(FolderStats.Stats(null, null), stats.get("/locked"))
    }

    private fun folder(path: String?) = SelectionSize.Item(0, true, path, 1)

    @Test
    fun theSelectionAddsWhatItsFoldersHold() {
        var changes = 0
        val selection = SelectionSize(stats) { changes++ }
        val file = SelectionSize.Item(7, false, null, 0)
        // More folders than the stats keep: each one counts all the same.
        val items = listOf(file) + (1..5).map { folder("/d$it") }
        assertEquals(SelectionSize.Total(7, 5, 0, true), selection.total(items))
        runAll()
        assertEquals(5, changes)
        assertEquals(SelectionSize.Total(507, 5, 0, false), selection.total(items))
        assertEquals(5, measurer.measured.size)
        // One that a server has and one that cannot be read are counted, and nothing waits for them.
        val odd = items + folder(null) + folder("/locked")
        selection.total(odd)
        runAll()
        assertEquals(SelectionSize.Total(507, 7, 2, false), selection.total(odd))
    }

    @Test
    fun aFolderThatIsNoLongerSelectedIsNotMeasured() {
        val selection = SelectionSize(stats) { throw AssertionError("not selected") }
        selection.total(listOf(folder("/a"), folder("/b")))
        assertEquals(SelectionSize.Total(0, 0, 0, false), selection.total(emptyList()))
        runAll()
        assertTrue(measurer.measured.isEmpty())
        selection.total(listOf(folder("/a")))
        selection.cancel()
        runAll()
        assertTrue(measurer.measured.isEmpty())
    }
}
