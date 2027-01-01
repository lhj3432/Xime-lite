package com.kingzcheung.xime.learning

/**
 * 联想候选与前文的去重：已经把「先」打出去了，再给「先生」等于让用户打一遍「先」。
 *
 * 规则：前文整段是候选的开头时，只留剩余部分——
 * 「先 + 先生 → 生」、「字符 + 字符串 → 串」、「输入 + 输入法 → 法」。
 *
 * 刻意不按「任意重叠」裁：前文「今天」与候选「天气」只共享一个「天」字，
 * 裁成「气」会得到「今天气」；「今天天气」才是正常说法，所以这类候选原样保留。
 * 候选把前文包含在中间时（「字符」→「特殊字符」）也不重复，同样保留。
 */
object AssociationTrimmer {

    /**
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
     * 批量去重：按顺序保留，同名只留第一次出现的，最多 [limit] 条。
     *
     * @param prev 前文（通常是上一词或上文末尾）
     */
    fun apply(prev: String, candidates: List<String>, limit: Int): List<String> {
        if (limit <= 0 || candidates.isEmpty()) return emptyList()
        val out = ArrayList<String>(limit)
        for (candidate in candidates) {
            val trimmed = trim(prev, candidate) ?: continue
            if (trimmed !in out) out.add(trimmed)
            if (out.size >= limit) break
        }
        return out
    }

    private fun hasSurrogate(text: String): Boolean {
        for (ch in text) if (Character.isSurrogate(ch)) return true
        return false
    }
}
