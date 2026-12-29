package com.kingzcheung.xime.learning

/** 单个词的本地学习统计。 */
data class WordStat(
    /** 累计权重（不是整数：单字折半、档位加成都在这里体现）。 */
    val count: Float,
    /** 最近一次上屏时间（毫秒）。 */
    val lastUsedMs: Long,
)

/**
 * 候选重排/联想只读视图。实现方需保证并发安全（读可能发生在按键线程与 IO 线程）。
 */
interface LearningLookup {
    fun stat(word: String): WordStat?

    /** 二元组计数：prev 之后出现 next 的次数。 */
    fun bigram(prev: String, next: String): Int

    /** prev 作为前词的总次数（上下文搭配的归一化分母）。 */
    fun prevTotal(prev: String): Int

    /**
     * 学习数据版本号：任何增删改都会变。
     *
     * 候选重排用它做缓存失效判定（同一编码重复渲染不必重新打分）。默认 0 表示
     * 实现方不提供版本（缓存将始终命中），因此真正带缓存的调用方必须拿得到非 0 值。
     */
    val statVersion: Long get() = 0L

    /** 是否已在词表里（分词做最长匹配用）。默认按 [stat] 判定，实现方可覆盖为 O(1)。 */
    fun isKnownWord(word: String): Boolean = stat(word) != null

    /** 最近一次上屏的中文词（空串表示无上下文）。 */
    val lastToken: String
}
