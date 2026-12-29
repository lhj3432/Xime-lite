package com.kingzcheung.xime.viewmodel

import com.kingzcheung.xime.R

import com.kingzcheung.xime.i18n.tr

import android.app.Application
import android.text.format.Formatter
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.kingzcheung.xime.settings.StorageStats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 存储空间页状态：类目统计（后台扫描）、清理进行中标记与结果消息。
 * 统计结果为 null 表示首次扫描尚未完成（UI 显示加载态）。
 */
class StorageSpaceViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        /** [cleaningId] 的哨兵值：表示正在执行一键清理（不会与任何类目 id 冲突）。 */
        const val CLEAR_ALL_ID = "__all__"
    }

    private val _categories = MutableStateFlow<List<StorageStats.Category>?>(null)
    val categories: StateFlow<List<StorageStats.Category>?> = _categories.asStateFlow()

    /** 正在清理的类目 id；null 表示空闲 */
    private val _cleaningId = MutableStateFlow<String?>(null)
    val cleaningId: StateFlow<String?> = _cleaningId.asStateFlow()

    /** 清理结果消息（UI 消费后调 [consumeMessage] 置空） */
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    init {
        refresh()
    }

    private var refreshJob: Job? = null

    /**
     * 重新统计。
     *
     * 前一次扫描未完成时先取消：ON_RESUME 与清理后的刷新可能前后脚触发，
     * 两次并发扫描各自耗时不同，先发的结果可能后到，把新数字盖成旧数字。
     */
    fun refresh() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            _categories.value = withContext(Dispatchers.IO) {
                StorageStats.collectCategories(getApplication())
            }
        }
    }

    fun clear(categoryId: String, title: String) {
        if (_cleaningId.value != null) return
        viewModelScope.launch {
            _cleaningId.value = categoryId
            val ok = withContext(Dispatchers.IO) {
                try {
                    StorageStats.clearCategory(getApplication(), categoryId)
                } catch (e: Exception) {
                    null
                }
            }
            _cleaningId.value = null
            _message.value = when (ok) {
                true -> tr(R.string.s_yiqingli, title)
                false -> tr(R.string.s_qinglishibai_qingzhongshi, title)
                null -> tr(R.string.s_qinglichucuo, title)
            }
            refresh()
        }
    }

    /**
     * 一键清理：把当前所有 clearable 且有内容的类目依次清一遍，再重新统计。
     *
     * 逐个调用 [StorageStats.clearCategory]，单个失败不影响后续（okCount 只记成功项）；
     * 释放量用清理前后「可清理合计」的差值，避免把不可清理项的变化也算进去。
     */
    fun clearAll() {
        if (_cleaningId.value != null) return
        val snapshot = _categories.value ?: return
        // 只清「参与一键清理」的类目：学习记录可单项清，但不该被顺手带走
        val targets = snapshot.filter { it.clearAllEligible && it.sizeBytes > 0 }
        if (targets.isEmpty()) {
            _message.value = tr(R.string.s_zanwukeqinglineirong)
            return
        }
        viewModelScope.launch {
            _cleaningId.value = CLEAR_ALL_ID
            val app = getApplication<Application>()
            val result = withContext(Dispatchers.IO) {
                // 进页面的扫描可能已经过去几分钟（期间用户在别处导入了词库等），
                // 释放量要以「清理前这一刻」为基准，否则差值会偏大
                val before = StorageStats.clearableSize(StorageStats.collectCategories(app))
                var ok = 0
                targets.forEach { category ->
                    runCatching { StorageStats.clearCategory(app, category.id) }
                        .getOrDefault(false)
                        .let { if (it) ok++ }
                }
                Triple(ok, before, StorageStats.collectCategories(app))
            }
            val (okCount, before, after) = result
            _categories.value = after
            _cleaningId.value = null
            val released = (before - StorageStats.clearableSize(after)).coerceAtLeast(0L)
            _message.value = tr(
                R.string.s_yijianqingli_wancheng,
                okCount,
                Formatter.formatFileSize(app, released),
            )
        }
    }

    fun consumeMessage() {
        _message.value = null
    }
}
