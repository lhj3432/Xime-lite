package com.kingzcheung.xime.service

import android.content.Context
import android.util.Log
import com.kingzcheung.xime.association.AssociationService
import com.kingzcheung.xime.util.FileLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 联想与上下文管理。
 *
 * 精简版只保留两部分：
 * 1. 已上屏文本缓冲（[lastCommittedText]）——「重复上次输入」与联想上下文都要用；
 * 2. 英文前缀联想（本地 trie）。
 *
 * 中文下一词联想曾依赖 MNN 模型与独立推理进程，精简版没有模型来源、也没有开关
 * 入口，候选从未出现过，现已整体移除；[getPrediction] 保留为空实现，让候选栏
 * 的调用点无需改动（行为与之前一致：始终清空联想位）。
 */
class PredictionManager(
    private val context: Context,
    private val serviceScope: CoroutineScope,
    private val onPredictionResult: (List<String>) -> Unit,
) {
    companion object {
        private const val TAG = "PredictionManager"
        private const val MAX_CONTEXT_LENGTH = 96
        const val MAX_ASSOCIATION_COUNT = 20
    }

    private var _lastCommittedText = ""
    val lastCommittedText: String get() = _lastCommittedText

    fun appendCommittedText(text: String) {
        _lastCommittedText = (_lastCommittedText + text).takeLast(MAX_CONTEXT_LENGTH)
    }

    fun clearCommittedText() {
        _lastCommittedText = ""
    }

    fun deleteLastChar() {
        if (_lastCommittedText.isNotEmpty()) {
            _lastCommittedText = _lastCommittedText.dropLast(1)
        }
    }

    /**
     * 中文联想已移除，异步预测不存在「在途结果」，这两个抑制接口保留为空实现，
     * 免得为了它们改动键盘的按键热路径（行为等价）。
     */
    @Suppress("UNUSED_PARAMETER")
    fun invalidatePendingPredictions() = Unit

    fun suppressNextPredictionOnce() = Unit

    fun initialize() {
        serviceScope.launch(Dispatchers.IO) {
            try {
                val ok = AssociationService.initialize(context)
                if (ok) FileLogger.i(TAG, "Trie association initialized")
                else FileLogger.w(TAG, "Trie association initialization failed")
            } catch (e: Exception) {
                FileLogger.e(TAG, "Failed to initialize association service: ${e.message}")
            }
        }
    }

    /** 中文下一词联想已移除：固定回空，占位以保持候选栏调用点不变。 */
    fun getPrediction(contextText: String) {
        onPredictionResult(emptyList())
    }

    suspend fun getEnglishAssociations(text: String, limit: Int = MAX_ASSOCIATION_COUNT): List<String> =
        try {
            AssociationService.getEnglishAssociations(text, limit)
        } catch (e: Exception) {
            Log.e(TAG, "English association failed", e)
            emptyList()
        }
}