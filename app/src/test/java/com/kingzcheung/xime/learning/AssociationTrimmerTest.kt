package com.kingzcheung.xime.learning

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 联想候选与前文的去重：已上屏的字不再重复让用户打一遍。 */
class AssociationTrimmerTest {

    @Test
    fun `前文整段是候选开头时只留剩余部分`() {
        assertEquals("生", AssociationTrimmer.trim("先", "先生"))
        assertEquals("串", AssociationTrimmer.trim("字符", "字符串"))
        assertEquals("法", AssociationTrimmer.trim("输入", "输入法"))
        assertEquals("器", AssociationTrimmer.trim("机器人", "机器人器"))
    }

    @Test
    fun `只共享一个字的候选不裁`() {
        // 「今天」+「天气」=「今天天气」才是正常说法，裁成「气」会得到「今天气」
        assertEquals("天气", AssociationTrimmer.trim("今天", "天气"))
        assertEquals("天天", AssociationTrimmer.trim("今天", "天天"))
        assertEquals("天空", AssociationTrimmer.trim("明天", "天空"))
        // 前文被候选包含在中间不算重复
        assertEquals("特殊字符", AssociationTrimmer.trim("字符", "特殊字符"))
        assertEquals("天气", AssociationTrimmer.trim("", "天气"))
    }

    @Test
    fun `完全重叠或剩余为空时丢弃`() {
        assertNull(AssociationTrimmer.trim("先", "先"))
        assertNull(AssociationTrimmer.trim("字符", "字符"))
        assertNull(AssociationTrimmer.trim("先", ""))
    }

    @Test
    fun `批量去重保序、去同名并受条数限制`() {
        val out = AssociationTrimmer.apply(
            prev = "字符",
            candidates = listOf("字符串", "字符", "特殊字符", "字符串"),
            limit = 5,
        )
        assertEquals(listOf("串", "特殊字符"), out)

        assertEquals(
            listOf("串"),
            AssociationTrimmer.apply("字符", listOf("字符串", "字符串"), 5)
        )
        assertEquals(
            listOf("串"),
            AssociationTrimmer.apply("字符", listOf("字符串", "特殊字符"), 1)
        )
    }

    @Test
    fun `扩展区汉字不做半字切分`() {
        // 𠮷（U+20BB7）是代理对：宁可不去重，也不能把代理对切成半个字符
        val rare = "\uD842\uDFB7"
        assertEquals("${rare}祥", AssociationTrimmer.trim("字", "${rare}祥"))
    }
}
