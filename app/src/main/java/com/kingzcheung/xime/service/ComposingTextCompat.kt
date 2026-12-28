package com.kingzcheung.xime.service

import android.os.Build
import android.view.inputmethod.InputConnection

/**
 * 组字文本写入的兼容封装（Android 17 的 CJKV 无障碍能力）。
 *
 * 从 Android 17（API 37）开始，输入法可以给 `setComposingText` 附带 [android.view.inputmethod.TextAttribute]，
 * 告诉宿主 / 读屏服务"这次写进组字区的文本里是否已经包含选中的转换候选"，
 * TalkBack 据此区分「还在打拼音」与「候选已定」，播报不会把候选串成噪音。
 *
 * 低于 37 的机型、或当前只写到拼音/数字编码时，退回普通 `setComposingText`，行为与旧版完全一致。
 */
internal object ComposingTextCompat {

    /** Android 17 的 API 级别；用数值而不是 VERSION_CODES 常量，避免依赖最新 SDK 常量名。 */
    private const val API_LEVEL_37 = 37

    /**
     * 写入组字文本。
     *
     * @param suggestionSelected 组字区里是否为"已选中的转换候选"。拼音/九键数字编码阶段传 false，
     *   只有把候选词本身作为组字内容回写时才传 true。
     */
    fun setComposingText(
        ic: InputConnection,
        text: CharSequence,
        newCursorPosition: Int,
        suggestionSelected: Boolean,
    ) {
        if (suggestionSelected && Build.VERSION.SDK_INT >= API_LEVEL_37) {
            val ok = runCatching {
                val attribute = android.view.inputmethod.TextAttribute.Builder()
                    .setTextSuggestionSelected(true)
                    .build()
                ic.setComposingText(text, newCursorPosition, attribute)
            }.isSuccess
            if (ok) return
            // 宿主自实现的 InputConnection 可能不认这个重载，退回普通写入而不是丢字。
        }
        ic.setComposingText(text, newCursorPosition)
    }

    /**
     * 判断一段组字文本是否已经是"选中的候选"而不是编码。
     *
     * 全键的拼音串、九键的数字串都只含 ASCII 字母/数字，语义上是编码；含汉字的才算候选定案。
     *
     * 现状说明：当前全键/九键的组字区始终是编码（字母/数字），因此这里的判定恒为 false，
     * [setComposingText] 实际走的仍是两参数版本；保留封装是为了将来「候选直接写进组字区」
     * （如九键整词预览态）时能一处生效，而不是靠调用点各自判断。
     */
    fun looksLikeSelectedCandidate(text: CharSequence): Boolean {
        if (text.isEmpty()) return false
        return text.any { it.code > 0x7F }
    }
}
