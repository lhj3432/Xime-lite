package com.kingzcheung.xime.learning

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 本地学习库单测：记词、搭配、联想、档位差异。
 *
 * 构造时不传目录、不传 scope：只验证内存态（落盘走 IO 线程，单测不碰磁盘）。
 */
class WordLearningStoreTest {

    private val store = WordLearningStore(directory = null)

    @Test
    fun `相邻两词形成搭配并可联想`() {
        store.recordCommitted("今天", LearningProfile.BALANCED)
        store.recordCommitted("天气", LearningProfile.BALANCED)

        assertEquals(1, store.bigram("今天", "天气"))
        assertEquals(listOf("天气"), store.nextWords("今天", 5))
        // 反向搭配不应凭空出现
        assertEquals(0, store.bigram("天气", "今天"))
    }

    @Test
    fun `没有搭配证据时不给联想`() {
        store.recordCommitted("今天", LearningProfile.BALANCED)
        assertTrue("没有上文搭配就该空，不能拿全局高频词凑数", store.nextWords("明天", 5).isEmpty())
        assertTrue(store.nextWords("", 5).isEmpty())
    }

    @Test
    fun `搭配按次数排序且过滤单字`() {
        store.recordCommitted("去", LearningProfile.BALANCED)
        store.recordCommitted("公园", LearningProfile.BALANCED)
        store.recordCommitted("去", LearningProfile.BALANCED)
        store.recordCommitted("公园", LearningProfile.BALANCED)

        assertEquals(2, store.bigram("去", "公园"))
        assertEquals(listOf("公园"), store.nextWords("去", 5))
        // 「公园」后面只接过单字「去」，联想位不展示单字
        assertTrue(store.nextWords("公园", 5).isEmpty())
    }

    @Test
    fun `标点英文与空白不记词`() {
        val recorded = store.recordCommitted("ok，123 ", LearningProfile.BALANCED)
        assertTrue(recorded.isEmpty())
        assertNull(store.stat("ok"))
        assertNull(store.stat("123"))
    }

    @Test
    fun `单字在均衡档权重低于多字词`() {
        store.recordCommitted("的", LearningProfile.BALANCED)
        store.recordCommitted("天气", LearningProfile.BALANCED)
        val single = store.stat("的")
        val word = store.stat("天气")
        assertNotNull(single)
        assertNotNull(word)
        assertTrue(single!!.count < word!!.count)
    }

    @Test
    fun `保守档不记单字但保留搭配`() {
        store.recordCommitted("我", LearningProfile.CONSERVATIVE)
        store.recordCommitted("们", LearningProfile.CONSERVATIVE)
        assertNull("保守档单字不入词表", store.stat("我"))
        assertEquals("单字仍参与相邻搭配统计", 1, store.bigram("我", "们"))
    }

    @Test
    fun `重复上屏累积权重`() {
        store.recordCommitted("天气", LearningProfile.BALANCED)
        val once = store.stat("天气")!!.count
        store.recordCommitted("天气", LearningProfile.BALANCED)
        val twice = store.stat("天气")!!.count
        assertTrue(twice > once)
        assertEquals(once * 2, twice, 0.001f)
    }

    @Test
    fun `lastToken 跟随最近一次上屏`() {
        store.recordCommitted("今天", LearningProfile.BALANCED)
        assertEquals("今天", store.lastToken)
        store.recordCommitted("天气不错", LearningProfile.BALANCED)
        assertEquals("不错", store.lastToken)
    }

    /** 生成 n 个互不相同的两字词（汉字码点连续取，避免依赖真实词表）。 */
    private fun fillWords(store: WordLearningStore, n: Int) {
        var made = 0
        var i = 0
        while (made < n) {
            val a = (0x4E00 + i % 2000).toChar()
            val b = (0x4E00 + i / 2000).toChar()
            store.recordCommitted("$a$b", LearningProfile.BALANCED)
            made++
            i++
        }
    }

    @Test
    fun `超过词表上限时淘汰冷词并累计计数`() {
        val s = WordLearningStore(directory = null)
        fillWords(s, 5001)
        assertEquals("先确认确实超限", 5001, s.stats().words)

        s.prune()

        assertEquals("裁剪到 4500 条（尾部 10% 淘汰）", 4500, s.stats().words)
        assertEquals("淘汰条数要记账", 501, s.stats().trimmed)
    }

    @Test
    fun `调小词表上限立即按新上限裁剪`() {
        val s = WordLearningStore(directory = null)
        fillWords(s, 1200)
        assertEquals(1200, s.stats().words)

        s.setMaxWords(1000)

        assertEquals(1000, s.maxWords)
        assertEquals("按上限的 90% 保留", 900, s.stats().words)
        assertEquals("多出来的 300 条算淘汰", 300, s.stats().trimmed)
    }

    @Test
    fun `词表上限超出范围时夹到边界`() {
        val s = WordLearningStore(directory = null)
        s.setMaxWords(10)
        assertEquals(WordLearningStore.MIN_MAX_WORDS, s.maxWords)
        s.setMaxWords(999_999)
        assertEquals(WordLearningStore.MAX_MAX_WORDS, s.maxWords)
    }

    @Test
    fun `放宽上限后不再按旧上限裁剪`() {
        val s = WordLearningStore(directory = null)
        s.setMaxWords(3000)
        fillWords(s, 1200)
        s.prune()
        assertEquals("上限 3000 时 1200 条不该被裁", 1200, s.stats().words)
        assertEquals(0, s.stats().trimmed)
    }

    @Test
    fun `搭配上限跟随词表上限`() {
        val s = WordLearningStore(directory = null)
        s.setMaxWords(1000)
        assertEquals("搭配上限 = 词表 × 8", 8000, WordLearningStore.bigramCapFor(1000))

        // 100 个前词 × 81 个后词，来回各记一遍，约 1.6 万条搭配，远超 8000 上限
        for (a in 0 until 100) {
            val prev = "${(0x4E00 + a).toChar()}前"
            for (b in 0..80) {
                val next = "${(0x4E00 + b).toChar()}后"
                s.recordCommitted(prev, LearningProfile.BALANCED)
                s.recordCommitted(next, LearningProfile.BALANCED)
            }
        }
        assertTrue("先确认确实超限", s.stats().bigrams > 8000)

        s.prune()

        assertEquals("按搭配上限的 90% 保留", 7200, s.stats().bigrams)
        assertEquals("词条未超限不该被动", 181, s.stats().words)
    }

    @Test
    fun `搭配系数可调并立即按新上限裁剪`() {
        val s = WordLearningStore(directory = null)
        s.setMaxWords(1000)
        assertEquals("默认系数 8", 8000, WordLearningStore.bigramCapFor(1000))

        for (a in 0 until 100) {
            val prev = "${(0x4E00 + a).toChar()}前"
            for (b in 0..60) {
                val next = "${(0x4E00 + b).toChar()}后"
                s.recordCommitted(prev, LearningProfile.BALANCED)
                s.recordCommitted(next, LearningProfile.BALANCED)
            }
        }
        assertTrue(s.stats().bigrams > 8000)

        s.setBigramsPerWord(4)

        assertEquals(4, s.bigramsPerWord)
        assertEquals("上限 = 词表 1000 × 系数 4", 4000, WordLearningStore.bigramCapFor(1000, 4))
        assertEquals("按新上限的 90% 立即裁剪", 3600, s.stats().bigrams)
    }

    @Test
    fun `搭配系数越界夹到边界`() {
        val s = WordLearningStore(directory = null)
        s.setBigramsPerWord(1)
        assertEquals(WordLearningStore.MIN_BIGRAMS_PER_WORD, s.bigramsPerWord)
        s.setBigramsPerWord(99)
        assertEquals(WordLearningStore.MAX_BIGRAMS_PER_WORD, s.bigramsPerWord)
    }

    @Test
    fun `解析导出的学习记录并统计规模`() {
        val text = buildString {
            append("# Xime 本地学习记录（词频 + 相邻搭配）\n")
            append("# 行格式说明\n")
            append("W\t今天\t2.00\t1700000000000\n")
            append("W\t天气\t1.00\t1700000000001\n")
            append("B\t今天\t天气\t3\n")
            append("T\t7\n")
        }
        val stats = WordLearningStore.countSnapshot(text)
        assertEquals(2, stats.words)
        assertEquals(1, stats.bigrams)
        assertEquals(7, stats.trimmed)
    }

    @Test
    fun `导入分析给出新增数与文件记录的上限`() {
        val dir = java.nio.file.Files.createTempDirectory("xime-learning-analyze").toFile()
        try {
            val base = WordLearningStore(directory = dir)
            base.recordCommitted("今天", LearningProfile.BALANCED)
            base.saveNow()

            val text = buildString {
                append("# Xime 本地学习记录（词频 + 相邻搭配）\n")
                append("# learning-max-words: 10000\n")
                append("# learning-bigrams-per-word: 12\n")
                append("W\t今天\t5.00\t1800000000000\n")
                append("W\t世界\t1.00\t1800000000001\n")
                append("B\t今天\t世界\t2\n")
            }
            val analysis = WordLearningStore.analyzeImport(dir, text)
            assertEquals(2, analysis.fileWords)
            assertEquals(1, analysis.fileBigrams)
            assertEquals(1, analysis.newWords)
            assertEquals(1, analysis.newBigrams)
            assertEquals(10000, analysis.maxWords)
            assertEquals(12, analysis.bigramsPerWord)
            assertTrue(analysis.differsFrom(5000, 8))
            // 本机与之相同就不提示同步
            assertTrue(!analysis.differsFrom(10000, 12))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `合并导入学习记录时同词取较大次数`() {
        val dir = java.nio.file.Files.createTempDirectory("xime-learning-import").toFile()
        try {
            val base = WordLearningStore(directory = dir)
            base.recordCommitted("今天", LearningProfile.BALANCED)
            base.recordCommitted("天气", LearningProfile.BALANCED)
            base.saveNow()

            val incoming = "W\t今天\t9.00\t1800000000000\nW\t世界\t1.00\t1800000000001\n"

            val result = WordLearningStore.importSnapshot(dir, incoming)
            assertTrue("有新增就该报 merged", result.merged)
            assertEquals(2, result.fileWords)

            // 读回确认：词数变为 3（今天 / 天气 / 世界），今天的次数被抬到 9
            val reader = WordLearningStore(directory = dir)
            reader.load()
            val stats = reader.stats()
            assertEquals(3, stats.words)
            assertEquals("同词取较大次数", 9f, reader.stat("今天")!!.count, 0.001f)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `导出快照含词条与搭配并带可读行格式`() {
        val dir = java.nio.file.Files.createTempDirectory("xime-learning-export").toFile()
        try {
            val s = WordLearningStore(directory = dir)
            s.recordCommitted("今天", LearningProfile.BALANCED)
            s.recordCommitted("天气", LearningProfile.BALANCED)
            s.saveNow()

            val text = WordLearningStore.exportSnapshot(dir)
            assertNotNull("有记录就该导出", text)
            assertTrue(text!!.contains("W\t今天"))
            assertTrue(text.contains("B\t今天\t天气\t1"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `淘汰计数随快照落盘并能在下次启动读回`() {
        val dir = java.nio.file.Files.createTempDirectory("xime-learning").toFile()
        try {
            val writer = WordLearningStore(directory = dir)
            fillWords(writer, 5001)
            writer.saveNow()

            val reader = WordLearningStore(directory = dir)
            reader.load()
            assertEquals(4500, reader.stats().words)
            assertEquals(501, reader.stats().trimmed)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `用户词库里的冷词不会被淘汰`() {
        val s = WordLearningStore(directory = null)
        // 先上屏的词最冷（创建最早、新近度最低），不加保护必然被裁掉
        s.recordCommitted("免裁", LearningProfile.BALANCED)
        fillWords(s, 5000)
        assertEquals(5001, s.stats().words)

        s.protectedWordsProvider = { setOf("免裁") }
        s.prune()

        assertNotNull("用户词库里的词必须留下", s.stat("免裁"))
        assertEquals("其余仍按上限裁剪", 4500, s.stats().words)
        assertEquals(501, s.stats().trimmed)
    }

    @Test
    fun `保护集合读不出来时整轮不裁剪`() {
        val s = WordLearningStore(directory = null)
        fillWords(s, 5001)
        s.protectedWordsProvider = { null }

        s.prune()

        assertEquals("读不到保护集合就不裁，宁可超限也不误伤", 5001, s.stats().words)
        assertEquals(0, s.stats().trimmed)
    }

    @Test
    fun `未注入保护提供者时按无保护裁剪`() {
        val s = WordLearningStore(directory = null)
        fillWords(s, 5001)
        s.prune()
        assertEquals(4500, s.stats().words)
    }

    @Test
    fun `受保护词条数只数交集`() {
        val s = WordLearningStore(directory = null)
        s.recordCommitted("苹果", LearningProfile.BALANCED)
        s.recordCommitted("香蕉", LearningProfile.BALANCED)

        assertEquals(1, s.protectedCount(setOf("苹果", "用户词库里别的词")))
        assertEquals(0, s.protectedCount(emptySet()))
        assertEquals(2, s.protectedCount(setOf("苹果", "香蕉")))
    }

    @Test
    fun `protectionForRead 复用同一份快照`() {
        val s = WordLearningStore(directory = null)
        var reads = 0
        s.protectedWordsProvider = {
            reads++
            setOf("苹果")
        }

        assertEquals(setOf("苹果"), s.protectionForRead())
        assertEquals(setOf("苹果"), s.protectionForRead())
        assertEquals("第二次应复用快照，不再读词库", 1, reads)
    }

    @Test
    fun `未注入提供者时 protectionForRead 返回空集`() {
        val s = WordLearningStore(directory = null)
        assertTrue(s.protectionForRead().isEmpty())
    }

    @Test
    fun `learnedWordsIn 只返回交集`() {
        val s = WordLearningStore(directory = null)
        s.recordCommitted("苹果", LearningProfile.BALANCED)
        s.recordCommitted("香蕉", LearningProfile.BALANCED)

        assertEquals(setOf("苹果"), s.learnedWordsIn(setOf("苹果", "梨")))
        assertTrue(s.learnedWordsIn(emptySet()).isEmpty())
    }

    @Test
    fun `recentActiveCount 按时间窗统计`() {
        val s = WordLearningStore(directory = null)
        s.recordCommitted("苹果", LearningProfile.BALANCED)
        s.recordCommitted("香蕉", LearningProfile.BALANCED)

        assertEquals(2, s.recentActiveCount(System.currentTimeMillis() - 86_400_000L))
        assertEquals(0, s.recentActiveCount(System.currentTimeMillis() + 60_000L))
    }
}
