package com.kingzcheung.xime.learning

/**
 * 联想候选与已上屏字词的重复去除：屏上已经有「送」，再给「送给」等于让用户看着两个
 * 「送」（推送 + 送给），选下去就变成「推送送给」。
 *
 * 规则只有一条——**取前文末尾与候选开头的最长重叠，只留剩余部分**：
 * 「先 + 先生 → 生」、「字符 + 字符串 → 串」、「输入 + 输入法 → 法」、
 * 「推送 + 送给 → 给」、「今天 + 天气 → 气」。
 *
 * 候选把前文包含在中间（「字符」→「特殊字符」）不算重复，原样保留；
 * 完全重叠（候选就是前文）或剩余为空时丢弃。
 *
 * 联想键只到末字时也照样裁：「推送」在词库里没有「推送X」的接续，联想实际是按末字
 * 「送」查出来的，「送给」的这个「送」正是屏上已有的那个字，必须裁掉。
 */
object AssociationTrimmer {

    /**
     * 裁剪前文末尾与候选开头的重叠。
     *
     * @return 应当展示/上屏的剩余部分；null 表示这个候选应当丢弃
     */
    fun trim(prev: String, candidate: String): String? {
        if (candidate.isEmpty()) return null
        if (prev.isEmpty()) return candidate
        // 含代理对（扩展 B 汉字）时不做切分：切半个字符比不去重更糟
        if (hasSurrogate(prev) || hasSurrogate(candidate)) return candidate
        val maxOverlap = minOf(prev.length, candidate.length)
        var overlap = 0
        for (length in maxOverlap downTo 1) {
            if (prev.regionMatches(prev.length - length, candidate, 0, length)) {
                overlap = length
                break
            }
        }
        if (overlap == 0) return candidate
        return candidate.substring(overlap).ifEmpty { null }
    }

    /**
     * 批量处理：逐条裁剪、去重保序，总数不超过 [limit]（联想位最多一页）。
     *
     * @param prev 前文（通常是上一词或上文末尾）
     */
    fun apply(prev: String, candidates: List<String>, limit: Int): List<String> {
        if (limit <= 0 || candidates.isEmpty()) return emptyList()
        val out = ArrayList<String>(limit)
        for (candidate in candidates) {
            val trimmed = trim(prev, candidate) ?: continue
            if (trimmed !in out) out.add(trimmed)
            if (out.size >= limit) return out
        }
        return out
    }

    private fun hasSurrogate(text: String): Boolean {
        for (ch in text) if (Character.isSurrogate(ch)) return true
        return false
    }
}
