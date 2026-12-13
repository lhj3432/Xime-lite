package com.kingzcheung.xime.association

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 英文前缀联想（离线）：内存 trie + `assets/english_trie.bin`。
 *
 * 中文下一词联想原本依赖 MNN 模型（`files/models/predictive_text/`）与独立
 * `:inference` 进程。精简版既移除了模型下载入口，也没有任何 UI 能打开「智能联想」
 * （默认 false），整条链路在真机上从未产出过候选，却一直带着 2.5 MB 的
 * `libmnn_jni.so`、AIDL 子进程与几百行融合逻辑。这一版整体删除，只留纯本地的
 * 英文 trie 联想。
 */
object AssociationService {
    private const val TAG = "AssociationService"

    private var trieEngine: TrieAssociationEngine? = null
    private var isInitialized = false

    suspend fun initialize(context: Context): Boolean = withContext(Dispatchers.IO) {
        if (isInitialized) return@withContext true
        try {
            trieEngine = TrieAssociationEngine.getInstance()
            isInitialized = trieEngine!!.initialize(context)
            Log.i(TAG, "Trie association initialized: $isInitialized")
            isInitialized
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize association service", e)
            false
        }
    }

    suspend fun getEnglishAssociations(prefix: String, topK: Int = 5): List<String> =
        withContext(Dispatchers.Default) {
            if (prefix.isEmpty()) return@withContext emptyList()
            val engine = trieEngine
            if (engine == null || !engine.isInitialized()) {
                Log.w(TAG, "Trie engine not initialized for English associations")
                return@withContext emptyList()
            }
            try {
                engine.predict(prefix, topK).map { it.text }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to get English associations", e)
                emptyList()
            }
        }

    fun isInitialized(): Boolean = isInitialized

    fun isTrieInitialized(): Boolean = trieEngine?.isInitialized() ?: false

    fun release() {
        trieEngine?.release()
        trieEngine = null
        isInitialized = false
    }
}