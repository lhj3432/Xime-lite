package com.kingzcheung.xime.learning

/**
 * 自动记词强度档位（设置页可切换，默认均衡）。
 *
 * 三档只影响「记什么、记多重、衰减多快、重排幅度多大」，候选排序的信号构成不变：
 * 词频 × 最近使用 × 上下文搭配 − 词长惩罚。
 */
enum class LearningProfile(val id: String) {
    /** 保守：只记两字以上、且上屏确认过的词，排序门槛也最高。 */
    CONSERVATIVE("conservative"),

    /** 均衡：单字折半记，首次使用即可参与排序（默认）。 */
    BALANCED("balanced"),

    /** 积极：单字足额记，权重更高、衰减更慢，重排幅度更大。 */
    AGGRESSIVE("aggressive");

    /** 参与记词的最短词长：保守只记多字词。 */
    val minTokenLength: Int get() = if (this == CONSERVATIVE) 2 else 1

    /** 单字词的记词权重折减（0 表示不记）。 */
    val singleCharWeight: Float
        get() = when (this) {
            CONSERVATIVE -> 0f
            BALANCED -> 0.5f
            AGGRESSIVE -> 1f
        }

    /** 每次确认上屏的记词增量。 */
    val learnGain: Float
        get() = when (this) {
            CONSERVATIVE -> 1.0f
            BALANCED -> 1.3f
            AGGRESSIVE -> 2.0f
        }

    /** 最近使用信号的半衰期（天）：越久没用的词，靠前力度越小。 */
    val recencyHalfLifeDays: Double
        get() = when (this) {
            CONSERVATIVE -> 21.0
            BALANCED -> 30.0
            AGGRESSIVE -> 60.0
        }

    /** 参与重排的最小累计权重（保守要求用过两次以上）。 */
    val minCountForRanking: Float
        get() = if (this == CONSERVATIVE) 1.9f else 1f

    /** 单次重排允许的最大上移位数（防止个别词跳得太猛）。 */
    val maxPromotion: Int
        get() = when (this) {
            CONSERVATIVE -> 2
            BALANCED -> 3
            AGGRESSIVE -> 4
        }

    /** 下一词联想最大条数。 */
    val associationLimit: Int
        get() = when (this) {
            CONSERVATIVE -> 3
            BALANCED -> 5
            AGGRESSIVE -> 8
        }

    companion object {
        /**
         * 三档全部取值（显式列表）。
         *
         * 刻意不用 `entries`：枚举的 entries/values 属于反射式 API，
         * 经 R8 优化后在不同构建里行为不稳定，这里走纯 Kotlin 常量。
         */
        val all: List<LearningProfile> = listOf(CONSERVATIVE, BALANCED, AGGRESSIVE)

        fun fromId(id: String?): LearningProfile = when (id) {
            CONSERVATIVE.id -> CONSERVATIVE
            AGGRESSIVE.id -> AGGRESSIVE
            else -> BALANCED
        }
    }
}
