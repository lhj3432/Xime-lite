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
}
