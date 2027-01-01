package com.kingzcheung.xime.learning

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 通用联想词的排序：词库顺序做基准，个人词频把惯用词往前顶。 */
class GeneralRankerTest {

    @Test
    fun `没有个人记录时保持词库顺序`() {
        val pool = listOf("天天", "天涯", "天气", "天空")
        assertEquals(
            listOf("天天", "天涯"),
            GeneralRanker.rank(pool, 2) { 0f }
        )
    }

    @Test
    fun `个人用过的词能压过词库靠前的词`() {
        val pool = listOf("天天", "天涯", "天气", "天空")
        val used = mapOf("天气" to 3f)
        val out = GeneralRanker.rank(pool, 2) { used[it] ?: 0f }
        assertEquals(listOf("天气", "天天"), out)
    }

    @Test
    fun `只用过一次不足以翻过词库首位`() {
        val pool = listOf("天天", "天涯", "天气")
        val out = GeneralRanker.rank(pool, 1) { if (it == "天气") 0.5f else 0f }
        assertEquals(listOf("天天"), out)
    }

    @Test
    fun `池子不够时原样返回`() {
        val pool = listOf("天天", "天气")
        assertEquals(pool, GeneralRanker.rank(pool, 3) { 0f })
        assertEquals(emptyList<String>(), GeneralRanker.rank(emptyList(), 2) { 0f })
        assertEquals(emptyList<String>(), GeneralRanker.rank(pool, 0) { 0f })
    }

    @Test
    fun `同分时保留词库先后且不重复`() {
        val pool = listOf("天气", "天空", "天涯")
        val out = GeneralRanker.rank(pool, 3) { 2f }
        assertEquals(pool, out)
        assertTrue(out.size == out.toSet().size)
    }
}
