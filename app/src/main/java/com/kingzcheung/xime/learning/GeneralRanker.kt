package com.kingzcheung.xime.learning

import kotlin.math.ln
import kotlin.math.min

/**
 * 通用联想词的排序：词库位次给基准分，个人词频给加成。
 *
 * 只用词库顺序时，联想永远按通用频率走——「天天」会一直压在自己常用的「天气」前面；
 * 加上个人词频后，打过的词会往前挪，顺序逐渐贴近本人的说话方式，同时仍保留词库兜底。
 */
object GeneralRanker {

    /**
     * 个人词频的权重。
     *
     * 词库基准分是 1/(1+位次)，首位 1.0、第十位 0.09；这里 0.8 表示
     * 「这个词自己用过 3 次以上」就足以和词库首位掰手腕。
     */
    const val PERSONAL_WEIGHT = 0.8f

    /** 个人词频达到该次数即接近满分（对数压缩渐近）。 */
    private const val PERSONAL_SATURATION = 4.0

    /**
     * @param pool 候选池（按词库顺序）
     * @param need 需要的条数
     * @param personalCount 个人用过的次数（0 表示没记过）
     */
    fun rank(pool: List<String>, need: Int, personalCount: (String) -> Float): List<String> {
        if (need <= 0 || pool.isEmpty()) return emptyList()
        if (pool.size <= need) return pool
        val scored = pool.mapIndexed { index, word ->
            val dictScore = 1.0 / (1.0 + index)
            val personal = personalCount(word).coerceAtLeast(0f)
            val personalScore = min(1.0, ln(1.0 + personal.toDouble()) / ln(PERSONAL_SATURATION))
            word to (dictScore + PERSONAL_WEIGHT * personalScore)
        }
        // sortedByDescending 是稳定排序：同分时保留词库原来的先后
        return scored.sortedByDescending { it.second }.take(need).map { it.first }
    }
}
