package com.kingzcheung.xime.learning

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 候选重排单测：学习信号只能在有证据时上移，九键还要固定首选位。
 */
class CandidateRankerTest {

    private fun store(): WordLearningStore = WordLearningStore(directory = null)

    @Test
    fun `高频词会被上移，但不会越过阈值乱跳`() {
        val store = store()
        repeat(3) { store.recordCommitted("公园", LearningProfile.BALANCED) }
        val texts = listOf("公", "攻", "公园", "工")

        val order = CandidateRanker.rankOrder(
            candidates = texts,
            lookup = store,
            profile = LearningProfile.BALANCED,
            prev = "",
            nowMs = System.currentTimeMillis(),
        )
        assertEquals("学过三次的词应被提到首位", "公园", texts[order[0]])
    }

    @Test
    fun `九键固定首选位，只允许其后上移`() {
        val store = store()
        repeat(3) { store.recordCommitted("公园", LearningProfile.BALANCED) }
        val texts = listOf("公", "攻", "公园", "工")

        val order = CandidateRanker.rankOrder(
            candidates = texts,
            lookup = store,
            profile = LearningProfile.BALANCED,
            prev = "",
            nowMs = System.currentTimeMillis(),
            pinFirst = true,
        )
        assertEquals("九键首选位必须是引擎首选", 0, order[0])
        assertEquals("学过的词紧随其后", "公园", texts[order[1]])
    }

    @Test
    fun `接续证据在没有学习记录时也能上移候选`() {
        val store = store()
        val texts = listOf("会议", "天气", "天空")

        val order = CandidateRanker.rankOrder(
            candidates = texts,
            lookup = store,
            profile = LearningProfile.BALANCED,
            prev = "今天",
            continues = { it == "天气" },
        )
        assertEquals("词库说「天气」接得上「今天」，应被提前", "天气", texts[order[0]])
    }

    @Test
    fun `没有接续证据时保持引擎原序`() {
        val store = store()
        val texts = listOf("会议", "天气")

        val order = CandidateRanker.rankOrder(
            candidates = texts,
            lookup = store,
            profile = LearningProfile.BALANCED,
            prev = "今天",
            continues = { false },
        )
        assertEquals(texts.indices.toList(), order)
    }

    @Test
    fun `上文搭配能压过单纯的词频`() {
        val store = store()
        repeat(2) {
            store.recordCommitted("今天", LearningProfile.BALANCED)
            store.recordCommitted("天气", LearningProfile.BALANCED)
        }
        store.recordCommitted("天空", LearningProfile.BALANCED)
        store.recordCommitted("天空", LearningProfile.BALANCED)

        val texts = listOf("天空", "天气")
        val order = CandidateRanker.rankOrder(
            candidates = texts,
            lookup = store,
            profile = LearningProfile.BALANCED,
            prev = "今天",
            nowMs = System.currentTimeMillis(),
        )
        assertEquals("今天→天气 的搭配应把天气提到天空之前", "天气", texts[order[0]])
    }

    @Test
    fun `没有学习数据时保持引擎顺序`() {
        val store = store()
        val texts = listOf("公", "攻", "工")
        val order = CandidateRanker.rankOrder(texts, store, LearningProfile.BALANCED, prev = "")
        assertEquals(texts.indices.toList(), order)
    }

    @Test
    fun `忘掉的词不再参与重排与联想`() {
        val store = store()
        store.recordCommitted("今天", LearningProfile.BALANCED)
        store.recordCommitted("天气", LearningProfile.BALANCED)
        assertTrue(store.nextWords("今天", 5).contains("天气"))

        store.forget("天气")
        assertNull(store.stat("天气"))
        assertEquals(0, store.bigram("今天", "天气"))
        assertTrue(store.nextWords("今天", 5).isEmpty())
    }
}
