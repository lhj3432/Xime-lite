package com.kingzcheung.xime.learning

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 通用词库（内置词库接续联想）：只测解析与候选顺序，词库文件本身不进单测。 */
class GeneralLexiconTest {

    private val sample = listOf(
        "# Rime dictionary",
        "---",
        "name: pinyin_simp",
        "...",
        "天\ttian\t0",
        "天天\ttian tian\t13284",
        "天气\ttian qi\t7331",
        "天涯\ttian ya\t8482",
        "天空\ttian kong\t4710",
        "们的\tmen de\t2135",
        "目的\tmu de\t5000",
        "还是\thai shi\t4000",
        "回复日期\thui fu ri qi\t199248",
        "输入法\tshu ru fa\t1200",
        "输入\tshu ru\t900",
        "输入\tinvalid\tnot-a-number",
    )

    private val index get() = GeneralLexicon.buildIndex(sample.asSequence())

    @Test
    fun `索引只留多字词并按词频排序`() {
        val idx = index
        // 单字词不进索引（没有接续意义）
        assertEquals(listOf("天天", "天涯", "天气", "天空"), idx["天"]?.map { it.word })
        // 不做噪声过滤：「目的」「还是」「们的」这类词照收，否则会误伤正经词
        assertEquals(listOf("目的"), idx["目"]?.map { it.word })
        assertEquals(listOf("还是"), idx["还"]?.map { it.word })
        assertEquals(listOf("们的"), idx["们"]?.map { it.word })
        assertEquals(listOf("回复日期"), idx["回"]?.map { it.word })
    }

    @Test
    fun `末字接续给出词频靠前的词`() {
        assertEquals(listOf("天天", "天涯"), GeneralLexicon.candidatesFrom(index, "今天", 2))
    }

    @Test
    fun `末两字接续排在末字接续之前`() {
        // 「输入」先给 输入法（末两字强接续），再补以「入」开头的词（样例里没有）
        assertEquals(listOf("输入法"), GeneralLexicon.candidatesFrom(index, "输入", 3))
    }

    @Test
    fun `不返回前词本身且受条数限制`() {
        val out = GeneralLexicon.candidatesFrom(index, "天天", 5)
        assertTrue(!out.contains("天天"))
        assertTrue(out.size <= 5)
        assertEquals(emptyList<String>(), GeneralLexicon.candidatesFrom(index, "今天", 0))
        assertEquals(emptyList<String>(), GeneralLexicon.candidatesFrom(emptyMap(), "今天", 3))
    }

    @Test
    fun `接续判定与候选同源`() {
        val idx = index
        assertTrue(GeneralLexicon.continuesIn(idx, "今天", "天气"))
        assertTrue(GeneralLexicon.continuesIn(idx, "输入", "输入法"))
        // 前词本身不算接续，单字也不算
        assertTrue(!GeneralLexicon.continuesIn(idx, "天气", "天气"))
        assertTrue(!GeneralLexicon.continuesIn(idx, "今天", "会"))
        assertTrue(!GeneralLexicon.continuesIn(emptyMap(), "今天", "天气"))
    }

    @Test
    fun `非汉字前缀不影响取末尾汉字`() {
        // 末尾是英文时上游不会调用，这里只保证不会因为取末字越界
        assertEquals(listOf("天天", "天涯"), GeneralLexicon.candidatesFrom(index, "OK今天", 2))
    }
}
