package com.kingzcheung.xime.settings

import com.kingzcheung.xime.R

import com.kingzcheung.xime.i18n.tr

import android.content.Context
import com.kingzcheung.xime.scheme.SchemeFiles
import com.kingzcheung.xime.clipboard.ClipboardManager
import com.kingzcheung.xime.data.db.XimeDatabase
import com.kingzcheung.xime.dictionary.ImportedDictManager
import com.kingzcheung.xime.learning.WordLearningStore
import com.kingzcheung.xime.util.FileLogger
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 存储空间分类统计与清除（设置 → 关于 → 存储空间）。
 *
 * 类目语义（清除安全性从高到低）：
 * - cache        cacheDir 整体（图片/临时下载缓存），清除后按需重建
 * - logs         filesDir/logs（保留 FileLogger 当日活跃文件，其句柄仍被持有）
 * - schema_cache 只有「无实际作用」的编译产物：已停用方案/词库的产物、方案卸载后的
 *                孤儿产物，加上 rime/logs；已启用方案、内置词库、用户词库、快捷短语的
 *                编译结果保留，不计入也不清理
 * - clipboard    剪贴板条目内容（文本按 UTF-8 字节累加）+ filesDir/clipboard_images 图片文件；
 *                数据库文件本身（xime.db*，与导入词库元数据、快捷发送同库同表）不算在这里，
 *                而是并进 other，否则空历史也会显示非 0、增删快捷短语还会让数字乱跳；
 *                清除走 ClipboardManager 的剪贴板历史清空（保留快捷发送），
 *                并回收图片文件与数据库无引用的残留
 * - models       filesDir/models 已下载模型；清除后需重新下载
 * - schemas      rime 其余数据（方案/用户词库/自定义配置）+ market/builtin 里的内置快照，
 *                只统计不清除
 * - learning     filesDir/learning 本地学习库（词频 + 搭配），可单独清理；
 *                **不进一键清理**：它是长期积累出来的打字习惯，不该被「顺手清一下」带走
 *
 * 精简版已删除插件运行时与插件管理页，因此不再有「插件」类目；模型与方案安装包
 * 只在确实存在文件时列出，避免一屏「0 B」的无效行。
 * - other        filesDir 其余数据（用户配置索引、联想 ngram 缓存等），只统计
 */
object StorageStats {

    const val ID_CACHE = "cache"
    const val ID_LOGS = "logs"
    const val ID_LEARNING = "learning"
    const val ID_SCHEMA_CACHE = "schema_cache"
    const val ID_CLIPBOARD = "clipboard"
    const val ID_MODELS = "models"
    const val ID_SCHEMAS = "schemas"
    const val ID_MARKET_PACKAGES = "market_packages"
    const val ID_OTHER = "other"

    /** 统计类目（只读信息；清除能力见 [clearCategory]）。 */
    data class Category(
        val id: String,
        val title: String,
        val description: String,
        val sizeBytes: Long,
        /** 提供就地"清理"按钮 */
        val clearable: Boolean,
        /**
         * 是否参与「一键清理」。
         *
         * 与 [clearable] 分开：学习记录可以单项清，但一键清理不应带走（见类目说明）。
         */
        val clearAllEligible: Boolean = clearable,
    )

    // ── 路径 ──

    fun modelsDir(context: Context): File = File(context.filesDir, "models")
    fun rimeDir(context: Context): File = File(context.filesDir, "rime")
    fun rimeBuildDir(context: Context): File = File(context.filesDir, "rime/build")
    fun rimeLogsDir(context: Context): File = File(context.filesDir, "rime/logs")
    fun logsDir(context: Context): File = File(context.filesDir, "logs")
    fun learningDir(context: Context): File = File(context.filesDir, "learning")

    /** 方案市场下载包目录（与 rime/ 同级；builtin 子目录为内置方案包，不可清除）。 */
    fun marketDir(context: Context): File = File(context.filesDir, "market")
    /**
     * 剪贴板/词库元数据所在的 Room 库文件（含 WAL、SHM）。
     *
     * 必须用 [Context.getDatabasePath] 取真实路径：Room 的库在
     * `/data/data/<pkg>/databases/xime.db`，并不在 `files/` 下。早期这里按
     * `filesDir/databases` 拼路径，文件永远不存在，导致剪贴板类目只统计到图片、
     * 整库体积既没算进剪贴板也没算进「其他数据」，总占用一直是少的。
     */
    fun databaseFiles(context: Context): List<File> {
        val db = context.getDatabasePath("xime.db")
        return listOf(db, File(db.path + "-wal"), File(db.path + "-shm"))
            .filter { it.exists() }
    }

    // ── 统计 ──

    /** 递归统计目录大小；目录不存在返回 0。 */
    fun directorySize(dir: File?): Long {
        if (dir == null || !dir.exists()) return 0
        if (dir.isFile) return dir.length()
        return dir.listFiles()?.sumOf { directorySize(it) } ?: 0L
    }

    /** `market/` 的拆分：可清理的下载包 vs 内置快照（builtin 不参与清理）。 */
    internal data class MarketBreakdown(val clearableBytes: Long, val builtinBytes: Long)

    /**
     * 拆分 `market/`：内置快照（`builtin`）单独拎出来。
     *
     * `clearMarketPackages` 会跳过 builtin，所以它不能算进「已下载方案包」的
     * 可清理字节，否则数字永远清不干净；这部分归到「方案与词库」。
     */
    internal fun marketBreakdown(marketRoot: File, builtinId: String): MarketBreakdown {
        val builtinBytes = directorySize(File(marketRoot, builtinId))
        val clearable = (directorySize(marketRoot) - builtinBytes).coerceAtLeast(0L)
        return MarketBreakdown(clearable, builtinBytes)
    }

    /**
     * 一次遍历 filesDir，按一级子目录名汇总字节数。
     *
     * 早先是每个类目各走一遍（models/rime/market/clipboard_images/logs）+ 最后再整个
     * filesDir 走一遍算 otherSize，rime 这种大目录因此被重复扫两遍；改成单次遍历后
     * 打开存储空间页的 IO 从 6 遍降到 1 遍。
     */
    private fun scanTopLevel(root: File?): Map<String, Long> {
        if (root == null || !root.exists()) return emptyMap()
        val result = HashMap<String, Long>()
        val stack = ArrayDeque<Pair<File, String>>()
        root.listFiles()?.forEach { child ->
            if (child.isDirectory) stack.addLast(child to child.name)
            else result.merge(child.name, child.length(), Long::plus)
        }
        while (stack.isNotEmpty()) {
            val (dir, top) = stack.removeLast()
            dir.listFiles()?.forEach { child ->
                if (child.isDirectory) stack.addLast(child to top)
                else result.merge(top, child.length(), Long::plus)
            }
        }
        return result
    }

    /**
     * 剪贴板历史的内容字节：文本条目按 UTF-8 字节累加 + `files/clipboard_images` 图片文件。
     *
     * 必须按字节而不是 `LENGTH(text)`（字符数）：中文一字在 UTF-16 里算 2、在 UTF-8 占 3 字节，
     * 用字符数会让中文剪贴板统计偏小近一半。
     *
     * 早先是把整个 `xime.db`（含 -wal/-shm）算给剪贴板，于是出现三个错：
     * 空历史时数值不为 0（库结构页 + 导入词库/联想等其它表的基线）；
     * 快捷发送与剪贴板同一张表，增删快捷短语会让这个数字跟着涨；
     * sqlite 删行不缩文件，删了内容数值也不降。改成按内容统计后这三条都消失，
     * 数据库文件本身改由「其他数据」体现（清空时仍会 VACUUM 真正回收）。
     */
    private suspend fun clipboardContentBytes(context: Context, imagesSize: Long): Long {
        val textBytes = runCatching {
            XimeDatabase.getInstance(context).clipboardDao().clipboardTextBytes()
        }.getOrDefault(0L)
        return textBytes + imagesSize
    }

    /** 汇总各类目占用（IO 耗时，须在后台线程调用）。 */
    suspend fun collectCategories(context: Context): List<Category> {
        val filesBuckets = scanTopLevel(context.filesDir)
        val modelsSize = filesBuckets["models"] ?: 0L
        val rimeSize = filesBuckets["rime"] ?: 0L
        // 方案编译缓存只统计「能清且清了不影响使用」的部分：已停用方案、失效残留的
        // 产物 + rime/logs。已启用方案、内置词库、启用中的导入词库、快捷短语的编译结果
        // 属于正常使用内容，既不计入可清理，也不会被清理（见 clearSchemaCache）。
        val activeIds = activeBuildIds(context)
        val buildClearable = buildClearableFiles(rimeBuildDir(context), activeIds)
            .sumOf { directorySize(it) }
        val rimeLogsSize = directorySize(rimeLogsDir(context))
        val buildSize = buildClearable + rimeLogsSize
        // market/ 里除了用户下载的方案包，还可能留着旧模型的 builtin/ 快照：
        // 它是内置方案的一部分，清「已下载方案包」时刻意跳过，因此不能算进可清理，
        // 否则显示可清理却永远清不干净。这部分归到「方案与词库」。
        val market = marketBreakdown(marketDir(context), SchemeFiles.BUILTIN_PACKAGE_ID)
        val marketTotal = filesBuckets["market"] ?: 0L
        val marketBuiltinSize = market.builtinBytes
        val marketSize = market.clearableBytes
        val clipboardImagesSize = filesBuckets["clipboard_images"] ?: 0L
        val learningSize = filesBuckets["learning"] ?: 0L
        val clipboardSize = clipboardContentBytes(context, clipboardImagesSize)
        val logsSize = filesBuckets["logs"] ?: 0L
        // 缓存统计同样扣掉安装暂存：它清不掉，算进「可清理」就是虚假数字
        val installHoldSize = directorySize(SchemeFiles.installHoldDir(context))
        val cacheSize = (directorySize(context.cacheDir) - installHoldSize).coerceAtLeast(0L)
        // 数据库文件（xime.db + -wal/-shm）不再算给剪贴板，但仍占磁盘：
        // 归到「其他数据」，让总占用与实际占用对得上
        val databaseSize = databaseFiles(context).sumOf { it.length() }

        val accounted =
            modelsSize + rimeSize + marketTotal + clipboardImagesSize + logsSize + learningSize
        val otherSize = (filesBuckets.values.sum() - accounted + databaseSize).coerceAtLeast(0L)

        val categories = mutableListOf<Category>()
        // 模型与方案安装包只有部分人才有，0 字节时整行不出现，避免一屏「0 B」
        if (modelsSize > 0) {
            categories += Category(
                id = ID_MODELS,
                title = tr(R.string.s_lixianmoxing),
                description = tr(R.string.s_lianxiang_shouxie_yuyinshibiem_92b32),
                sizeBytes = modelsSize,
                clearable = true,
            )
        }
        categories += Category(
            id = ID_SCHEMA_CACHE,
            title = tr(R.string.s_fanganbianyihuancun),
            description = tr(R.string.s_shurufangandebianyichanwuyuriz_09c3d),
            sizeBytes = buildSize,
            clearable = true,
        )
        categories += Category(
            id = ID_SCHEMAS,
            title = tr(R.string.s_fanganyuciku),
            description = tr(R.string.s_yianzhuangfangan_yonghucikuyuz_4ff01),
            // rime 全量减去「可清理的编译缓存/日志」，剩下的就是方案、词库、快捷短语
            // 以及它们正在使用的编译产物；market/builtin 的内置快照也算方案资源
            sizeBytes = (rimeSize - buildSize + marketBuiltinSize).coerceAtLeast(0L),
            clearable = false,
        )
        // 已安装方案不依赖这份安装包，清掉只为回收空间
        if (marketSize > 0) {
            categories += Category(
                id = ID_MARKET_PACKAGES,
                title = tr(R.string.s_yixiazaifanganbao),
                description = tr(R.string.s_fanganshichangdeanzhuangbao_ne_dc374),
                sizeBytes = marketSize,
                clearable = true,
            )
        }
        categories += Category(
            id = ID_CLIPBOARD,
            title = tr(R.string.s_jiantiebanlishi),
            description = tr(R.string.s_bendijiantiebanwenziyutupianji_4f15c),
            sizeBytes = clipboardSize,
            clearable = true,
        )
        // 学习库只有用过一段时间才非 0，0 时不占一行（与模型/方案包一致）
        if (learningSize > 0) {
            categories += Category(
                id = ID_LEARNING,
                title = tr(R.string.s_bendixuexijilu),
                description = tr(R.string.s_zidongjiciyupeiduishunxuji_lu_7a1c3),
                sizeBytes = learningSize,
                clearable = true,
                // 单项可清，但不参与一键清理
                clearAllEligible = false,
            )
        }
        categories += Category(
            id = ID_LOGS,
            title = tr(R.string.s_rizhi),
            description = tr(R.string.s_yunxingrizhiwenjian_baoliudang_cea09),
            sizeBytes = logsSize,
            clearable = true,
        )
        categories += Category(
            id = ID_CACHE,
            title = tr(R.string.s_huancun),
            description = tr(R.string.s_tupianyulinshiwenjianhuancun_k_c74ad),
            sizeBytes = cacheSize,
            clearable = true,
        )
        categories += Category(
            id = ID_OTHER,
            title = tr(R.string.s_qitashuju),
            description = tr(R.string.s_yonghupeizhisuoyin_lianxiangci_d85b5),
            sizeBytes = otherSize,
            clearable = false,
        )
        return categories
    }

    fun totalSize(categories: List<Category>): Long = categories.sumOf { it.sizeBytes }

    /**
     * 「一键清理」能释放的合计字节：只累加 [Category.clearAllEligible] 的类目。
     *
     * 学习记录虽然可单项清理，但不计入：页面上的这个数字对应一键清理的预期收益，
     * 把学习记录算进来会变成「说能清 20 MB，实际只放了 6 MB」。
     */
    fun clearableSize(categories: List<Category>): Long =
        categories.sumOf { if (it.clearAllEligible) it.sizeBytes else 0L }

    // ── 清除 ──

    /**
     * 清除指定类目（IO 耗时，须在后台线程调用；剪贴板类目会等待引擎清空完成，
     * 以便调用方紧接着重新统计时能读到清理后的真实占用）。
     * @return 是否有内容被清理（空目录清理也返回 true，UI 不区分）
     */
    suspend fun clearCategory(context: Context, id: String): Boolean {
        return when (id) {
            ID_MODELS -> clearModels(context)
            ID_SCHEMA_CACHE -> clearSchemaCache(context)
            ID_CLIPBOARD -> {
                // 走引擎清空：保留快捷发送与置顶，回收图片文件与残留，并等待完成
                val manager = ClipboardManager.getInstance(context)
                manager.clearClipboardAndWait()
                // 删行不会让 sqlite 文件变小，压缩一把，否则页面上看到的占用几乎没变
                manager.compactDatabaseAfterClear()
                true
            }
            ID_LEARNING -> clearLearning(context)
            ID_LOGS -> clearLogs(context)
            // 缓存目录里还挂着方案安装的临时暂存处（cache/install-hold，正在装方案时
            // 保存着用户 overlay，删了会丢用户数据），清理时跳过它
            ID_CACHE -> deleteContents(
                dir = context.cacheDir,
                skip = setOf(SchemeFiles.installHoldDir(context).name),
            )
            ID_MARKET_PACKAGES -> clearMarketPackages(context)
            else -> false
        }
    }

    /**
     * 清除非内置的已下载方案包（与方案管理页"删除已下载"同语义）：
     * 已安装方案不受影响；builtin 目录是内置方案包（系统依赖），必须保留。
     * 逐个走 deleteSchemeArchive 以同步清理本地版本记录。
     */
    private fun clearMarketPackages(context: Context): Boolean {
        var ok = true
        marketDir(context).listFiles()?.forEach { pkg ->
            if (pkg.name == SchemeFiles.BUILTIN_PACKAGE_ID) return@forEach
            if (!SchemaManager.deleteSchemeArchive(context, pkg.name)) ok = false
        }
        return ok
    }

    /**
     * 清空本地学习库（词频 + 搭配）。
     *
     * 走 [WordLearningStore.clearAll]：它会同时清内存实例与磁盘文件，并作废在途落盘，
     * 避免这里删完文件、那边的写盘把旧数据又写回来。
     */
    private fun clearLearning(context: Context): Boolean = runCatching {
        WordLearningStore.clearAll(learningDir(context))
        true
    }.getOrDefault(false)

    private fun clearModels(context: Context): Boolean {
        var ok = true
        // 模型目录整体清空（模型只来自用户手动放入 files/models/<id>/，无清单需要逐项处理）
        modelsDir(context).listFiles()?.forEach { dir ->
            if (!dir.deleteRecursively()) ok = false
        }
        return ok
    }

    /**
     * 清理方案编译缓存：只删「已停用/失效残留」的产物，正常使用的内容一律保留。
     *
     * 保留：已启用方案的 `<id>.` 前缀产物、内置词库（rime 下与 .dict.yaml 同名的产物）、
     * 启用中的导入词库、快捷短语（`custom_phrase*.txt` 同名产物）。
     * 删除：已停用方案/词库的产物、方案或词库已被卸载后留下的孤儿产物，以及 rime/logs。
     *
     * 之所以不整体清空：导入词库的编译表既是「词库管理」页判定「已编译」的依据
     * （删了会显示未编译，用户以为坏了），重建又要整本重编，大词库几分钟且可能内存不足。
     */
    private suspend fun clearSchemaCache(context: Context): Boolean {
        val activeIds = activeBuildIds(context)
        var ok = true
        buildClearableFiles(rimeBuildDir(context), activeIds).forEach { file ->
            if (!file.deleteRecursively()) ok = false
        }
        return deleteContents(rimeLogsDir(context)) && ok
    }

    /**
     * build/ 中属于「正常使用」的 id 集合，按 `<id>.` 前缀匹配产物。
     * 覆盖：已启用方案、内置词典（非导入词库的 `*.dict.yaml`）、启用中的导入词库、快捷短语。
     */
    private suspend fun activeBuildIds(context: Context): Set<String> {
        val rimeDir = rimeDir(context)
        val ids = mutableSetOf<String>()
        runCatching { SchemaManager.getEnabledSchemas(context) }
            .getOrDefault(emptyList())
            .forEach { ids += it }
        val imported = runCatching { ImportedDictManager.list(context) }
            .getOrDefault(emptyList())
        val importedIds = imported.map { it.id }.toSet()
        imported.filter { it.enabled && it.attachedSchemas.isNotEmpty() }
            .forEach { ids += it.id }
        rimeDir.listFiles()?.forEach { file ->
            val name = file.name
            when {
                name.endsWith(".dict.yaml") -> {
                    val id = name.removeSuffix(".dict.yaml")
                    // 导入词库按记录里的启用状态决定；内置词典始终算正常使用
                    if (id !in importedIds) ids += id
                }
                name.startsWith("custom_phrase") && name.endsWith(".txt") -> {
                    ids += name.removeSuffix(".txt")
                }
            }
        }
        return ids
    }

    /** build/ 下不属于任何活跃 id 的文件（可清理：停用方案、孤儿产物）。 */
    private fun buildClearableFiles(buildDir: File, activeIds: Set<String>): List<File> {
        val files = buildDir.listFiles() ?: return emptyList()
        if (activeIds.isEmpty()) return files.toList()
        return files.filter { file ->
            activeIds.none { id -> file.name.startsWith("$id.") }
        }
    }

    private fun clearLogs(context: Context): Boolean {
        // 正在写的文件被 FileLogger 持有句柄：删掉既不会释放空间，新日志也会丢。
        // 优先问 FileLogger 要真实文件（跨零点时文件名已换成新日期，不能靠日期推算）。
        val today = SimpleDateFormat("yyyyMMdd", Locale.getDefault()).format(Date())
        val keep = buildSet {
            add("kime_$today.log")
            FileLogger.currentLogFile()?.name?.let { add(it) }
        }
        val dir = logsDir(context)
        var ok = true
        dir.listFiles()?.forEach { f ->
            if (f.name !in keep && !f.delete()) ok = false
        }
        FileLogger.i("StorageStats", "Logs cleared (kept: ${keep.joinToString()})")
        return ok
    }

    /** 清空目录内容（保留目录本身），返回是否全部成功。 */
    private fun deleteContents(dir: File, skip: Set<String> = emptySet()): Boolean {
        if (!dir.exists()) return true
        var ok = true
        dir.listFiles()?.forEach { f ->
            if (f.name in skip) return@forEach
            if (!f.deleteRecursively()) ok = false
        }
        return ok
    }
}
