package com.kingzcheung.xime.learning

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 联想候选与已上屏字词的重复去除：屏上已有的字不再重复出现在候选开头。 */
class AssociationTrimmerTest {

    @Test
    fun `前文整段是候选开头时只留剩余部分`() {
        assertEquals("生", AssociationTrimmer.trim("先", "先生"))
        assertEquals("串", AssociationTrimmer.trim("字符", "字符串"))
        assertEquals("法", AssociationTrimmer.trim("输入", "输入法"))
        assertEquals("器", AssociationTrimmer.trim("机器人", "机器人器"))
    }

    @Test
    fun `只共享末尾一个字时也裁掉这个字`() {
        // 屏上是「推送」，联想按末字「送」查出来「送给」：那个「送」已经在屏上了
        assertEquals("给", AssociationTrimmer.trim("推送", "送给"))
        assertEquals("人", AssociationTrimmer.trim("推送", "送人"))
        assertEquals("气", AssociationTrimmer.trim("今天", "天气"))
        assertEquals("天", AssociationTrimmer.trim("今天", "天天"))
        assertEquals("空", AssociationTrimmer.trim("明天", "天空"))
    }

    @Test
    fun `候选把前文包含在中间不算重复`() {
        assertEquals("特殊字符", AssociationTrimmer.trim("字符", "特殊字符"))
        assertEquals("天气", AssociationTrimmer.trim("", "天气"))
        assertEquals("工具", AssociationTrimmer.trim("推送", "工具"))
    }

    @Test
    fun `完全重叠或剩余为空时丢弃`() {
        assertNull(AssociationTrimmer.trim("先", "先"))
        assertNull(AssociationTrimmer.trim("字符", "字符"))
        assertNull(AssociationTrimmer.trim("先", ""))
    }

    @Test
    fun `批量去重保序并受条数限制`() {
        assertEquals(
            listOf("串", "特殊字符"),
            AssociationTrimmer.apply(
                prev = "字符",
                candidates = listOf("字符串", "字符", "特殊字符", "字符串"),
                limit = 5,
            )
        )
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
    fun `推送之后的送字被裁掉且保持顺序`() {
        assertEquals(
            listOf("给", "到", "货", "人"),
            AssociationTrimmer.apply("推送", listOf("送给", "送到", "送货", "送人"), 4)
        )
    }

    @Test
    fun `扩展区汉字不做半字切分`() {
        // 𠮷（U+20BB7）是代理对：宁可不去重，也不能把代理对切成半个字符
        val rare = "\uD842\uDFB7"
        assertEquals("${rare}祥", AssociationTrimmer.trim("字", "${rare}祥"))
    }
}
