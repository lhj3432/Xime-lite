package com.kingzcheung.xime.learning

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

/**
 * 本地学习库：词权重（含最近使用时间）+ 二元组搭配，内存为准、落盘异步。
 *
 * 设计要点：
 * - 热路径（记词、重排、联想查询）只碰内存，全部在 [lock] 内完成，微秒级；
 * - 落盘防抖 2s，写临时文件后 rename，进程被杀最多丢最后几秒的学习量；
 * - 表规模上限靠「权重」裁剪，长期使用不会无限膨胀。
 */
class WordLearningStore(
    private val directory: File?,
    private val scope: CoroutineScope? = null,
) : LearningLookup {

    companion object {
        const val FILE_NAME = "learning.tsv"
        private const val MAX_WORDS = 15000
        /** 裁剪后的目标水位：裁剪有滞回，避免一超限就每次落盘都全量排序。 */
        private const val TRIM_WORDS = 12000
        private const val MAX_BIGRAMS = 40000
        private const val TRIM_BIGRAMS = 32000
        private const val SAVE_DEBOUNCE_MS = 2000L

        /**
         * 当前进程内活跃实例（输入法服务创建的那一个）。
         *
         * 设置页与输入法服务跑在同一个进程，但设置页拿不到 Service 实例；「清除学习记录」
         * 需要同时清掉内存态（否则老数据会在下一次上屏时又写回文件）。这里留一个弱引用
         * 语义的静态入口，设置页直接调用；服务未启动时只需删文件。
         */
        @Volatile
        private var active: WordLearningStore? = null

        /**
         * 读取学习库规模：进程内有活跃实例时直接用内存态；否则扫一遍文件。
         * 设置页可能在输入法服务未启动时打开，这条兜底保证仍能看到真实数量。
         */
        fun stats(directory: File?): Stats {
            // 只有「已加载完成」的实例才代表真相：实例在构造时就注册，若此刻 load()
            // 还在跑，内存里是空表，直接采信会把磁盘上的几千条记录显示成 0。
            active?.takeIf { it.isLoaded }?.let { return it.stats() }
            val file = directory?.let { File(it, FILE_NAME) } ?: return Stats(0, 0)
            if (!file.exists()) return Stats(0, 0)
            var wordCount = 0
            var bigramCount = 0
            runCatching {
                file.bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        when {
                            line.startsWith("W\t") -> wordCount++
                            line.startsWith("B\t") -> bigramCount++
                        }
                    }
                }
            }
            return Stats(wordCount, bigramCount)
        }

        /**
         * 让进程内实例重读磁盘（备份恢复导入后调用）。
         *
         * @return false 表示当前进程还没有实例（下次创建时自然读到新文件），true 表示已重载
         */
        fun reloadActiveFromDisk(): Boolean {
            val store = active ?: return false
            synchronized(store.lock) {
                store.words.clear()
                store.bigrams.clear()
                store.lastToken = ""
                store.dirty = false
                store.loaded = false
            }
            store.load()
            return true
        }

        /** 清除全部学习数据：内存态 + 磁盘文件（设置页调用，可在任意线程）。 */
        fun clearAll(directory: File?) {
            active?.clear()
            if (directory != null) {
                runCatching { File(directory, FILE_NAME).delete() }
            }
        }
    }

    init {
        if (directory != null) active = this
    }

    /** 学习库规模快照：词条数与二元搭配条数（设置页展示用）。 */
    data class Stats(val words: Int, val bigrams: Int)

    private class MutableStat(var count: Float, var lastUsedMs: Long)

    private val lock = Any()
    private val words = HashMap<String, MutableStat>(512)
    private val bigrams = HashMap<String, HashMap<String, Int>>(512)

    @Volatile
    override var lastToken: String = ""

    @Volatile
    private var loaded = false

    private var saveJob: Job? = null
    private var dirty = false

    /**
     * 落盘代次：清空 / 重置时自增。
     *
     * 落盘是「先拼快照再写临时文件」的非挂起流程，`saveJob.cancel()` 拦不住已经进到
     * IO 里的那一次写；代次让旧快照在 rename 前自己作废，避免「刚清空又被写回来」。
     */
    @Volatile
    private var epoch = 0L

    /** 落盘互斥：两次 save 不能同时写同一个 .tmp（否则内容交错、文件损坏）。 */
    private val saveLock = Any()

    /** 词表是否已从磁盘加载。未加载时重排应视作「无学习数据」。 */
    val isLoaded: Boolean get() = loaded

    // ── 读取（LearningLookup）────────────────────────────────────────

    override fun stat(word: String): WordStat? = synchronized(lock) {
        words[word]?.let { WordStat(it.count, it.lastUsedMs) }
    }

    override fun bigram(prev: String, next: String): Int = synchronized(lock) {
        bigrams[prev]?.get(next) ?: 0
    }

    override fun prevTotal(prev: String): Int = synchronized(lock) {
        bigrams[prev]?.values?.sum() ?: 0
    }

    /** 已学词判定（分词最长匹配用）。 */
    override fun isKnownWord(word: String): Boolean = synchronized(lock) { words.containsKey(word) }

    // ── 记词 ────────────────────────────────────────────────────────

    /**
     * 上屏后的自动记词。
     *
     * @param text 本次上屏文本（可含标点/英文，内部只取中文片段）
     * @param profile 当前档位
     * @return 本次实际记账的词序列（空表示没有可记内容）
     */
    fun recordCommitted(text: String, profile: LearningProfile): List<String> {
        if (text.isEmpty()) return emptyList()
        val now = System.currentTimeMillis()
        val recorded = ArrayList<String>(4)
        synchronized(lock) {
            val tokens = ChineseTokenizer.segment(text, isKnown = { words.containsKey(it) })
            if (tokens.isEmpty()) return emptyList()
            var prev = lastToken
            for (token in tokens) {
                if (token.length >= profile.minTokenLength) {
                    val weight = profile.learnGain *
                        (if (token.length == 1) profile.singleCharWeight else 1f)
                    if (weight > 0f) {
                        val stat = words[token]
                        if (stat == null) {
                            words[token] = MutableStat(weight, now)
                        } else {
                            stat.count += weight
                            stat.lastUsedMs = now
                        }
                        recorded.add(token)
                    }
                }
                // 搭配与档位无关：只统计相邻词，单字也参与（"我→们"这类连接同样有意义）
                if (prev.isNotEmpty() && prev != token) {
                    val row = bigrams[prev]
                    if (row == null) {
                        bigrams[prev] = HashMap<String, Int>(4).apply { put(token, 1) }
                    } else {
                        row[token] = (row[token] ?: 0) + 1
                    }
                }
                prev = token
            }
            lastToken = tokens.last()
        }
        if (recorded.isNotEmpty()) {
            dirty = true
            scheduleSave()
        }
        return recorded
    }

    /** 当前实例的学习规模（词条数 + 搭配条数）。 */
    fun stats(): Stats = synchronized(lock) {
        var pairs = 0
        bigrams.values.forEach { pairs += it.size }
        Stats(words.size, pairs)
    }

    /** 清空全部学习数据（备份恢复 / 用户主动清除时用）。 */
    fun clear() {
        synchronized(lock) {
            words.clear()
            bigrams.clear()
            lastToken = ""
            epoch++
            dirty = true
        }
        scheduleSave(immediate = true)
    }

    /**
     * 忘掉一个词（长按删除候选时调用）。
     *
     * 用户长按删掉的候选通常是「认得但不是我想要的」或者误记的错词。只删引擎侧不够：
     * 我们的词频/搭配还在，下一次同一个编码它照样会被学习信号顶到前面。这里把词频、
     * 以它为前词的搭配整行、以及以它为后词的搭配项一起清掉。
     */
    fun forget(word: String) {
        if (word.isEmpty()) return
        var changed = false
        synchronized(lock) {
            if (words.remove(word) != null) changed = true
            if (bigrams.remove(word) != null) changed = true
            val iter = bigrams.values.iterator()
            while (iter.hasNext()) {
                if (iter.next().remove(word) != null) changed = true
            }
            if (lastToken == word) lastToken = ""
        }
        if (changed) {
            dirty = true
            scheduleSave()
        }
    }

    // ── 联想 ────────────────────────────────────────────────────────

    /**
     * 下一词联想：只给「前词真出现过」的搭配词，按搭配次数排序。
     *
     * 不用「全局高频词」兜底：没有搭配证据时的补位词与上文无关，读起来像乱猜，
     * 反而是噪声。搭配不足 limit 时就少给几个（宁缺毋滥）。
     *
     * @param prev 前一个词（空串表示无上下文，返回空）
     * @param limit 条数上限
     * @param minLength 联想词最短长度（默认 2，避免单字噪声）
     */
    fun nextWords(prev: String, limit: Int, minLength: Int = 2): List<String> {
        if (limit <= 0 || prev.isEmpty()) return emptyList()
        return synchronized(lock) {
            val out = ArrayList<String>(limit)
            bigrams[prev]?.entries
                ?.asSequence()
                ?.filter { it.value >= 1 && it.key.length >= minLength && it.key != prev }
                ?.sortedWith(
                    compareByDescending<Map.Entry<String, Int>> { it.value }
                        .thenByDescending { words[it.key]?.count ?: 0f }
                )
                ?.forEach { entry ->
                    if (out.size < limit) out.add(entry.key)
                }
            out
        }
    }

    // ── 持久化 ──────────────────────────────────────────────────────

    /** 同步加载（IO 线程调用）。文件不存在即为空库，不视作失败。 */
    fun load() {
        val file = directory?.let { File(it, FILE_NAME) }
        if (file == null || !file.exists()) {
            loaded = true
            return
        }
        runCatching {
            file.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    if (line.isEmpty()) return@forEach
                    val parts = line.split('\t')
                    when {
                        parts.size == 4 && parts[0] == "W" -> {
                            val count = parts[2].toFloatOrNull() ?: return@forEach
                            val lastUsed = parts[3].toLongOrNull() ?: 0L
                            synchronized(lock) {
                                // 加载期间可能已经有新的上屏写进内存：保留两者中更大的计数，
                                // 不要让磁盘旧快照把刚记下来的调用覆盖掉。
                                val existing = words[parts[1]]
                                if (existing == null) {
                                    words[parts[1]] = MutableStat(count, lastUsed)
                                } else {
                                    existing.count = maxOf(existing.count, count)
                                    existing.lastUsedMs = maxOf(existing.lastUsedMs, lastUsed)
                                }
                            }
                        }

                        parts.size == 4 && parts[0] == "B" -> {
                            val count = parts[3].toIntOrNull() ?: return@forEach
                            synchronized(lock) {
                                val next = bigrams.getOrPut(parts[1]) { HashMap() }
                                next[parts[2]] = maxOf(next[parts[2]] ?: 0, count)
                            }
                        }
                    }
                }
            }
        }
        loaded = true
    }

    private fun scheduleSave(immediate: Boolean = false) {
        val s = scope ?: return
        val myEpoch = epoch
        saveJob?.cancel()
        saveJob = s.launch(Dispatchers.IO) {
            if (!immediate) delay(SAVE_DEBOUNCE_MS)
            saveNow(myEpoch)
        }
    }

    /** 落盘：裁剪 → 写临时文件 → rename（原子替换）。 */
    fun saveNow() {
        saveNow(epoch)
    }

    /**
     * 带代次的落盘。
     *
     * @param requestedEpoch 发起时看到的代次；代次已变说明期间被清空 / 重载过，
     *   这份快照已过期，直接丢弃（否则会把清掉的数据整份写回）。
     */
    private fun saveNow(requestedEpoch: Long) {
        val dir = directory ?: return
        val payload = synchronized(lock) {
            if (requestedEpoch != epoch) return
            if (!dirty) return
            dirty = false
            prune()
            buildString {
                for ((word, stat) in words) {
                    append("W\t").append(word).append('\t')
                        .append(String.format(Locale.US, "%.2f", stat.count)).append('\t')
                        .append(stat.lastUsedMs).append('\n')
                }
                for ((prev, row) in bigrams) {
                    for ((next, count) in row) {
                        append("B\t").append(prev).append('\t').append(next).append('\t')
                            .append(count).append('\n')
                    }
                }
            }
        }
        // 同一时刻只允许一个写手：tmp 是固定文件名，并发写会让两条快照交错落盘。
        synchronized(saveLock) {
            if (requestedEpoch != epoch) {
                // 更晚代次的 clear() 自己会落一份空快照，这里不抢写
                return
            }
            runCatching {
                dir.mkdirs()
                val target = File(dir, FILE_NAME)
                val tmp = File(dir, FILE_NAME + ".tmp")
                tmp.writeText(payload)
                if (!tmp.renameTo(target)) {
                    target.delete()
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
            }.onFailure {
                synchronized(lock) { dirty = true }
            }
        }
    }

    /** 裁剪：按权重保留头部，控制文件规模。 */
    private fun prune() {
        if (words.size > MAX_WORDS) {
            val keep = words.entries
                .sortedByDescending { it.value.count }
                .take(TRIM_WORDS)
                .associate { it.key to it.value }
            words.clear()
            words.putAll(keep)
        }
        val total = bigrams.values.sumOf { it.size }
        if (total > MAX_BIGRAMS) {
            val pairs = ArrayList<Triple<String, String, Int>>(total)
            bigrams.forEach { (prev, row) ->
                row.forEach { (next, count) -> pairs.add(Triple(prev, next, count)) }
            }
            pairs.sortByDescending { it.third }
            bigrams.clear()
            pairs.take(TRIM_BIGRAMS).forEach { (prev, next, count) ->
                bigrams.getOrPut(prev) { HashMap() }[next] = count
            }
        }
    }
}
