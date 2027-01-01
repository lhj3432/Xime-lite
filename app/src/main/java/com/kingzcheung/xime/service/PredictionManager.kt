package com.kingzcheung.xime.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.util.Log
import com.kingzcheung.xime.association.AssociationService
import com.kingzcheung.xime.learning.AssociationTrimmer
import com.kingzcheung.xime.learning.ChineseTokenizer
import com.kingzcheung.xime.learning.GeneralLexicon
import com.kingzcheung.xime.learning.GeneralRanker
import com.kingzcheung.xime.learning.LearningLookup
import com.kingzcheung.xime.learning.LearningProfile
import com.kingzcheung.xime.learning.WordLearningStore
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.settings.UserDictProtection
import com.kingzcheung.xime.util.FileLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 联想与上下文管理。
 *
 * 三部分：
 * 1. 已上屏文本缓冲（[lastCommittedText]）——「重复上次输入」与联想上下文都要用；
 * 2. 英文前缀联想（本地 trie）；
 * 3. 中文下一词联想（本地学习库，见 [WordLearningStore]）：吃上屏文本的「词→词」搭配
 *    统计，纯本地、越用越准，不依赖模型。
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

        /** 重复上屏去重窗口：一次选词内的 partial/full 双提交都落在几百毫秒内。 */
        private const val RECORD_DEDUPE_MS = 600L

        /**
         * 省电模式下的落盘间隔下限（毫秒）。
         *
         * 系统进省电模式说明电量紧张，此刻把学习库写入延到 60 s 一次，比让用户手动
         * 去设置页改档位更省心；退出省电模式自动回到用户自己选的档位。
         */
        private const val POWER_SAVE_MIN_IDLE_MS = 60_000L

        /** 通用词候选池 = 需要条数 × 该倍数：留出重排空间，又不白算太多。 */
        private const val GENERAL_POOL_FACTOR = 3

        /**
         * 去重余量：与前文重叠的候选会被截短甚至丢弃，先多取几条再裁，
         * 免得去重后联想位只剩一两条。
         */
        private const val TRIM_HEADROOM = 8
    }

    private val recordLock = Any()
    private var lastRecordText = ""
    private var lastRecordAt = 0L

    private var _lastCommittedText = ""
    val lastCommittedText: String get() = _lastCommittedText

    /**
     * 本地学习库（词频/最近使用/搭配），候选重排与联想共用。
     *
     * 必须懒加载：PredictionManager 是 XimeInputMethodService 的字段初始化对象，
     * 那一刻 Service 还没 attachBaseContext（mBase 为 null），此时碰 context.filesDir
     * 会直接 NPE 把服务创建流程带走——这正是「键盘进程一唤起就闪退」的原因。
     */
    private val learningStore: WordLearningStore by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        WordLearningStore(
            directory = runCatching { File(context.filesDir, "learning") }.getOrNull(),
            scope = serviceScope,
        ).also { store ->
            store.saveIdleMs = effectiveSaveIdleMs()
            // 词表上限同样来自设置页：懒加载时读一次，之后由设置页实时推送（applyMaxWordsToActive）
            runCatching { store.setMaxWords(SettingsPreferences.getLearningMaxWords(context)) }
            runCatching {
                store.setBigramsPerWord(SettingsPreferences.getLearningBigramsPerWord(context))
            }
            // 用户词库里的词不参与冷词淘汰；引擎未就绪时返回 null，学习库会跳过本轮裁剪
            store.protectedWordsProvider = {
                if (runCatching { SettingsPreferences.isUserDictProtectionEnabled(context) }
                        .getOrDefault(true)
                ) {
                    UserDictProtection.wordsOrNull(context)
                } else {
                    emptySet()
                }
            }
            registerPowerSaveListener()
        }
    }

    /** 用户选择的落盘间隔（毫秒）。 */
    private fun selectedSaveIdleMs(): Long = runCatching {
        SettingsPreferences.getLearningSaveIdleSec(context) * 1000L
    }.getOrDefault(WordLearningStore.DEFAULT_SAVE_IDLE_MS)

    private fun isPowerSaveActive(): Boolean = runCatching {
        (context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager)
            ?.isPowerSaveMode == true
    }.getOrDefault(false)

    /**
     * 实际生效的落盘间隔：省电模式下不低于 [POWER_SAVE_MIN_IDLE_MS]。
     *
     * 「立即保存」档在省电模式下同样被抬到 60 s——用户此刻要的是续航，而键盘隐藏、
     * 服务销毁时仍有补写兜底，不会真丢。
     */
    private fun effectiveSaveIdleMs(): Long {
        val selected = selectedSaveIdleMs()
        return if (isPowerSaveActive()) maxOf(selected, POWER_SAVE_MIN_IDLE_MS) else selected
    }

    private fun applySaveIdle() {
        runCatching { learningStore.saveIdleMs = effectiveSaveIdleMs() }
    }

    private var powerSaveReceiver: BroadcastReceiver? = null

    /** 监听省电模式开关（系统广播，无需导出标志）。 */
    private fun registerPowerSaveListener() {
        if (powerSaveReceiver != null) return
        runCatching {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) = applySaveIdle()
            }
            context.registerReceiver(receiver, IntentFilter(android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
            powerSaveReceiver = receiver
        }
    }

    /** 供候选重排读取的只读视图。 */
    val learningLookup: LearningLookup get() = learningStore

    /** 学习词表是否已就绪（未就绪时不做重排，避免首屏抖动）。 */
    val isLearningReady: Boolean get() = learningStore.isLoaded

    /** 联想结果代次：退格/编码变化时自增，丢弃迟到回填，避免联想词闪动。 */
    @Volatile
    private var predictionGeneration = 0

    /** 单次联想模式：上屏联想词后跳过紧接着那一轮推理。 */
    @Volatile
    private var suppressOnce = false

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

    fun invalidatePendingPredictions() {
        predictionGeneration++
    }

    fun suppressNextPredictionOnce() {
        suppressOnce = true
        predictionGeneration++
    }

    fun initialize() {
        serviceScope.launch(Dispatchers.IO) {
            try {
                learningStore.load()
                FileLogger.i(TAG, "Learning store loaded: words ready=${learningStore.isLoaded}")
            } catch (t: Throwable) {
                FileLogger.e(TAG, "Failed to load learning store: ${t.message}")
            }
            try {
                val ok = AssociationService.initialize(context)
                if (ok) FileLogger.i(TAG, "Trie association initialized")
                else FileLogger.w(TAG, "Trie association initialization failed")
            } catch (t: Throwable) {
                FileLogger.e(TAG, "Failed to initialize association service: ${t.message}")
            }
            // 通用词库有 10 万行、建索引要一百多毫秒：在服务启动时预热，
            // 别让第一次联想等它（等不到就先只给学习库的搭配）。
            try {
                if (runCatching { SettingsPreferences.isGeneralAssociationEnabled(context) }
                        .getOrDefault(true)
                ) {
                    GeneralLexicon.ensureLoaded(context)
                    FileLogger.i(TAG, "General lexicon ready=${GeneralLexicon.isReady()}")
                }
            } catch (t: Throwable) {
                FileLogger.w(TAG, "Failed to load general lexicon: ${t.message}")
            }
        }
    }

    /**
     * 忘掉一个词（候选被长按删除时调用）。
     *
     * 引擎侧删掉候选只影响 rime 词表；本地的词频/搭配还在，同一个编码下次仍会被学习
     * 信号顶回前面，用户会觉得"删了又回来了"。这里同步清掉本地学习痕迹。
     */
    fun forgetWord(word: String) {
        if (word.isEmpty()) return
        runCatching { learningStore.forget(word) }
            .onFailure { FileLogger.w(TAG, "forgetWord failed: ${it.message}") }
    }

    /**
     * 清空全部学习数据（设置页「清除学习记录」）。
     *
     * 词频、搭配、最近上屏上下文一起清掉，候选排序立刻回到引擎原序；
     * 同时作废在途推理，避免刚清完又冒出旧的联想结果。
     */
    /**
     * 学习档位缓存。
     *
     * 原来每条上屏文本、每轮联想都要 `SettingsPreferences.getLearningProfile()`
     * 读一次 SP（binder + 反序列化）；输入法每个按键都贴着走，这一读能省就省。
     * 用偏好监听器失效，改档位立即生效。
     */
    @Volatile
    private var cachedProfile: LearningProfile? = null

    private var profilePrefsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    private fun learningProfile(): LearningProfile {
        cachedProfile?.let { return it }
        val value = runCatching { SettingsPreferences.getLearningProfile(context) }
            .getOrDefault(LearningProfile.BALANCED)
        cachedProfile = value
        if (profilePrefsListener == null) {
            runCatching {
                val prefs = SettingsPreferences.getPrefsPublic(context)
                val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                    when (key) {
                        "learning_profile" -> cachedProfile = runCatching {
                            SettingsPreferences.getLearningProfile(context)
                        }.getOrNull()
                        // 落盘间隔改动后立刻作用于下一次记词，不必等键盘重启
                        "learning_save_idle_sec" -> applySaveIdle()
                    }
                }
                prefs.registerOnSharedPreferenceChangeListener(listener)
                profilePrefsListener = listener
            }
        }
        return value
    }

    /** 当前学习档位（内存缓存，热路径不读 SP）。 */
    fun currentProfile(): LearningProfile =
        runCatching { learningProfile() }.getOrDefault(LearningProfile.BALANCED)

    /** 服务销毁时释放监听器（省电模式广播 + 偏好变化）。 */
    fun release() {
        runCatching {
            powerSaveReceiver?.let { context.unregisterReceiver(it) }
        }
        powerSaveReceiver = null
        profilePrefsListener?.let { listener ->
            runCatching {
                SettingsPreferences.getPrefsPublic(context)
                    .unregisterOnSharedPreferenceChangeListener(listener)
            }
        }
        profilePrefsListener = null
        cachedProfile = null
    }

    /** 键盘隐藏 / 会话结束时立刻补写学习库，不必等空闲间隔。 */
    fun flushLearning() {
        runCatching { learningStore.flushForIdle() }
    }

    fun clearLearning() {
        runCatching {
            learningStore.clear()
            _lastCommittedText = ""
        }.onFailure { FileLogger.w(TAG, "clearLearning failed: ${it.message}") }
        emitEmptyAndInvalidate()
    }

    /**
     * 自动记词入口：每次上屏后记账（粘贴不计，避免长文本污染词库）。
     *
     * 档位（保守/均衡/积极）在 [WordLearningStore.recordCommitted] 内按
     * [com.kingzcheung.xime.learning.LearningProfile] 的门槛与权重生效。
     */
    fun recordCommitted(text: String, isPaste: Boolean = false) {
        if (isPaste || text.isEmpty()) return
        val profile = runCatching { learningProfile() }.getOrElse { return }
        // 同一串短时间内的重复上屏只记一次：部分引擎会在一次选词里先 partial 再 full
        // 提交同一段文本（九键拼接、带简繁转换的方案），不去重会把词权重直接翻倍。
        val now = System.currentTimeMillis()
        val key = text
        synchronized(recordLock) {
            if (key == lastRecordText && now - lastRecordAt < RECORD_DEDUPE_MS) return
            lastRecordText = key
            lastRecordAt = now
        }
        runCatching { learningStore.recordCommitted(text, profile) }
            .onFailure { FileLogger.w(TAG, "recordCommitted failed: ${it.message}") }
    }

    /**
     * 中文下一词联想：取上下文末尾的词做前词，只返回「与该词真出现过」的搭配词。
     *
     * 不用全局高频词补位：没有搭配证据时的补位词与上文无关，读起来像乱猜，
     * 搭配不足时宁可少给几个。
     *
     * 句尾是标点/空格/英文时不联想（上下文已断句）。
     */
    fun getPrediction(contextText: String) {
        if (suppressOnce) {
            suppressOnce = false
            emitEmptyAndInvalidate()
            return
        }
        // 档位读不到就直接清空联想位（与旧行为一致：偏好异常时不去硬算）
        runCatching { learningProfile() }.getOrElse {
            emitEmptyAndInvalidate()
            return
        }
        val tail = runCatching {
            ChineseTokenizer.trailingToken(contextText, isKnown = { learningStore.isKnownWord(it) })
        }.getOrNull()
        if (tail.isNullOrEmpty()) {
            emitEmptyAndInvalidate()
            return
        }
        val generation = ++predictionGeneration
        serviceScope.launch(Dispatchers.Default) {
            // 联想位按一页铺满（MAX_ASSOCIATION_COUNT 就是候选栏一页的容量），
            // 不再按档位只给 3/5/8 条
            val limit = MAX_ASSOCIATION_COUNT
            val fetch = limit + TRIM_HEADROOM
            val learned = try {
                learningStore.nextWords(tail, fetch)
            } catch (e: Exception) {
                Log.e(TAG, "Chinese association failed", e)
                emptyList()
            }
            // 与前文重叠的候选只保留剩余部分：「先」之后不再给「先生」，改给「生」
            val next = AssociationTrimmer.apply(tail, mergeWithGeneral(tail, learned, fetch), limit)
            withContext(Dispatchers.Main) {
                // 迟到的结果（上下文已变）直接丢弃；空结果也要清空联想位，
                // 否则上一轮的联想词会一直挂在候选栏右边（换应用/换话题后尤其明显）。
                if (generation == predictionGeneration) onPredictionResult(next)
            }
        }
    }

    /**
     * 用内置词库补足联想位：学习库的搭配在前（个人顺序更准），通用词在后补齐。
     *
     * 关掉「通用词联想」或词库还没建好索引时就只用学习库，此时行为与旧版一致。
     */
    private fun mergeWithGeneral(tail: String, learned: List<String>, limit: Int): List<String> {
        val need = limit - learned.size
        if (need <= 0) return learned
        val enabled = runCatching { SettingsPreferences.isGeneralAssociationEnabled(context) }
            .getOrDefault(true)
        if (!enabled) return learned
        GeneralLexicon.ensureLoaded(context)
        if (!GeneralLexicon.isReady()) return learned
        // 先拿一个更大的池子，再按个人词频重排：词库顺序是通用频率，个人习惯要盖得住它
        val pool = runCatching {
            GeneralLexicon.nextCandidates(tail, need * GENERAL_POOL_FACTOR)
        }.getOrDefault(emptyList())
        if (pool.isEmpty()) return learned
        val general = GeneralRanker.rank(pool, need) { word ->
            runCatching { learningStore.stat(word)?.count ?: 0f }.getOrDefault(0f)
        }
        if (general.isEmpty()) return learned
        val out = ArrayList<String>(limit)
        out.addAll(learned)
        for (word in general) {
            if (out.size >= limit) break
            if (word !in out) out.add(word)
        }
        return out
    }

    /**
     * 清空联想位并作废在途推理。
     *
     * 必须同时 `predictionGeneration++`：只清空不作废的话，上一轮还在跑的推理
     * 回来时代次仍然相等，会把刚清掉的联想词重新填上（"清了又冒出来"）。
     */
    private fun emitEmptyAndInvalidate() {
        predictionGeneration++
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
