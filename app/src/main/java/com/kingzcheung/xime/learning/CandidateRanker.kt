package com.kingzcheung.xime.learning

import kotlin.math.ln
import kotlin.math.min
import kotlin.math.pow

/**
 * 候选实时重排：在 RIME 原始位次基础上，用本地学习信号做「有限幅度」的位次调整。
 *
 * 信号三项（与设置档位无关，档位只调幅度/门槛）：
 * 1. 词频：ln(1+权重)，抵消长词天然低频；
 * 2. 最近使用：半衰期衰减，越近用过的词越靠前，久不用自动回落；
 * 3. 上下文搭配：上一词 → 候选词的条件概率（bigram / prev 总数），自然语言搭配优先；
 *    没有搭配记录但有内置词库的接续证据（今天 → 天气）时给一个弱化版本，让他们也能参与排序。
 * 惩罚项：单字略降（避免单字挤掉多字词）、超长词按字数递减（避免长词霸榜）。
 *
 * 安全边界：只允许向[上]移动，最多 [LearningProfile.maxPromotion] 位，且分差要过阈值，
 * 所以引擎原本的首选不会因为一点点噪声被踢下去，也不会出现候选乱跳。
 */
object CandidateRanker {

    /** 每级位次对应的「引擎先验」权重：越大越保守。 */
    private const val RANK_STEP = 0.85f

    /** 上移所需的最小分差。 */
    private const val PROMOTE_THRESHOLD = 0.28f

    private const val FREQ_WEIGHT = 0.55f
    private const val RECENCY_WEIGHT = 0.38f
    private const val CONTEXT_WEIGHT = 0.85f

    /**
     * 通用词库接续证据的上下文权重（[CONTEXT_WEIGHT] 的约 1/3）。
     *
     * 词库只说明「这个词能接在前词后面」，不如个人搭配说明「这个人常这么接」，
     * 权重压低，只够在小范围内把候选往前挪一点，不会压过引擎首选。
     */
    private const val GENERAL_CONTEXT_WEIGHT = 0.30f
    private const val SINGLE_CHAR_PENALTY = 0.10f
    private const val LONG_WORD_PENALTY_PER_CHAR = 0.09f

    private const val DAY_MS = 24.0 * 60.0 * 60.0 * 1000.0

    /**
     * 单个候选的学习得分（不含引擎位次先验）。
     *
     * @param prev 上一词（空串表示无上下文）
     * @param generalContinues 内置词库是否认为该词接得上前词（弱上下文证据）
     */
    fun score(
        word: String,
        lookup: LearningLookup?,
        prev: String,
        profile: LearningProfile,
        nowMs: Long = System.currentTimeMillis(),
        /** 前词搭配总数；重排时由调用方算一次传进来，避免每个候选都扫一遍整行。 */
        prevTotalHint: Int = -1,
        generalContinues: Boolean = false,
    ): Float {
        if (lookup == null) return 0f
        val stat = lookup.stat(word)
        val count = stat?.count ?: 0f
        val bigramCount = if (prev.isNotEmpty()) lookup.bigram(prev, word) else 0
        val continues = generalContinues && prev.isNotEmpty()
        // 既没记过词、没搭配证据、也接不上前词：不参与重排
        if (count <= 0f && bigramCount <= 0 && !continues) return 0f
        // 保守档要求「确认过不止一次」才允许重排
        if (count < profile.minCountForRanking && bigramCount <= 0 && !continues) return 0f

        val freq = ln(1.0 + count.toDouble()).toFloat()
        val recency = if (stat != null && stat.lastUsedMs > 0L) {
            val ageDays = ((nowMs - stat.lastUsedMs).coerceAtLeast(0L)) / DAY_MS
            (0.5.pow(ageDays / profile.recencyHalfLifeDays)).toFloat()
        } else {
            0f
        }
        val total = when {
            prev.isEmpty() -> 0
            prevTotalHint >= 0 -> prevTotalHint
            else -> lookup.prevTotal(prev)
        }
        val context = if (bigramCount > 0 && total > 0) {
            // 条件概率的对数压缩，bounded 到 [0, 1]
            val ratio = bigramCount.toDouble() / total.toDouble()
            min(1.0, ln(1.0 + ratio * total) / ln(1.0 + total + 1.0)).toFloat()
        } else {
            0f
        }
        // 没有个人搭配、只有词库接续时给固定小分：够过阈值，又压不过个人搭配
        val generalBoost = if (continues && bigramCount <= 0) GENERAL_CONTEXT_WEIGHT else 0f

        val lengthPenalty = if (word.length > 2) {
            LONG_WORD_PENALTY_PER_CHAR * (word.length - 2)
        } else {
            0f
        }
        val singlePenalty = if (word.length == 1) SINGLE_CHAR_PENALTY else 0f

        return FREQ_WEIGHT * freq + RECENCY_WEIGHT * recency +
            CONTEXT_WEIGHT * context + generalBoost - lengthPenalty - singlePenalty
    }

    /**
     * 计算重排后的显示顺序（返回原始下标序列，调用方据此重排文本与注释）。
     *
     * 不做整表排序：从前往后逐位比较，只在「后面 [maxPromotion] 位内」找明显更优的候选
     * 上提，因此引擎的首选位置与候选整体语义顺序基本保持稳定。
     *
     * @param pinFirst 固定首选位（九键用）：九键的空格键与「首选上屏」直接取引擎第 0 个
     *   候选，一旦把别的词挪到第 0 位就会出现「显示第一、上屏第二」，所以九键只允许
     *   学习信号在 1..N 位内调整，首选位始终是引擎首选。
     */
    fun rankOrder(
        candidates: List<String>,
        lookup: LearningLookup?,
        profile: LearningProfile,
        prev: String = lookup?.lastToken ?: "",
        nowMs: Long = System.currentTimeMillis(),
        pinFirst: Boolean = false,
        /** 内置词库接续判定；不传则只用学习库（老行为）。 */
        continues: (String) -> Boolean = { false },
    ): List<Int> {
        val size = candidates.size
        if (size < 2 || lookup == null) return candidates.indices.toList()

        val order = ArrayList<Int>(size)
        for (i in 0 until size) order.add(i)
        // 前词搭配总数与候选无关：整轮只求一次（一次等于扫一整行 + 加锁）
        val prevTotal = if (prev.isEmpty()) 0 else lookup.prevTotal(prev)
        val scores = FloatArray(size) {
            val word = candidates[it]
            score(word, lookup, prev, profile, nowMs, prevTotal, continues(word))
        }

        for (i in (if (pinFirst) 1 else 0) until size - 1) {
            val limit = min(i + profile.maxPromotion, size - 1)
            var best = -1
            var bestScore = scores[i] + PROMOTE_THRESHOLD
            for (j in i + 1..limit) {
                if (scores[j] >= bestScore) {
                    best = j
                    bestScore = scores[j]
                }
            }
            if (best > i) {
                val movedIdx = order.removeAt(best)
                order.add(i, movedIdx)
                val movedScore = scores[best]
                for (k in best downTo i + 1) scores[k] = scores[k - 1]
                scores[i] = movedScore
            }
        }
        return order
    }
}
