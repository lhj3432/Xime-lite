package com.kingzcheung.xime.learning

/**
 * 联想候选与前文的去重：已经把「先」打出去了，再给「先生」等于让用户打一遍「先」。
 *
 * 两级裁剪：
 * 1. 主候选（严格）——前文整段是候选开头时才裁：「先 + 先生 → 生」、
 *    「字符 + 字符串 → 串」、「输入 + 输入法 → 法」。只共享一两个字的候选不动
 *    （「今天 + 天气」保留整词），否则会裁出「今天气」这种读不通的组合。
 * 2. 备用候选（任意重叠）——主候选之后补上「今天 + 天气 → 气」这类裁短形式，
 *    避免真该裁的漏掉；排在主候选之后，同样计入一页的总条数。
 *
 * 完全重叠（候选就是前文）或剩余为空时丢弃。候选把前文包含在中间
 * （「字符」→「特殊字符」）不算重复，按整词保留。
 */
object AssociationTrimmer {

    /**
     * 主候选裁法（严格）：仅当前文整段是候选开头时裁。
     *
     * @return 应当展示/上屏的剩余部分；null 表示这个候选应当丢弃
     */
    fun trim(prev: String, candidate: String): String? {
        if (candidate.isEmpty()) return null
        if (prev.isEmpty()) return candidate
        if (candidate == prev) return null
        // 含代理对（扩展 B 汉字）时不做切分：切半个字符比不去重更糟
        if (hasSurrogate(prev) || hasSurrogate(candidate)) return candidate
        if (candidate.length <= prev.length || !candidate.startsWith(prev)) return candidate
        return candidate.substring(prev.length).ifEmpty { null }
    }

    /**
     * 备用候选裁法（任意重叠）：取前文末尾与候选开头的最长重叠，只留剩余部分。
     *
     * @return 裁出的剩余部分；没有重叠时返回候选本身（调用方据此判断没裁到）
     */
    fun trimAnyOverlap(prev: String, candidate: String): String? {
        if (candidate.isEmpty()) return null
        if (prev.isEmpty()) return candidate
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
     * 批量处理：先按严格规则铺满主候选，再用任意重叠的裁短形式补齐剩余空位。
     *
     * 总条数不超过 [limit]（联想位最多一页，备用候选不额外占位）。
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
        for (candidate in candidates) {
            if (out.size >= limit) break
            val alternate = trimAnyOverlap(prev, candidate) ?: continue
            // 没裁到（原样返回）或已经在前面的，不重复补
            if (alternate == candidate || alternate == prev || alternate in out) continue
            out.add(alternate)
        }
        return out
    }

    private fun hasSurrogate(text: String): Boolean {
        for (ch in text) if (Character.isSurrogate(ch)) return true
        return false
    }
}
