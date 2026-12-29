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

        /**
         * 词表上限与裁剪水位。
         *
         * 5000 条已经远超「一个人常用词」的量级（常用两字词三千上下），再往上存的基本
         * 是只出现过一两次的冷词，占着内存和文件却几乎不影响候选排序。超过上限时按
         * 「次数 × 最近使用」淘汰尾部 10%，留 10% 滞回避免每次落盘都全量排序。
         *
         * 上限现在可由用户在「设置 → 输入学习 → 词表上限」调整（[MIN_MAX_WORDS] 夹取），
         * 这里只提供默认值与取值范围。
         */
        const val DEFAULT_MAX_WORDS = 5000

        /** 词表上限可调范围：低于 1000 条会频繁裁剪，高于 5 万条带来的内存/写盘收益不成正比。 */
        const val MIN_MAX_WORDS = 1000
        const val MAX_MAX_WORDS = 50000

        /** 裁剪后保留比例（相对上限），其余作为滞回余量。 */
        private const val TRIM_KEEP_RATIO = 0.9f

        /**
         * 「立即保存」档的合并窗口（毫秒）。
         *
         * 字面意义上的「每键写盘」在连打时是每键一次重建 1–2 MB 快照，费电又磨闪存，
         * 而用户对这档的期待只是「别丢」。800 ms 已足够把一串连打合并成一次写入，
         * 手感与「立即」无差别。
         */
        const val IMMEDIATE_COALESCE_MS = 800L

        /**
         * 搭配上限 = 词表上限 × 该系数。
         *
         * 一个人平均每个词后面跟 8 个不同搭配已属高水平（多数词只有 2–3 个），
         * 固定 4 万条在词表调到 2 万时明显偏少、调到 3 千时又白占内存；跟着词表走，
         * 用户调多大都自洽。
         */
        const val BIGRAMS_PER_WORD = 8

        /** 搭配裁剪水位（相对上限），与词表的 90% 同理留滞回。 */
        private const val BIGRAM_TRIM_KEEP_RATIO = 0.9f
        /**
         * 落盘空闲间隔默认值（毫秒）。
         *
         * 原来 2 s：连续打字时每 2 s 就把整份学习库（满量 1–2 MB）重写一次，
         * 打一分钟字能写几十 MB，既费电又磨闪存。改为「停手一段时间再写」，
         * 另在键盘隐藏 / 会话结束时立即补写一次（见 XimeInputMethodService）。
         */
        const val DEFAULT_SAVE_IDLE_MS = 30_000L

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
            var trimmedCount = 0
            runCatching {
                file.bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        when {
                            line.startsWith("W\t") -> wordCount++
                            line.startsWith("B\t") -> bigramCount++
                            line.startsWith("T\t") ->
                                trimmedCount = line.substring(2).toIntOrNull() ?: 0
                        }
                    }
                }
            }
            return Stats(wordCount, bigramCount, trimmedCount)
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

        /**
         * 把新的词表上限应用到进程内活跃实例（设置页调用，可在任意线程）。
         *
         * 服务没启动时只需写偏好，下次创建实例时自然带上；这里返回是否立即生效，
         * 便于设置页在「已生效 / 下次启动生效」之间给不同的提示。
         */
        fun applyMaxWordsToActive(value: Int): Boolean {
            val store = active?.takeIf { it.isLoaded } ?: return false
            store.setMaxWords(value)
            return true
        }

        /** 给定词表上限时的搭配上限（设置页展示与实际裁剪共用同一算式）。 */
        fun bigramCapFor(maxWords: Int): Int = maxWords * BIGRAMS_PER_WORD

        /**
         * 导出学习库快照文本（「备份词库」里附带导出，设置页不需要单独入口）。
         *
         * 进程内有已加载实例时取内存态（最新），否则退回读文件；两者都空时返回 null，
         * 由调用方决定「没有可备份的学习记录」。
         */
        fun exportSnapshot(directory: File?): String? {
            val store = active?.takeIf { it.isLoaded }
            if (store != null) {
                val body = synchronized(store.lock) { store.buildSnapshot() }
                return body.ifBlank { null }
            }
            val file = directory?.let { File(it, FILE_NAME) } ?: return null
            if (!file.isFile) return null
            return runCatching { file.readText(Charsets.UTF_8) }.getOrNull()?.ifBlank { null }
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
    data class Stats(val words: Int, val bigrams: Int, val trimmed: Int = 0)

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
     * 累计淘汰的词条数（超过上限被裁掉的冷词）。
     *
     * 只增不减，随快照一起落盘（`T` 行），设置页据此告诉用户「学习库没有无限膨胀，
     * 但也不是不丢东西」——静默丢弃会让用户以为自己在用的词被无故忘记。
     */
    private var trimmedTotal = 0

    /**
     * 落盘代次：清空 / 重置时自增。
     *
     * 落盘是「先拼快照再写临时文件」的非挂起流程，`saveJob.cancel()` 拦不住已经进到
     * IO 里的那一次写；代次让旧快照在 rename 前自己作废，避免「刚清空又被写回来」。
     */
    @Volatile
    private var epoch = 0L

    /** 落盘空闲间隔（毫秒），由设置页控制；<=0 表示每次记词后立刻写。 */
    @Volatile
    var saveIdleMs: Long = DEFAULT_SAVE_IDLE_MS

    /**
     * 词表上限（条），由设置页控制，默认 [DEFAULT_MAX_WORDS]。
     *
     * 只影响「学多少词」：超过上限时按「次数 × 最近使用」裁到上限的 90%。
     * 搭配表上限固定，不随此项变化。
     */
    @Volatile
    var maxWords: Int = DEFAULT_MAX_WORDS
        private set

    /**
     * 调整词表上限并立即按新上限裁剪一次。
     *
     * 调小上限时不能等到下一次落盘才裁——那之前内存里仍是旧规模，设置页显示的数字
     * 也对不上。裁剪后标记 dirty，交给正常防抖落盘把结果写下去。
     */
    fun setMaxWords(value: Int) {
        val target = value.coerceIn(MIN_MAX_WORDS, MAX_MAX_WORDS)
        if (target == maxWords) return
        var pruned = false
        synchronized(lock) {
            maxWords = target
            pruned = pruneLocked()
            if (pruned) dirty = true
        }
        if (pruned) {
            statVersion++
            scheduleSave()
        }
    }

    /**
     * 学习数据版本号：任何一次增删改都自增。
     *
     * 候选重排的缓存以它为失效依据——同一编码重复渲染时不必重新打分。
     */
    @Volatile
    override var statVersion: Long = 0L
        private set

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
        Stats(words.size, pairs, trimmedTotal)
    }

    /** 清空全部学习数据（备份恢复 / 用户主动清除时用）。 */
    fun clear() {
        synchronized(lock) {
            words.clear()
            bigrams.clear()
            trimmedTotal = 0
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
            file.bufferedReader().use { reader ->
                // 逐行按下标切字段，不用 split：满量 5.5 万行时 split 会产生十几万次
                // 临时列表与字符串分配，是首屏加载的主要 GC 压力来源。
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) continue
                    val t1 = line.indexOf('\t')
                    if (t1 < 0) continue
                    // 计数行只有两段（T\t<累计淘汰数>），必须在读后续字段前先分流
                    if (line[0] == 'T' && t1 == 1) {
                        val total = line.substring(2).toIntOrNull()
                        if (total != null) {
                            synchronized(lock) { trimmedTotal = maxOf(trimmedTotal, total) }
                        }
                        continue
                    }
                    val t2 = line.indexOf('\t', t1 + 1)
                    if (t2 < 0) continue
                    val t3 = line.indexOf('\t', t2 + 1)
                    val kind = line.substring(0, t1)
                    val first = line.substring(t1 + 1, t2)
                    if (t3 < 0) continue
                    val second = line.substring(t2 + 1, t3)
                    val fourth = line.substring(t3 + 1)
                    if (kind == "W") {
                        val count = second.toFloatOrNull() ?: continue
                        val lastUsed = fourth.toLongOrNull() ?: 0L
                        synchronized(lock) {
                            // 加载期间可能已经有新的上屏写进内存：保留两者中更大的计数，
                            // 不要让磁盘旧快照把刚记下来的调用覆盖掉。
                            val existing = words[first]
                            if (existing == null) {
                                words[first] = MutableStat(count, lastUsed)
                            } else {
                                existing.count = maxOf(existing.count, count)
                                existing.lastUsedMs = maxOf(existing.lastUsedMs, lastUsed)
                            }
                        }
                    } else if (kind == "B") {
                        val count = fourth.toIntOrNull() ?: continue
                        synchronized(lock) {
                            val next = bigrams.getOrPut(first) { HashMap() }
                            next[second] = maxOf(next[second] ?: 0, count)
                        }
                    }
                }
            }
        }
        loaded = true
    }

    private fun scheduleSave(immediate: Boolean = false) {
        val s = scope ?: return
        statVersion++
        val myEpoch = epoch
        val idle = saveIdleMs
        // 「立即」档（<=0）也不是真每键写：给一个 800 ms 合并窗口，连打时只写最后一次
        val delayMs = when {
            immediate -> 0L
            idle > 0 -> idle
            else -> IMMEDIATE_COALESCE_MS
        }
        saveJob?.cancel()
        saveJob = s.launch(Dispatchers.IO) {
            if (delayMs > 0) delay(delayMs)
            saveNow(myEpoch)
        }
    }

    /** 立刻落盘（键盘隐藏 / 会话结束 / 进程退后台时调用，避免等空闲间隔）。 */
    fun flushForIdle() {
        if (!dirty) return
        val s = scope ?: return
        val myEpoch = epoch
        saveJob?.cancel()
        saveJob = s.launch(Dispatchers.IO) { saveNow(myEpoch) }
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
            buildSnapshot()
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

    /**
     * 拼出学习库文本快照（落盘与导出共用），调用方必须已持有 [lock]。
     *
     * 行格式 `W\t词\t次数\t最近使用毫秒`、`B\t前词\t后词\t次数`、`T\t累计淘汰数`；
     * 备份导出的文件头另加 `#` 注释，读取端会跳过无制表符的行。
     */
    private fun buildSnapshot(): String = buildString {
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
        if (trimmedTotal > 0) {
            append("T\t").append(trimmedTotal).append('\n')
        }
    }

    /** 冷热分：次数 × 新近度（30 天半衰，30 天未用的词按半次计）。 */
    private fun pruneScore(stat: MutableStat, now: Long): Float {
        val ageDays = ((now - stat.lastUsedMs).coerceAtLeast(0L)) / 86_400_000f
        return stat.count / (1f + ageDays / 30f)
    }

    /**
     * 裁剪：按「次数 × 最近使用」保留头部，控制文件规模。
     *
     * 只按次数排序会误伤「老用户突然换行业」这类场景：新领域的词刚学两天，次数还没
     * 攒起来就被老领域的低频词挤掉。这里乘一个 30 天半衰期的新近度权重，让近期用过
     * 的词先留下；被淘汰的条数累计到 [trimmedTotal]，供设置页展示。
     */
    internal fun prune() {
        pruneLocked()
    }

    /**
     * [prune] 的实现，调用方必须已持有 [lock]。
     *
     * @return 是否真的裁掉了词（调小上限时用来决定要不要标记 dirty / 触发落盘）
     */
    private fun pruneLocked(): Boolean {
        var changed = false
        val cap = maxWords
        if (words.size > cap) {
            val now = System.currentTimeMillis()
            val keepCount = (cap * TRIM_KEEP_RATIO).toInt().coerceAtLeast(1)
            val keep = words.entries
                .sortedByDescending { pruneScore(it.value, now) }
                .take(keepCount)
                .associate { it.key to it.value }
            trimmedTotal += words.size - keep.size
            words.clear()
            words.putAll(keep)
            changed = true
        }
        val bigramCap = bigramCapFor(cap)
        val total = bigrams.values.sumOf { it.size }
        if (total > bigramCap) {
            val keepCount = (bigramCap * BIGRAM_TRIM_KEEP_RATIO).toInt().coerceAtLeast(1)
            val pairs = ArrayList<Triple<String, String, Int>>(total)
            bigrams.forEach { (prev, row) ->
                row.forEach { (next, count) -> pairs.add(Triple(prev, next, count)) }
            }
            pairs.sortByDescending { it.third }
            bigrams.clear()
            pairs.take(keepCount).forEach { (prev, next, count) ->
                bigrams.getOrPut(prev) { HashMap() }[next] = count
            }
            changed = true
        }
        return changed
    }
}
