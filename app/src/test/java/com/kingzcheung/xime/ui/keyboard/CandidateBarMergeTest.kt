package com.kingzcheung.xime.ui.keyboard

import com.kingzcheung.xime.rime.RimeCandidate
import com.kingzcheung.xime.service.ExpandedCandidatePager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 候选栏 / 展开页合并为一条列表后的纯逻辑单测：
 * 联想词与候选共用一套落位与分行口径，联想词塞不下时由展开按钮兜底。
 */
class CandidateBarMergeTest {

    /** 固定 10px/字宽 + 每项 8px 内距，便于精确算宽度 */
    private val measure: (String) -> Float = { text -> text.length * 10f }

    private fun fit(
        associations: List<String>,
        hasCandidates: Boolean,
        candidateWidthPx: Float,
        rowWidthPx: Float,
        moreSlotPx: Float = 0f,
    ) = fitAssociation(
        associations = associations,
        hasCandidates = hasCandidates,
        measureText = measure,
        candidateWidthPx = candidateWidthPx,
        rowWidthPx = rowWidthPx,
        itemPaddingPx = 8f,
        spacingPx = 4f,
        dividerPx = 9f,
        moreSlotPx = moreSlotPx,
    )

    @Test
    fun `联想词全部塞得下时不标记截断`() {
        // 可用 = 200 − 0 − 9 = 191；首条 20+8=28，次条 20+8+4=32 → 共 60
        val result = fit(listOf("天气", "预报"), hasCandidates = false, 0f, 200f)
        assertEquals(listOf("天气", "预报"), result.shown)
        assertFalse(result.truncated)
    }

    @Test
    fun `塞不下的联想词标记为截断由展开按钮兜底`() {
        // 行宽 50：首条 20+8=28 放得下，次条要 28+20+8+4=60 → 超出 → 截断
        val result = fit(listOf("天气", "预报", "空气"), hasCandidates = false, 0f, 50f)
        assertEquals(listOf("天气"), result.shown)
        assertTrue(result.truncated)
    }

    @Test
    fun `有候选时先扣掉候选宽度与分隔线`() {
        // 行宽 120，候选占 80 → 可用 120−80−9=31：首条 28 放得下，第二条放不下
        val result = fit(listOf("先生", "生活"), hasCandidates = true, 80f, 120f)
        assertEquals(listOf("先生"), result.shown)
        assertTrue(result.truncated)
    }

    @Test
    fun `候选占满整行时联想词全部截断`() {
        val result = fit(listOf("先生"), hasCandidates = true, 200f, 120f)
        assertEquals(emptyList<String>(), result.shown)
        assertTrue(result.truncated)
    }

    @Test
    fun `没有联想词时不产生截断`() {
        val result = fit(emptyList(), hasCandidates = true, 80f, 120f)
        assertEquals(emptyList<String>(), result.shown)
        assertFalse(result.truncated)
    }

    @Test
    fun `纯联想态不扣分隔线宽度`() {
        // 单条"法"= 10+8 = 18；行宽 20 → 放得下。若误按有候选口径扣掉 9px 分隔线
        // （可用只剩 11）就会判成截断——纯联想态没有分界线，不该占宽度
        val result = fit(listOf("法"), hasCandidates = false, 0f, 20f)
        assertEquals(listOf("法"), result.shown)
        assertFalse(result.truncated)
    }

    @Test
    fun `纯联想态超出宽度时截断并亮起展开箭头`() {
        val words = (1..6).map { "联想$it" } // 每条 3 字 → 30+8 = 38
        val result = fit(words, hasCandidates = false, 0f, 100f)
        assertEquals(2, result.shown.size)
        assertTrue(result.truncated)
    }

    @Test
    fun `塞得下时不占用展开箭头槽位`() {
        // 单条"法"= 10+8 = 18；整行 18 → 放得下，箭头槽位 46 不该被扣掉，右侧不留空位
        val result = fit(listOf("法"), hasCandidates = false, 0f, 18f, moreSlotPx = 46f)
        assertEquals(listOf("法"), result.shown)
        assertFalse(result.truncated)
    }

    @Test
    fun `塞不下时才扣掉箭头槽位重算`() {
        // 整行 55：两条 28+32=60 塞不下 → 扣槽位 20 后剩 35 → 只放得下首条
        val result = fit(
            listOf("天气", "预报"), hasCandidates = false, 0f, 55f, moreSlotPx = 20f
        )
        assertEquals(listOf("天气"), result.shown)
        assertTrue(result.truncated)
    }

    // ── 展开页：纯联想态跳过栏内已显示的词 ──

    @Test
    fun `纯联想态展开页从栏内已显示的条数之后开始`() {
        assertEquals(
            3,
            ExpandedCandidatePager.associationSkip(
                singleAssociationMode = true, shownInBar = 3, total = 10
            )
        )
    }

    @Test
    fun `非纯联想态或边界情况不跳过`() {
        // 打字态（候选 + 联想）不跳过，联想区与候选同流展示
        assertEquals(
            0,
            ExpandedCandidatePager.associationSkip(
                singleAssociationMode = false, shownInBar = 3, total = 10
            )
        )
        // 栏内一条都没显示：全量展示
        assertEquals(
            0,
            ExpandedCandidatePager.associationSkip(
                singleAssociationMode = true, shownInBar = 0, total = 10
            )
        )
        // 栏内已全部显示：不跳过，避免展开页空白
        assertEquals(
            0,
            ExpandedCandidatePager.associationSkip(
                singleAssociationMode = true, shownInBar = 10, total = 10
            )
        )
    }

    // ── 展开页：候选与联想词同一条流 ──

    @Test
    fun `联想词按条目类型区分点选去向`() {
        val candidate = CandidateBarEntry(text = "输入", candidateIndex = 0)
        val association = CandidateBarEntry(text = "法", associationIndex = 0)
        assertFalse(candidate.isAssociation)
        assertTrue(association.isAssociation)
        assertEquals(0, candidate.candidateIndex)
        assertEquals(0, association.associationIndex)
    }

    @Test
    fun `展开页分词与联想词一次分行而不是各占一段`() {
        // 候选"输入"= 1.2+2 = 3.2；联想词"法"= 1.2+1 = 2.2
        val units = listOf(
            ExpandedCandidatePager.estimateItemUnits(RimeCandidate(text = "输入", comment = "")),
            ExpandedCandidatePager.estimateItemUnits(RimeCandidate(text = "输入法", comment = "")),
            ExpandedCandidatePager.estimateTextUnits("法"),
        )
        assertEquals(3.2f, units[0], 0.001f)
        assertEquals(2.2f, units[2], 0.001f)
        // 容量 6.5：3.2+4.2 放不下 → 第二行起，联想词"法"与"输入法"挤同一行
        val rows = ExpandedCandidatePager.flowRowsByUnits(units, 6.5f)
        assertEquals(listOf(listOf(0), listOf(1, 2)), rows)
    }

    @Test
    fun `候选为空时展开页只有联想词的行`() {
        // 每条 3.2 单位：容量 5 时两条挤不进一行 → 各占一行
        val units = listOf(
            ExpandedCandidatePager.estimateTextUnits("天气"),
            ExpandedCandidatePager.estimateTextUnits("预报"),
        )
        assertEquals(listOf(listOf(0), listOf(1)), ExpandedCandidatePager.flowRowsByUnits(units, 5f))
        // 容量 8 时同处一行，联想词不会被拆到另一段
        assertEquals(listOf(listOf(0, 1)), ExpandedCandidatePager.flowRowsByUnits(units, 8f))
    }

    @Test
    fun `flowRows 仍返回候选的全局索引`() {
        val all = listOf(RimeCandidate(text = "你", comment = ""), RimeCandidate(text = "你好", comment = ""))
        val rows = ExpandedCandidatePager.flowRows(listOf(0, 1), all, 100f)
        assertEquals(listOf(listOf(0, 1)), rows)
    }
}
