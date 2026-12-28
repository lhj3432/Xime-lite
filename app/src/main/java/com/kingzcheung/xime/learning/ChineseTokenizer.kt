package com.kingzcheung.xime.learning

/**
 * 中文分词（无词典依赖的贪心切分）。
 *
 * 只服务「自动记词 / 下一词联想」：拿不到 rime 词表，用「已学过的词」当词典做最长匹配，
 * 匹配不到时按两字步进（比逐字更接近真实词语边界，又不至于把整句当成一个词）。
 *
 * 非汉字（英文、数字、标点、空白）不参与记词，遇到即断开。
 */
object ChineseTokenizer {

    /** 最长词长上限，覆盖绝大多数汉语复合词。 */
    const val MAX_WORD_LEN: Int = 4

    fun isCjk(c: Char): Boolean = isCjkCodePoint(c.code)

    /**
     * 码点级汉字判定。
     *
     * 必须用码点：扩展 B 及以后（U+20000 起）在 Java 字符串里是代理对，
     * 逐 `Char` 判 `0x20000..0x2FA1F` 永远不成立（Char 上限 0xFFFF），
     * 生僻字会被当成"非汉字"整段丢弃。
     */
    fun isCjkCodePoint(codePoint: Int): Boolean = when (codePoint) {
        in 0x4E00..0x9FFF, // 基本汉字
        in 0x3400..0x4DBF, // 扩展 A
        in 0xF900..0xFAFF, // 兼容汉字
        in 0x20000..0x2FA1F, // 扩展 B 及以后（代理对，需按码点判）
        -> true

        else -> false
    }

    /**
     * 把文本切成中文词序列；非汉字片段被丢弃。
     *
     * @param isKnown 已学词判定（命中即按该词长匹配）
     */
    fun segment(
        text: String,
        isKnown: (String) -> Boolean = { false },
        maxWordLen: Int = MAX_WORD_LEN,
    ): List<String> {
        if (text.isEmpty()) return emptyList()
        val tokens = ArrayList<String>(text.length / 2 + 1)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (!isCjkCodePoint(cp)) {
                i += Character.charCount(cp)
                continue
            }
            var j = i
            while (j < text.length) {
                val next = text.codePointAt(j)
                if (!isCjkCodePoint(next)) break
                j += Character.charCount(next)
            }
            appendRun(text.substring(i, j), isKnown, maxWordLen, tokens)
            i = j
        }
        return tokens
    }

    /**
     * 取文本末尾的中文词（末尾不是汉字时返回 null）。
     *
     * 联想上下文用：句尾是标点/空格/英文时不做下一词联想。
     */
    fun trailingToken(
        text: String,
        isKnown: (String) -> Boolean = { false },
        maxWordLen: Int = MAX_WORD_LEN,
    ): String? {
        if (text.isEmpty()) return null
        var end = text.length
        // 允许末尾紧跟的空白，但标点/英文即视为句尾结束
        while (end > 0 && text[end - 1].isWhitespace()) end--
        if (end == 0) return null
        if (!isCjkCodePoint(text.codePointBefore(end))) return null
        var start = end
        while (start > 0) {
            val prev = text.codePointBefore(start)
            if (!isCjkCodePoint(prev)) break
            start -= Character.charCount(prev)
        }
        val run = text.substring(start, end)
        return segment(run, isKnown, maxWordLen).lastOrNull()
    }

    private fun appendRun(
        run: String,
        isKnown: (String) -> Boolean,
        maxWordLen: Int,
        out: MutableList<String>,
    ) {
        var p = 0
        while (p < run.length) {
            val remain = run.length - p
            var matched = 0
            val maxLen = minOf(maxWordLen, remain)
            if (maxLen >= 2) {
                for (len in maxLen downTo 2) {
                    if (isKnown(run.substring(p, p + len))) {
                        matched = len
                        break
                    }
                }
            }
            if (matched == 0) {
                // 当前位置没有已学词：若「下一个字」起能匹配到已学词，就只切一个字，
                // 让后面的已知词完整成词（"去"+"公园"），比一律两字切更贴近词语边界。
                val nextKnown = remain >= 3 && hasKnownAt(run, p + 1, isKnown, maxWordLen)
                matched = when {
                    nextKnown -> 1
                    remain >= 2 -> 2
                    else -> 1
                }
            }
            out.add(run.substring(p, p + matched))
            p += matched
        }
    }

    /** 从 [start] 起是否存在已学词（长度 2..maxWordLen）。 */
    private fun hasKnownAt(
        run: String,
        start: Int,
        isKnown: (String) -> Boolean,
        maxWordLen: Int,
    ): Boolean {
        val maxLen = minOf(maxWordLen, run.length - start)
        for (len in maxLen downTo 2) {
            if (isKnown(run.substring(start, start + len))) return true
        }
        return false
    }
}
