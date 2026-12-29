package com.kingzcheung.xime.settings

import android.content.Context
import com.kingzcheung.xime.rime.RimeEngine

/**
 * 用户词库（librime `<词典名>.userdb`）里的词条集合，供学习库裁剪时「免淘汰」。
 *
 * 为什么需要：学习库是按「次数 × 新近度」自动淘汰冷词的，而用户自己往词库里加的词
 * 往往一次都用不上几次——加完就沉底，等到学习库超上限时被当冷词裁掉，用户会觉得
 * 「自己加的词消失了」。这里把用户词库的词条读成集合，裁剪时跳过它们。
 *
 * 读取代价与时机：读 userdb 要走 JNI 遍历（[RimeEngine.readUserDictText]），不能放在
 * 按键热路径。只在学习库真超上限、准备裁剪时调用一次，并做 60 秒缓存；词库增删后
 * 主动 [invalidate]。
 */
object UserDictProtection {

    /** 缓存有效期：词库变动本身会 [invalidate]，这里只是兜住「别处改了但没通知」。 */
    private const val CACHE_TTL_MS = 60_000L

    @Volatile
    private var cachedEntries: List<DictEntry>? = null

    @Volatile
    private var cachedWords: Set<String>? = null

    @Volatile
    private var cachedAt = 0L

    /**
     * 读取受保护词条（词 + 编码）。
     *
     * 编码要一起留着：设置页展示「固定词」时要让用户核对到具体是哪条，只有词没有码
     * 对不上同一个词的多条记录。同一个词可能出现在多本词库/多个编码下，这里不去重，
     * 排序交给调用方。
     *
     * @return null 表示「现在读不出来」（引擎还没初始化 / 遍历失败），调用方应跳过本轮
     *   裁剪而不是当作空集——把「不知道」当成「没有保护词」会误伤用户词库里的词。
     */
    fun entriesOrNull(context: Context): List<DictEntry>? {
        val now = System.currentTimeMillis()
        cachedEntries?.let { if (now - cachedAt < CACHE_TTL_MS) return it }

        // 引擎未就绪时 readUserDictText 一律返回空串，与「词库为空」无法区分
        if (!RimeEngine.isInitialized()) return null

        val entries = runCatching {
            val out = ArrayList<DictEntry>(256)
            UserDictIoManager.list(context).forEach { dict ->
                UserDictIoManager.readEntries(dict.name).forEach { entry ->
                    if (entry.word.isNotEmpty()) out.add(entry)
                }
            }
            out
        }.getOrNull() ?: return null

        cachedEntries = entries
        cachedWords = HashSet<String>(entries.size).apply {
            entries.forEach { add(it.word) }
        }
        cachedAt = now
        return entries
    }

    /** 受保护词集合（裁剪用）。读不出来时返回 null，语义同 [entriesOrNull]。 */
    fun wordsOrNull(context: Context): Set<String>? =
        entriesOrNull(context)?.let { cachedWords }

    /** 词库增删 / 导入后调用，让下一次裁剪读到新集合。 */
    fun invalidate() {
        cachedEntries = null
        cachedWords = null
        cachedAt = 0L
    }
}
