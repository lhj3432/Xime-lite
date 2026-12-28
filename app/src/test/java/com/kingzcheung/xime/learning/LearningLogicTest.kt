package com.kingzcheung.xime.learning

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 学习逻辑单测：分词、记词档位、下一词联想、候选重排。
 *
 * 这些逻辑是纯 JVM 的（不碰 Android），可直接在 CI/本机跑。
 */
class LearningLogicTest {

    private val now = 1_700_000_000_000L
    private val day = 24L * 60 * 60 * 1000

    // ── 分词 ────────────────────────────────────────────────────────

    @Test
    fun `segment 优先匹配已学词并按字步进`() {
        val known = setOf("我们", "明天", "公园")
        val tokens = ChineseTokenizer.segment("我们明天去公园", isKnown = { it in known })
        assertEquals(listOf("我们", "明天", "去", "公园"), tokens)
    }

    @Test
    fun `segment 丢弃非中文片段`() {
        val tokens = ChineseTokenizer.segment("hello 你好 world 123")
        assertEquals(listOf("你好"), tokens)
    }

    @Test
    fun `trailingToken 句尾是标点则不联想`() {
        assertNull(ChineseTokenizer.trailingToken("今天天气不错。"))
        assertNull(ChineseTokenizer.trailingToken("test abc"))
        assertEquals(
            "公园",
            ChineseTokenizer.trailingToken("我们明天去公园", isKnown = { it == "公园" })
        )
    }

    // ── 记词档位 ─────────────────────────────────────────────────────

    @Test
    fun `保守档不记单字且要求两次以上才参与排序`() {
        val store = WordLearningStore(directory = null)
        val recorded = store.recordCommitted("我", LearningProfile.CONSERVATIVE)
        assertTrue("保守档单字不入账", recorded.isEmpty())
        assertNull(store.stat("我"))

        val words = store.recordCommitted("你好", LearningProfile.CONSERVATIVE)
        assertEquals(listOf("你好"), words)
        val stat = store.stat("你好")!!
        assertTrue("首次数值低于保守档排序门槛", stat.count < LearningProfile.CONSERVATIVE.minCountForRanking)
    }

    @Test
    fun `均衡档单字折半记账`() {
        val store = WordLearningStore(directory = null)
        store.recordCommitted("我", LearningProfile.BALANCED)
        val stat = store.stat("我")!!
        assertEquals(LearningProfile.BALANCED.learnGain * 0.5f, stat.count, 0.001f)
    }

    @Test
    fun `跨次上屏建立词语搭配`() {
        val store = WordLearningStore(directory = null)
        store.recordCommitted("我们", LearningProfile.BALANCED)
        store.recordCommitted("公园", LearningProfile.BALANCED)
        store.recordCommitted("去公园", LearningProfile.BALANCED)
        // 学过的「公园」在第三次上屏里被完整切出，搭配链是「公园→去→公园」
        assertEquals(1, store.bigram("我们", "公园"))
        assertEquals(1, store.bigram("公园", "去"))
        assertEquals(1, store.bigram("去", "公园"))
        assertTrue(store.prevTotal("公园") >= 1)
        assertEquals("公园", store.lastToken)
    }

    @Test
    fun `下一词联想优先给搭配词`() {
        val store = WordLearningStore(directory = null)
        repeat(3) { store.recordCommitted("因为", LearningProfile.BALANCED) }
        store.recordCommitted("所以", LearningProfile.BALANCED)
        store.recordCommitted("因为", LearningProfile.BALANCED)
        val next = store.nextWords("所以", 3)
        assertEquals("因为", next.firstOrNull())
    }

    @Test
    fun `学习库落盘后可重新加载`() {
        val dir = createTempDir()
        try {
            val store = WordLearningStore(dir)
            store.recordCommitted("公园", LearningProfile.BALANCED)
            store.recordCommitted("很好", LearningProfile.BALANCED)
            store.saveNow()

            val reloaded = WordLearningStore(dir)
            reloaded.load()
            assertTrue(reloaded.isLoaded)
            assertTrue(reloaded.stat("公园") != null)
            assertEquals(1, reloaded.bigram("公园", "很好"))
        } finally {
            dir.deleteRecursively()
        }
    }

    // ── 候选重排 ─────────────────────────────────────────────────────

    private fun lookup(
        words: Map<String, WordStat> = emptyMap(),
        bigrams: Map<Pair<String, String>, Int> = emptyMap(),
        last: String = "",
    ): LearningLookup = object : LearningLookup {
        override fun stat(word: String): WordStat? = words[word]
        override fun bigram(prev: String, next: String): Int = bigrams[prev to next] ?: 0
        override fun prevTotal(prev: String): Int =
            bigrams.filterKeys { it.first == prev }.values.sum()
        override val lastToken: String = last
    }

    @Test
    fun `没有学习数据时保持引擎原始顺序`() {
        val order = CandidateRanker.rankOrder(
            listOf("音位", "因为", "因位"), lookup(), LearningProfile.BALANCED, nowMs = now
        )
        assertEquals(listOf(0, 1, 2), order)
    }

    @Test
    fun `高频且搭配强的候选上移`() {
        val l = lookup(
            words = mapOf("因为" to WordStat(6f, now)),
            bigrams = mapOf(("所以" to "因为") to 3),
        )
        val order = CandidateRanker.rankOrder(
            listOf("音位", "因为", "因位"), l, LearningProfile.BALANCED, prev = "所以", nowMs = now
        )
        assertEquals(1, order.first())
    }

    @Test
    fun `上移幅度受档位限制`() {
        val candidates = listOf("甲", "乙", "丙", "丁", "戊")
        val l = lookup(
            words = mapOf("戊" to WordStat(40f, now)),
            bigrams = mapOf(("前" to "戊") to 5),
        )
        val order = CandidateRanker.rankOrder(
            candidates, l, LearningProfile.BALANCED, prev = "前", nowMs = now
        )
        // 均衡档最多上移 3 位：索引 4 → 不低于 1
        assertEquals(1, order.indexOf(4))
    }

    @Test
    fun `久未使用的词靠前力度衰减`() {
        val fresh = CandidateRanker.score(
            "因为", lookup(words = mapOf("因为" to WordStat(3f, now))),
            "", LearningProfile.BALANCED, nowMs = now
        )
        val stale = CandidateRanker.score(
            "因为", lookup(words = mapOf("因为" to WordStat(3f, now - 120 * day))),
            "", LearningProfile.BALANCED, nowMs = now
        )
        assertTrue("四个月前用过的词分数应明显更低", fresh > stale + 0.2f)
    }

    @Test
    fun `长词与单字有惩罚`() {
        val one = CandidateRanker.score(
            "和", lookup(words = mapOf("和" to WordStat(5f, now))), "", LearningProfile.BALANCED, nowMs = now
        )
        val long = CandidateRanker.score(
            "中华人民共和国", lookup(words = mapOf("中华人民共和国" to WordStat(5f, now))),
            "", LearningProfile.BALANCED, nowMs = now
        )
        val two = CandidateRanker.score(
            "因为", lookup(words = mapOf("因为" to WordStat(5f, now))), "", LearningProfile.BALANCED, nowMs = now
        )
        assertTrue("同权重下双字词得分最高", two > one && two > long)
    }

    private fun createTempDir(): File =
        File.createTempFile("learning-test", "").let { file ->
            file.delete()
            file.mkdirs()
            file
        }
}
