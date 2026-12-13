package com.kingzcheung.xime.i18n

import com.kingzcheung.xime.R
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 兜底表与 strings.xml 的一致性校验。
 *
 * UiTextFallback 是 values/strings.xml 的纯 JVM 副本（无 Context 的单测与 Compose Preview 用），
 * 两份各写一遍最容易出现「界面加了字、兜底忘了加」的漂移：这里用反射把 R.string 全量枚举出来对比。
 */
class UiTextFallbackParityTest {

    private fun allStringIds(): Set<Int> =
        R.string::class.java.fields.map { it.getInt(null) }.toSet()

    @Test
    fun `兜底表覆盖全部字符串资源`() {
        val ids = allStringIds()
        val missing = ids - UiTextFallback.keySet()
        assertEquals(
            "以下字符串在 strings.xml 中存在但 UiTextFallback 缺失，请在兜底表中补齐",
            emptySet<Int>(),
            missing,
        )
    }

    @Test
    fun `兜底表没有多余条目`() {
        val ids = allStringIds()
        val extra = UiTextFallback.keySet() - ids
        assertEquals("兜底表中存在 strings.xml 已删除的条目", emptySet<Int>(), extra)
    }

    @Test
    fun `兜底文本非空`() {
        val blank = allStringIds().filter { UiTextFallback.get(it).isNullOrBlank() }
        assertEquals("以下字符串在兜底表中为空", emptyList<Int>(), blank)
    }
}