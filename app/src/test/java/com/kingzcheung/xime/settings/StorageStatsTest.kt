package com.kingzcheung.xime.settings

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StorageStatsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `directorySize sums nested files`() {
        val root = tempFolder.newFolder("data")
        File(root, "a.txt").writeText("12345", Charsets.UTF_8)
        val nested = File(root, "build/sub").apply { mkdirs() }
        File(nested, "b.bin").writeBytes(ByteArray(7))

        assertEquals(12L, StorageStats.directorySize(root))
    }

    @Test
    fun `directorySize returns zero for missing path`() {
        assertEquals(0L, StorageStats.directorySize(File(tempFolder.root, "nope")))
        assertEquals(0L, StorageStats.directorySize(null))
    }

    @Test
    fun `directorySize accepts a single file`() {
        val file = tempFolder.newFile("one.log").apply { writeBytes(ByteArray(3)) }
        assertEquals(3L, StorageStats.directorySize(file))
    }
}
