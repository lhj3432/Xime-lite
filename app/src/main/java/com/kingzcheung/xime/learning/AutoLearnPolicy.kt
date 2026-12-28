package com.kingzcheung.xime.learning

import kotlin.math.abs

/**
 * 自动记词准入判定：决定「这一次上屏的文本该不该写进用户词典」。
 *
 * 之前九键只在 full commit 后无条件 `t9Memorize`，凡是拼在一起的东西都会被记：
 * 数字、符号、中英混排、把两段 partial 拼歪的长串、以及同一次选词里被重复提交的
 * 同一段文本（partial + full 双提交会把词权重直接翻倍）。
 *
 * 现在统一在这里过一遍：只有「纯汉字、长度合理、拼音音节数与字数对得上、
 * 且不是刚记过的同一串」才允许入账。判定是纯函数式（时间由调用方传入），可单测。
 */
object AutoLearnPolicy {

    /** 单个词条最长字数：超过这个长度基本是误把整句拼成了一条。 */
    const val MAX_ENTRY_LENGTH = 12

    /** 同一串（文本+拼音）在这段时间内重复出现，视为同一次选词的重复提交。 */
    private const val DEDUPE_WINDOW_MS = 800L

    /**
     * 音节数与字数必须严格一致。
     *
     * rime 词条里一个汉字对一个音节，本文本与拼音同源（九键 partial 拼出来的拼音也
     * 是一段一段追加的），所以只要数不齐，就说明这次上屏的文本和编码已经错位
     * （典型是两段 partial 被拼成了一条长词），记进去只会污染用户词典与调频。
     */
    private const val MAX_SYLLABLE_GAP = 0

    private val lock = Any()
    private var lastText = ""
    private var lastPinyin = ""
    private var lastAtMs = 0L

    /**
     * 文本是否全部为汉字（含扩展区），且字数在 1..[MAX_ENTRY_LENGTH]。
     *
     * 字数按码点算：扩展 B 及以后的字是代理对，用 `length`（UTF-16 单元）
     * 会把一个字算成两个字，音节数校验直接判错。
     */
    fun isLearnableText(text: String): Boolean {
        if (text.isEmpty()) return false
        if (text.codePointCount(0, text.length) > MAX_ENTRY_LENGTH) return false
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (!ChineseTokenizer.isCjkCodePoint(cp)) return false
            i += Character.charCount(cp)
        }
        return true
    }

    /** 拼音串的音节数：按空格、撇号、连字符切分。 */
    fun syllableCount(pinyin: String): Int =
        pinyin.split(' ', '\'', '’', '-')
            .count { it.isNotBlank() }

    /**
     * 是否允许写入用户词典（调频）。
     *
     * @param text 实际上屏文本
     * @param pinyin 与上屏文本同源的拼音串（音节以空格/撇号分隔）
     * @param nowMs 当前时间（毫秒），测试可注入
     */
    fun shouldMemorize(
        text: String,
        pinyin: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (!isLearnableText(text)) return false
        if (pinyin.isBlank()) return false
        val syllables = syllableCount(pinyin)
        if (syllables <= 0) return false
        if (abs(syllables - text.codePointCount(0, text.length)) > MAX_SYLLABLE_GAP) return false

        synchronized(lock) {
            if (text == lastText && pinyin == lastPinyin && nowMs - lastAtMs < DEDUPE_WINDOW_MS) {
                return false
            }
            lastText = text
            lastPinyin = pinyin
            lastAtMs = nowMs
        }
        return true
    }

    /** 清空去重窗口（单测用；正常运行无需调用）。 */
    internal fun resetDedupeWindow() {
        synchronized(lock) {
            lastText = ""
            lastPinyin = ""
            lastAtMs = 0L
        }
    }
}
