package com.kingzcheung.xime.learning

import android.content.Context
import android.util.Log

/**
 * 通用词库：内置拼音词库的「词语接续」联想。
 *
 * 学习库只认识用户自己打过的搭配，新装或换话题时联想位常常是空的。这里用随包内置的
 * `assets/rime/pinyin_simp.dict.yaml`（AOSP PinyinIME 词库，带词频）补一手：
 * 取上文末字（或末两字）作为前缀，给出以它开头的词——「今天」→「天气 / 天空」、
 * 「输入」→「输入法」。纯本地、不联网、不依赖模型。
 *
 * 词库按词频排序，词频下限 [MIN_WEIGHT]、每个首字只留前 [PER_CHAR_CAP] 个，
 * 常驻约 3 万个词（2 MB 出头），对键盘进程可接受。
 */
object GeneralLexicon {

    private const val TAG = "GeneralLexicon"
    private const val ASSET = "rime/pinyin_simp.dict.yaml"

    /** 参与联想的词长范围：单字太碎，五字以上更像短语。 */
    const val MIN_WORD_LEN = 2
    const val MAX_WORD_LEN = 4

    /** 每个首字保留的接续词上限。 */
    const val PER_CHAR_CAP = 32

    /** 词频下限：再低的词在语料里几乎是噪声，也压住常驻内存（约 3 万词）。 */
    const val MIN_WEIGHT = 50

    /** 词库里混入的语料残留（邮件头之类），直接用会把联想位弄脏。 */
    private val BLACKLIST = setOf("回复日期", "原邮件", "发件人", "收件人", "邮件主题", "抄送")

    /** 第二字是虚词的多为切分残留（「们的」「们就」），一律不要。 */
    private const val PARTICLES = "的了着过就也都还在是和与而却吗呢吧啊们我你他她它"

    data class Entry(val word: String, val weight: Int)

    private val lock = Any()

    @Volatile
    private var index: Map<String, List<Entry>> = emptyMap()

    @Volatile
    private var loaded = false

    @Volatile
    private var loading = false

    /** 词库是否已建好索引（未就绪时联想只走学习库，不影响输入）。 */
    fun isReady(): Boolean = loaded

    /**
     * 加载内置词库并建索引；幂等，只在后台线程调用。
     *
     * 失败（资源缺失/解析异常）只记日志，联想退化成只吃学习库，不阻塞输入。
     */
    fun ensureLoaded(context: Context) {
        if (loaded || loading) return
        synchronized(lock) {
            if (loaded || loading) return
            loading = true
        }
        try {
            val text = runCatching {
                context.assets.open(ASSET).bufferedReader().use { it.readText() }
            }.getOrNull()
            if (text.isNullOrEmpty()) {
                Log.w(TAG, "内置词库缺失，通用联想不可用")
                return
            }
            index = buildIndex(text.lineSequence())
            loaded = true
        } catch (e: Exception) {
            Log.w(TAG, "内置词库解析失败：${e.message}")
        } finally {
            loading = false
        }
    }

    /**
     * 解析词库文本（`词\t拼音\t词频`）并建「首字 → 接续词」索引。
     *
     * 纯函数，单测直接喂样例文本；词频只用于同一首字内的排序。
     */
    internal fun buildIndex(lines: Sequence<String>): Map<String, List<Entry>> {
        val buckets = HashMap<String, MutableList<Entry>>(4096)
        var inBody = false
        for (raw in lines) {
            val line = raw.trimEnd('\r')
            if (!inBody) {
                if (line.trim() == "...") inBody = true
                continue
            }
            if (line.isEmpty() || line[0] == '#') continue
            val first = line.indexOf('\t')
            if (first <= 0) continue
            val second = line.indexOf('\t', first + 1)
            if (second < 0) continue
            val word = line.substring(0, first)
            if (word.length < MIN_WORD_LEN || word.length > MAX_WORD_LEN) continue
            if (!isAllCjk(word)) continue
            if (PARTICLES.indexOf(word[1]) >= 0) continue
            if (word in BLACKLIST) continue
            val weight = line.substring(second + 1).trim().toFloatOrNull()?.toInt() ?: continue
            if (weight < MIN_WEIGHT) continue
            buckets.getOrPut(word.substring(0, 1)) { ArrayList(PER_CHAR_CAP) }.add(Entry(word, weight))
        }
        val out = HashMap<String, List<Entry>>(buckets.size)
        for ((head, list) in buckets) {
            list.sortWith(compareByDescending { it.weight })
            // 多音字会让同一个词在同一首字下重复出现，按词去重后保留词频更高的那条
            val seen = HashSet<String>(list.size)
            val kept = ArrayList<Entry>(minOf(list.size, PER_CHAR_CAP))
            for (entry in list) {
                if (kept.size >= PER_CHAR_CAP) break
                if (seen.add(entry.word)) kept.add(entry)
            }
            out[head] = kept
        }
        return out
    }

    /**
     * 该词是否为前词的接续词（候选排序用的弱上下文信号）。
     *
     * 与 [nextCandidates] 同一判据：末两字（输入→输入法）或末字（今天→天气）开头；
     * 词库未就绪时一律 false，排序行为与旧版一致。
     */
    fun continues(prev: String, word: String): Boolean = continuesIn(index, prev, word)

    /** [continues] 的纯函数版本（索引由调用方给，单测用）。 */
    internal fun continuesIn(
        index: Map<String, List<Entry>>,
        prev: String,
        word: String,
    ): Boolean {
        if (index.isEmpty() || prev.isEmpty() || word.length < MIN_WORD_LEN || word == prev) {
            return false
        }
        val tail2 = lastCodePoints(prev, 2)
        if (tail2.length == 2 && word.startsWith(tail2)) return true
        return word.startsWith(lastCodePoints(prev, 1))
    }

    /** 用当前索引给出接续词（词库未就绪时返回空）。 */
    fun nextCandidates(prev: String, limit: Int): List<String> =
        candidatesFrom(index, prev, limit)

    /**
     * 接续词候选：末两字前缀的强接续在前，再补末字接续。
     *
     * 「输入」优先给「输入法」，「今天」给「天气 / 天空 / 天天」。
     */
    internal fun candidatesFrom(
        index: Map<String, List<Entry>>,
        prev: String,
        limit: Int,
    ): List<String> {
        if (limit <= 0 || prev.isEmpty() || index.isEmpty()) return emptyList()
        val lastChar = lastCodePoints(prev, 1)
        val tail2 = lastCodePoints(prev, 2)
        val out = ArrayList<String>(limit)
        // 末两字接续（输入 → 输入法）：候选首字就是 tail2 的首字，所以查 tail2 首字的桶
        if (tail2.length == 2) {
            val strong = index[tail2.substring(0, 1)].orEmpty()
            for (entry in strong) {
                if (out.size >= limit) break
                if (entry.word != prev && entry.word.startsWith(tail2)) out.add(entry.word)
            }
        }
        // 末字接续（今天 → 天气 / 天空）
        for (entry in index[lastChar].orEmpty()) {
            if (out.size >= limit) break
            if (entry.word != prev && !out.contains(entry.word)) out.add(entry.word)
        }
        return out
    }

    /** 取末尾 [count] 个码点（中文词基本在 BMP，仍需防代理对切半）。 */
    private fun lastCodePoints(text: String, count: Int): String {
        var i = text.length
        var taken = 0
        while (i > 0 && taken < count) {
            i -= Character.charCount(text.codePointBefore(i))
            taken++
        }
        return text.substring(i)
    }

    private fun isAllCjk(word: String): Boolean {
        var i = 0
        while (i < word.length) {
            val cp = word.codePointAt(i)
            if (!ChineseTokenizer.isCjkCodePoint(cp)) return false
            i += Character.charCount(cp)
        }
        return true
    }
}
