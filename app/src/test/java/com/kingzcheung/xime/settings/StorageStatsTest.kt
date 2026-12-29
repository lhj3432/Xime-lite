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
    fun `marketBreakdown excludes builtin snapshot`() {
        val market = tempFolder.newFolder("market")
        File(market, "builtin/overlay").apply { mkdirs() }
        File(market, "builtin/overlay/a.bin").writeBytes(ByteArray(5))
        File(market, "pkg1").apply { mkdirs() }
        File(market, "pkg1/pkg.zip").writeBytes(ByteArray(9))
        File(market, "pkg2.zip").writeBytes(ByteArray(4))

        val breakdown = StorageStats.marketBreakdown(market, "builtin")

        assertEquals(13L, breakdown.clearableBytes)
        assertEquals(5L, breakdown.builtinBytes)
    }

    @Test
    fun `marketBreakdown tolerates missing dir`() {
        val breakdown = StorageStats.marketBreakdown(File(tempFolder.root, "nope"), "builtin")
        assertEquals(0L, breakdown.clearableBytes)
        assertEquals(0L, breakdown.builtinBytes)
    }

    @Test
    fun `clearableSize counts only one-click eligible categories`() {
        val categories = listOf(
            StorageStats.Category("cache", "缓存", "", 100L, clearable = true),
            // 学习记录：可单项清理，但不进一键清理
            StorageStats.Category(
                "learning", "本地学习记录", "", 50L,
                clearable = true, clearAllEligible = false,
            ),
            StorageStats.Category("schemas", "方案与词库", "", 999L, clearable = false),
        )

        assertEquals(100L, StorageStats.clearableSize(categories))
        assertEquals(1149L, StorageStats.totalSize(categories))
    }

    @Test
    fun `directorySize accepts a single file`() {
        val file = tempFolder.newFile("one.log").apply { writeBytes(ByteArray(3)) }
        assertEquals(3L, StorageStats.directorySize(file))
    }
}
