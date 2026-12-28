package com.kingzcheung.xime.learning

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 自动记词准入单测：只有「纯汉字、长度合理、音节数与字数对得上、非重复提交」才入账。
 */
class AutoLearnPolicyTest {

    private val now = 1_700_000_000_000L

    @Before
    fun setUp() {
        AutoLearnPolicy.resetDedupeWindow()
    }

    @Test
    fun `纯汉字词允许记入`() {
        assertTrue(AutoLearnPolicy.shouldMemorize("你好", "ni hao", now))
        assertTrue(AutoLearnPolicy.shouldMemorize("天气预报", "tian qi yu bao", now))
        assertTrue(AutoLearnPolicy.shouldMemorize("的", "de", now))
    }

    @Test
    fun `含数字英文符号或空白不记`() {
        assertFalse(AutoLearnPolicy.shouldMemorize("2026", "2026", now))
        assertFalse(AutoLearnPolicy.shouldMemorize("ok", "ok", now))
        assertFalse(AutoLearnPolicy.shouldMemorize("好a", "hao a", now))
        assertFalse(AutoLearnPolicy.shouldMemorize("你好，", "ni hao", now))
        assertFalse(AutoLearnPolicy.shouldMemorize("你 好", "ni hao", now))
        assertFalse(AutoLearnPolicy.shouldMemorize("😀", "xiao", now))
    }

    @Test
    fun `超长串不记`() {
        val long = "一".repeat(AutoLearnPolicy.MAX_ENTRY_LENGTH + 1)
        assertFalse(AutoLearnPolicy.shouldMemorize(long, List(AutoLearnPolicy.MAX_ENTRY_LENGTH + 1) { "yi" }.joinToString(" "), now))
    }

    @Test
    fun `音节数与字数不符不记`() {
        // 两段 partial 拼歪的长串：字数与拼音音节数对不上
        assertFalse(AutoLearnPolicy.shouldMemorize("几股啊", "ji gu", now))
        assertFalse(AutoLearnPolicy.shouldMemorize("你好", "", now))
    }

    @Test
    fun `同一次选词的重复提交只记一次`() {
        assertTrue(AutoLearnPolicy.shouldMemorize("你好", "ni hao", now))
        assertFalse(AutoLearnPolicy.shouldMemorize("你好", "ni hao", now + 300))
        assertTrue("超过窗口后正常记入", AutoLearnPolicy.shouldMemorize("你好", "ni hao", now + 2_000))
    }

    @Test
    fun `不同词条互不影响`() {
        assertTrue(AutoLearnPolicy.shouldMemorize("你好", "ni hao", now))
        assertTrue(AutoLearnPolicy.shouldMemorize("再见", "zai jian", now + 100))
        assertTrue(AutoLearnPolicy.shouldMemorize("你好", "ni hao", now + 200))
    }

    @Test
    fun `音节切分支持空格撇号连字符`() {
        assertEquals(2, AutoLearnPolicy.syllableCount("ni hao"))
        assertEquals(2, AutoLearnPolicy.syllableCount("xi'an"))
        assertEquals(2, AutoLearnPolicy.syllableCount("ni-hao"))
        assertEquals(0, AutoLearnPolicy.syllableCount("  "))
    }
}
