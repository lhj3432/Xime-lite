package com.kingzcheung.xime.dictionary

import android.content.Context
import android.util.Log
import com.kingzcheung.xime.R
import com.kingzcheung.xime.i18n.tr
import com.kingzcheung.xime.scheme.SchemeDeployer
import com.kingzcheung.xime.scheme.SchemeFiles
import com.kingzcheung.xime.lexicon.LexiconCodeSystem
import com.kingzcheung.xime.lexicon.LexiconEntry
import com.kingzcheung.xime.lexicon.LexiconEntrySink
import com.kingzcheung.xime.lexicon.LexiconFormats
import com.kingzcheung.xime.lexicon.LexiconStreamResult
import com.kingzcheung.xime.data.db.ImportedLexiconDao
import com.kingzcheung.xime.data.db.ImportedLexiconEntity
import com.kingzcheung.xime.data.db.XimeDatabase
import com.kingzcheung.xime.lexicon.ParsedLexicon
import com.kingzcheung.xime.settings.DictEntry
import com.kingzcheung.xime.settings.SchemaManager
import com.kingzcheung.xime.util.FileLogger
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random

/**
 * 导入词库：把外部词库转换成派生 `.dict.yaml`，再通过
 * `<方案>.custom.yaml` 的 `translator/packs` 挂到方案上。
 *
 * 不改用户已有的 `.dict.yaml` / `.schema.yaml`，也不写 userdb/leveldb。
 * 具体格式由 [LexiconFormats] 里的解析器负责；本类只处理「统一词条模型 -> 派生词典 -> packs」。
 */
object ImportedDictManager {

    private const val TAG = "ImportedDict"

    private const val PACK_PREFIX = "xime_import_"
    private const val MANIFEST_DIR = "imported_dicts"
    private const val MANIFEST_FILE = "manifest.json"
    private const val BLOCK_START = "# >>> xime-imported-dicts"
    private const val BLOCK_END = "# <<< xime-imported-dicts"

    /**
     * 正在进行中（尚未写库）的词库记录。
     *
     * 导入/改挂/启用都是「先按新清单写 custom.yaml，再部署，最后落库」，
     * 而 [SchemeDeployer.deploy] 会调 [ensureCanonicalPacks] 按**库里的**记录重写
     * packs 托管块——不把待落库的记录并进去，刚写好的新词库会被当场抹掉：
     * 第二个词库开始报「table missing after deploy」，编不出表。
     */
    private val pendingRecords = AtomicReference<List<ImportedDict>?>(null)

    /** 库里的记录 + 待落库记录（同 id 以 pending 为准，其余按 pending 顺序排在前面）。 */
    internal fun mergePendingRecords(
        stored: List<ImportedDict>,
        pending: List<ImportedDict>?,
    ): List<ImportedDict> {
        if (pending.isNullOrEmpty()) return stored
        val pendingIds = pending.map { it.id }.toSet()
        return pending + stored.filterNot { it.id in pendingIds }
    }

    private inline fun <T> withPendingRecords(
        records: List<ImportedDict>,
        block: () -> T,
    ): T {
        val previous = pendingRecords.get()
        pendingRecords.set(records)
        try {
            return block()
        } finally {
            pendingRecords.set(previous)
        }
    }

    @Serializable
    data class ImportedDict(
        val id: String,
        val displayName: String,
        val entryCount: Int,
        val attachedSchemas: List<String> = emptyList(),
        val namespaces: Map<String, String> = emptyMap(),
        val createdAt: Long = 0L,
        /** 解析器格式 id。 */
        val formatId: String = "",
        /** 解析器格式名（如「搜狗细胞词库」），仅用于展示。 */
        val formatName: String = "",
        /** 用户选择的原文件名。 */
        val sourceName: String = "",
        /** [ParsedLexicon.codeSystem] 的名字，仅用于展示。 */
        val codeSystem: String = "PINYIN",
        /** 停用后保留文件和记录，只从 packs 托管块里摘掉。 */
        val enabled: Boolean = true,
    )

    @Serializable
    private data class Manifest(val items: List<ImportedDict> = emptyList())

    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
    }

    data class SchemeOption(val id: String, val name: String)

    /** 可挂拼音词库的已启用方案；用户必须自己选，不能自动决定。 */
    fun compatiblePinyinSchemes(context: Context): List<SchemeOption> =
        SchemaManager.getEnabledSchemas(context)
            .filter { isPinyinScheme(context, it) }
            .map { schemaId ->
                SchemeOption(
                    id = schemaId,
                    name = SchemaManager.getSchemaDisplayName(context, schemaId) ?: schemaId,
                )
            }

    /**
     * 导入一本已解析的词库，挂到用户明确选择的方案上。
     *
     * 交互式导入要求 [schemeIds] 非空：多方案场景下 app 不能替用户决定。
     * 网页 / URL 等非交互入口传 [allowUnbound] = true，先入库不挂载，等用户到
     * 「词库管理」里选方案。
     */
    suspend fun importLexicon(
        context: Context,
        parsed: ParsedLexicon,
        sourceName: String,
        schemeIds: List<String>,
        allowUnbound: Boolean = false,
    ): Result<ImportedDict> = runCatching {
        if (parsed.entries.isEmpty()) {
            throw IOException(tr(R.string.s_ciku_wuneirong))
        }
        if (parsed.codeSystem != LexiconCodeSystem.PINYIN) {
            throw IOException(
                tr(R.string.s_ciku_geshibuzhichi, LexiconFormats.supportedDescription())
            )
        }
        val selected = schemeIds.distinct()
        if (selected.isEmpty() && !allowUnbound) {
            throw IOException(tr(R.string.s_ciku_xuanzefangan))
        }
        val namespaces = if (selected.isEmpty()) emptyMap() else resolveNamespaces(context, selected)

        Log.i(TAG, "import ${parsed.formatId}: entries=${parsed.entries.size}, " +
            "schemes=$selected")
        importEntries(
            context = context,
            sourceName = sourceName,
            schemeIds = selected,
            namespaces = namespaces,
            writeContent = { file, id ->
                writeDictYaml(file, id, parsed.entries, sourceName)
                ContentStats(
                    entryCount = parsed.entries.size,
                    formatId = parsed.formatId,
                    formatName = parsed.formatName,
                    codeSystem = parsed.codeSystem,
                )
            },
        )
    }

    /**
     * 边解析边导入：解析器把词条逐条写进派生词典，全程不保留整库词条。
     *
     * 大词库（如 Fcitx5/libime 的 `.dict`，几十万到上百万条）在 256 MB 堆上
     * 一次性 map 成 [DictEntry] 列表必然 OOM，所以导入入口走这里而不是
     * [importLexicon]。失败时派生词典会删掉，不留下半成品。
     *
     * @param writeEntries 打开写者后由调用方驱动解析；返回值里的条数用于记录与提示。
     */
    suspend fun importLexiconStream(
        context: Context,
        sourceName: String,
        schemeIds: List<String>,
        allowUnbound: Boolean = false,
        writeEntries: (LexiconWriter) -> LexiconStreamResult,
    ): Result<ImportedDict> = runCatching {
        val selected = schemeIds.distinct()
        if (selected.isEmpty() && !allowUnbound) {
            throw IOException(tr(R.string.s_ciku_xuanzefangan))
        }
        val namespaces = if (selected.isEmpty()) emptyMap() else resolveNamespaces(context, selected)

        importEntries(
            context = context,
            sourceName = sourceName,
            schemeIds = selected,
            namespaces = namespaces,
            writeContent = { file, id ->
                val stats = file.bufferedWriter(Charsets.UTF_8).use { writer ->
                    writeDictHeader(writer, id, sourceName)
                    writeEntries(LexiconWriter(writer))
                }
                Log.i(TAG, "stream ${stats.formatId}: entries=${stats.entryCount}, schemes=$selected")
                ContentStats(
                    entryCount = stats.entryCount,
                    formatId = stats.formatId,
                    formatName = stats.formatName,
                    codeSystem = stats.codeSystem,
                    skipped = stats.skipped,
                    duplicates = stats.duplicates,
                )
            },
        )
    }

    /** 词条逐条写入派生词典；实现 [LexiconEntrySink]，可直接交给解析器。 */
    class LexiconWriter internal constructor(private val out: Appendable) : LexiconEntrySink {

        var count: Int = 0
            private set

        override fun accept(entry: LexiconEntry) {
            out.append(entry.word).append('\t').append(entry.code)
            out.append('\t').append(entry.weight.toString())
            out.append('\n')
            count++
        }
    }

    /** 派生词典写完后回填给记录/提示的统计。 */
    internal data class ContentStats(
        val entryCount: Int,
        val formatId: String,
        val formatName: String,
        val codeSystem: LexiconCodeSystem,
        val skipped: Int = 0,
        val duplicates: Int = 0,
    )

    /**
     * 方案包安装/切换后对齐绑定。
     *
     * 派生词典作为用户数据跨包保留；记录里已不存在的方案从绑定中摘掉，
     * 失去全部方案的记录保留为「未挂载」，等用户重新选方案（不删用户导入的词库）。
     * 同时重写各方案 `.custom.yaml` 的 packs 托管块——包内容重建会丢掉旧 custom.yaml。
     */
    suspend fun reconcileAfterPackageChange(context: Context): Result<Unit> = runCatching {
        val rimeDir = SchemaManager.getRimeDir(context)
        val existing = SchemeFiles.installedSchemaIds(rimeDir).toSet()
        val all = list(context)
        val updated = ArrayList<ImportedDict>(all.size)
        var changed = false
        for (record in all) {
            val keep = record.attachedSchemas.filter { it in existing }
            val next = if (keep.size == record.attachedSchemas.size) {
                record
            } else {
                changed = true
                record.copy(
                    attachedSchemas = keep,
                    namespaces = record.namespaces.filterKeys { it in keep },
                    enabled = record.enabled && keep.isNotEmpty(),
                )
            }
            updated += next
        }
        if (changed) {
            val dao = dao(context)
            updated.forEach { dao.upsert(it.toEntity()) }
            FileLogger.i(TAG, "reconciled imported lexicons after package change")
        }
        val schemes = updated.flatMap { it.attachedSchemas }.distinct()
        if (schemes.isNotEmpty()) {
            applyPacksForSchemes(context, schemes, updated)
        }
    }

    /** 删除一本导入词库：摘掉 packs、删派生词典、部署、更新清单。 */
    suspend fun delete(context: Context, id: String): Result<Unit> = runCatching {
        val all = list(context)
        val record = all.firstOrNull { it.id == id }
            ?: throw IOException("词库记录不存在")
        val remaining = all.filter { it.id != id }
        val backups = applyPacksForSchemes(
            context = context,
            schemeIds = record.attachedSchemas,
            records = remaining,
            namespaceHints = record.namespaces,
        )
        val rimeDir = SchemaManager.getRimeDir(context)
        val dictFile = File(rimeDir, "${record.id}.dict.yaml")
        val backupFile = File(context.cacheDir, "${record.id}.dict.yaml.bak")
        val hadDict = dictFile.isFile
        try {
            if (hadDict) {
                dictFile.copyTo(backupFile, overwrite = true)
                dictFile.delete()
            }
            withPendingRecords(remaining) { SchemeDeployer.deploy(context) }
            File(rimeDir, "build/${record.id}.table.bin").delete()
            dao(context).delete(record.id)
        } catch (e: Exception) {
            if (hadDict) backupFile.copyTo(dictFile, overwrite = true)
            restorePacks(backups)
            backupFile.delete()
            throw e
        }
        backupFile.delete()
    }

    /** 启用/停用：停用只摘 packs，保留派生词典和记录。 */
    suspend fun setEnabled(context: Context, id: String, enabled: Boolean): Result<Unit> = runCatching {
        val all = list(context)
        val index = all.indexOfFirst { it.id == id }
        if (index < 0) throw IOException("词库记录不存在")
        if (all[index].attachedSchemas.isEmpty()) {
            throw IOException(tr(R.string.s_ciku_xuanzefangan))
        }
        val updated = all.toMutableList()
        updated[index] = all[index].copy(enabled = enabled)
        val record = updated[index]
        val backups = applyPacksForSchemes(
            context = context,
            schemeIds = record.attachedSchemas,
            records = updated,
            namespaceHints = record.namespaces,
        )
        try {
            withPendingRecords(updated) { SchemeDeployer.deploy(context) }
            if (enabled) {
                val table = File(SchemaManager.getRimeDir(context), "build/${record.id}.table.bin")
                if (!table.isFile) throw IOException(tr(R.string.s_ciku_meiyouchanwu, record.id))
            }
            dao(context).setEnabled(record.id, enabled)
        } catch (e: Exception) {
            restorePacks(backups)
            runCatching { SchemeDeployer.deploy(context) }
            throw e
        }
    }

    private data class CustomBackup(val file: File, val original: String?)

    /** 按期望的清单重写各方案的 packs 托管块；返回原文件内容用于回滚。 */
    private fun applyPacksForSchemes(
        context: Context,
        schemeIds: Collection<String>,
        records: List<ImportedDict>,
        namespaceHints: Map<String, String> = emptyMap(),
    ): List<CustomBackup> {
        val rimeDir = SchemaManager.getRimeDir(context)
        val backups = mutableListOf<CustomBackup>()
        try {
            for (schemeId in schemeIds.distinct()) {
                val namespace = namespaceHints[schemeId]
                    ?: records.firstOrNull { schemeId in it.attachedSchemas }
                        ?.namespaces?.get(schemeId)
                    ?: "translator"
                val custom = File(rimeDir, "$schemeId.custom.yaml")
                val original = if (custom.isFile) custom.readText(Charsets.UTF_8) else null
                val packs = records
                    .filter {
                        it.enabled && schemeId in it.attachedSchemas &&
                            (it.namespaces[schemeId] ?: "translator") == namespace
                    }
                    .map { it.id }

                // 方案原文件里声明的 packs 可能指向不存在的词典（如 pinyin_simp 的
                // user_simp）。这种悬空项排在最前会让 librime 的 pack 循环丢掉
                // syllabary，导致后面导入词库编出 0 条目表甚至干脆不落盘；
                // 不碰原 schema，在 custom.yaml 里改成显式覆盖 packs，只保留有源文件的那几项。
                val schemaFile = File(rimeDir, "$schemeId.schema.yaml")
                val declared = if (schemaFile.isFile) {
                    parsePacks(schemaFile.readText(Charsets.UTF_8), namespace)
                } else {
                    emptyList()
                }
                val validDeclared = declared.filter { hasPackSource(rimeDir, it) }
                // custom.yaml 里已有的（用户自己加或旧版本留下的）项也要留住，
                // 但同样必须过滤掉没有源文件/预编译表的项。
                val existingCustom = original
                    ?.let { packsInCustom(it, namespace) }
                    // app 自己导入的项由 records 决定（停用/删除要能真正摘掉），
                    // 从文件里读到的不作数。
                    ?.filter { !it.startsWith(PACK_PREFIX) }
                    ?.filter { hasPackSource(rimeDir, it) }
                    ?: emptyList()
                val imported = packs.filter { hasPackSource(rimeDir, it) }

                // 九键方案的个人词库 pack（user_<方案>）由 librime-t9 模块专管：
                // 它会在部署前检查 custom.yaml 的 translator/packs，只要首项不是
                // user_ 开头的合法名，就会删掉整段 packs 并改写成只剩 user_xxx ——
                // 导入词库的 pack 因此丢失，编译不出 .table.bin。这里主动把
                // user_<方案> 放到首位，让模块判定为「合法保留」。
                val t9Pack = if (isT9LikeSchema(rimeDir, schemeId)) {
                    ensurePackDictStub(rimeDir, t9UserPackName(schemeId))
                    t9UserPackName(schemeId)
                } else {
                    null
                }
                val finalPacks = (listOfNotNull(t9Pack) + validDeclared + existingCustom + imported)
                    .distinct()

                if (original == null && finalPacks.isEmpty()) continue
                backups += CustomBackup(custom, original)
                custom.parentFile?.mkdirs()
                custom.writeText(
                    upsertManagedPackBlock(
                        original ?: "",
                        namespace,
                        finalPacks,
                        replacePacks = true,
                    ),
                    Charsets.UTF_8,
                )
            }
        } catch (e: Exception) {
            restorePacks(backups)
            throw e
        }
        return backups
    }

    private fun restorePacks(backups: List<CustomBackup>) {
        for (backup in backups) {
            val original = backup.original
            if (original == null) {
                backup.file.delete()
            } else {
                backup.file.writeText(original, Charsets.UTF_8)
            }
        }
    }

    /** pack 有可编译的来源：源词典或已编译好的表，二者有其一时 librime 不会跳过。 */
    private fun hasPackSource(rimeDir: File, packName: String): Boolean =
        File(rimeDir, "$packName.dict.yaml").isFile ||
            File(rimeDir, "$packName.table.bin").isFile ||
            File(rimeDir, "build/$packName.table.bin").isFile

    /** 与 librime-t9 模块同口径判定九键方案：id 含 t9，或 schema_id 字段含 t9。 */
    internal fun isT9LikeSchema(rimeDir: File, schemeId: String): Boolean {
        if (schemeId.lowercase().contains("t9")) return true
        val schemaFile = File(rimeDir, "$schemeId.schema.yaml")
        val text = runCatching { schemaFile.readText(Charsets.UTF_8) }.getOrNull() ?: return false
        val line = text.lineSequence().firstOrNull {
            it.trimStart().removePrefix("\"").startsWith("schema_id:")
        } ?: return false
        return line.substringAfter("schema_id:").lowercase().contains("t9")
    }

    /** 与 librime-t9 模块完全一致的个人词库名：`user_` + 仅保留字母数字下划线。 */
    internal fun t9UserPackName(schemeId: String): String =
        "user_" + schemeId.replace(Regex("[^A-Za-z0-9_]"), "_")

    /** 补齐个人词库源文件（空表头），否则 librime 会把该 pack 判为缺失。 */
    internal fun ensurePackDictStub(rimeDir: File, packName: String): File {
        val file = File(rimeDir, "$packName.dict.yaml")
        if (!file.isFile) {
            file.parentFile?.mkdirs()
            file.writeText(
                "# Rime dict\n---\nname: $packName\nversion: '1.0'\n" +
                    "sort: original\nuse_preset_vocabulary: false\n...\n",
                Charsets.UTF_8,
            )
        }
        return file
    }

    /**
     * 部署前把各方案的 packs 块规范成单一 `translator/packs` 列表（幂等）。
     *
     * 覆盖三种历史遗留：
     * 1. 旧版本写的 `translator/packs/+` 追加块——librime-t9 模块会把它当成畸形
     *    并删掉整段，九键导入的 pack 因此丢失；
     * 2. 模块删改后残留的孤立 `- xime_import_xxx` 行，会让 custom.yaml 变成非法
     *    YAML，连带丢掉 t9_processor 等补丁；
     * 3. 指向不存在词典的悬空 pack，会让后续 pack 全部编不出表。
     */
    suspend fun ensureCanonicalPacks(context: Context) {
        val rimeDir = SchemaManager.getRimeDir(context)
        val records = mergePendingRecords(list(context), pendingRecords.get())
        val schemes = LinkedHashSet<String>()
        records.forEach { schemes += it.attachedSchemas }
        // 九键方案即使没有导入词库也要过一次，修复被模块改坏的文件。
        SchemeFiles.installedSchemaIds(rimeDir)
            .filter { isT9LikeSchema(rimeDir, it) }
            .forEach { schemes += it }
        if (schemes.isEmpty()) return
        runCatching {
            applyPacksForSchemes(context, schemes, records)
        }.onFailure { FileLogger.w(TAG, "canonicalize packs failed: ${it.message}") }
    }

    /** 已导入的词库（Room 元数据 + 文件索引）。 */
    suspend fun list(context: Context): List<ImportedDict> {
        ensureLegacyMigrated(context)
        val dao = dao(context)
        return dao.getAll().map { entity ->
            val (schemas, namespaces) = decodeSchemes(entity.schemes)
            ImportedDict(
                id = entity.id,
                displayName = entity.displayName,
                entryCount = entity.entryCount,
                attachedSchemas = schemas,
                namespaces = namespaces,
                createdAt = entity.createdAt,
                formatId = entity.formatId,
                formatName = entity.formatName,
                sourceName = entity.sourceName,
                codeSystem = entity.codeSystem,
                enabled = entity.enabled,
            )
        }
    }

    internal fun buildDictYaml(
        id: String,
        entries: List<DictEntry>,
        sourceName: String = "",
    ): String {
        require(id.matches(Regex("[A-Za-z0-9_-]+"))) { "非法词库名：$id" }
        val sb = StringBuilder()
        sb.append("# Rime dictionary\n")
        sb.append("# encoding: utf-8\n")
        sourceName.trim().takeIf { it.isNotEmpty() }?.let {
            sb.append("# imported from: ").append(it.replace('\n', ' ').replace('\r', ' ')).append('\n')
        }
        sb.append("---\n")
        sb.append("name: ").append(id).append('\n')
        sb.append("version: \"1\"\n")
        sb.append("sort: by_weight\n")
        sb.append("use_preset_vocabulary: false\n")
        sb.append("...\n")
        for (entry in entries) {
            sb.append(entry.word).append('\t').append(entry.code)
            entry.weight?.let { sb.append('\t').append(it) }
            sb.append('\n')
        }
        return sb.toString()
    }

    /** 流式写派生词典，避免大词库在内存里再拼一份完整文本。 */
    internal fun writeDictYaml(
        file: File,
        id: String,
        entries: List<LexiconEntry>,
        sourceName: String = "",
    ) {
        file.bufferedWriter(Charsets.UTF_8).use { writer ->
            writeDictHeader(writer, id, sourceName)
            for (entry in entries) {
                writer.append(entry.word).append('\t').append(entry.code)
                writer.append('\t').append(entry.weight.toString())
                writer.append('\n')
            }
        }
    }

    private fun writeDictYamlLegacy(
        file: File,
        id: String,
        entries: List<DictEntry>,
        sourceName: String = "",
    ) {
        file.bufferedWriter(Charsets.UTF_8).use { writer ->
            writeDictHeader(writer, id, sourceName)
            for (entry in entries) {
                writer.append(entry.word).append('\t').append(entry.code)
                entry.weight?.let { writer.append('\t').append(it.toString()) }
                writer.append('\n')
            }
        }
    }

    /** 派生词典的固定头部；[id] 同时校验防止路径注入。 */
    private fun writeDictHeader(writer: Appendable, id: String, sourceName: String) {
        require(id.matches(Regex("[A-Za-z0-9_-]+"))) { "非法词库名：$id" }
        writer.append("# Rime dictionary\n")
        writer.append("# encoding: utf-8\n")
        sourceName.trim().takeIf { it.isNotEmpty() }?.let {
            writer.append("# imported from: ")
                .append(it.replace('\n', ' ').replace('\r', ' '))
                .append('\n')
        }
        writer.append("---\n")
        writer.append("name: ").append(id).append('\n')
        writer.append("version: \"1\"\n")
        writer.append("sort: by_weight\n")
        writer.append("use_preset_vocabulary: false\n")
        writer.append("...\n")
    }

    /**
     * 写入/替换 app 托管的 packs 块。保留 custom.yaml 里用户自己的内容。
     * [packNames] 为空时只移除托管块。
     *
     * 这里独占 `<namespace>/packs` 这个键：先摘掉所有历史写法
     * （`packs`、`packs/+`、块列表、行内列表、以及模块删改后残留的孤立列表项），
     * 再写一份唯一的显式列表。否则 custom.yaml 会出现重复键或非法 YAML，
     * 整个文件被 Rime 丢弃，导入的 pack 就不会被编译。
     */
    internal fun upsertManagedPackBlock(
        original: String,
        namespace: String,
        packNames: List<String>,
        /** true = [packNames] 即最终列表；false = 追加到文件里已有的项。 */
        replacePacks: Boolean = false,
    ): String {
        val without = removeManagedBlock(original)
        val stripped = stripPacksDeclarations(without, namespace)
        val merged = if (replacePacks) {
            packNames
        } else {
            packNames + stripped.names
        }.distinct()
        val cleaned = dropOrphanPackLines(stripped.text).trimEnd()
        if (merged.isEmpty()) {
            return cleanupPatchTail(cleaned)
        }
        merged.forEach {
            require(it.matches(Regex("[A-Za-z0-9_-]+"))) { "非法 packs 项：$it" }
        }

        // 必须写成**行内列表**（`"translator/packs": ["a", "b"]`），不能写成块列表。
        // librime-t9 在部署前会解析 custom.yaml 的这一行判断 packs 是否合法：
        // 它只认同一行里 [] 包裹的写法，块列表（值在下一行）会被判成畸形，
        // 于是删掉键行、留下悬空的 `- 名字` 行——custom.yaml 直接变成非法 YAML，
        // 导入词库的 pack 编不出表。九键方案因此「只挂九键时导入失败」。
        val key = "\"$namespace/packs\""
        val inline = merged.joinToString(", ") { "\"$it\"" }
        val block = buildString {
            append("  ").append(BLOCK_START).append('\n')
            append("  ").append(key).append(": [").append(inline).append("]\n")
            append("  ").append(BLOCK_END)
        }

        if (cleaned.isBlank()) return "patch:\n$block\n"

        val inlineEmpty = Regex("(?m)^patch:[ \\t]*\\{[ \\t]*\\}[ \\t]*$")
        val base = if (inlineEmpty.containsMatchIn(cleaned)) {
            inlineEmpty.replaceFirst(cleaned, "patch:")
        } else {
            cleaned
        }
        val patchLine = Regex("(?m)^patch:[ \\t]*(?:#.*)?$").find(base)
            ?: return "$base\n\npatch:\n$block\n"
        val insertAt = patchLine.range.last + 1
        return base.substring(0, insertAt) + "\n" + block + base.substring(insertAt) + "\n"
    }

    /** `patch:` 下面已无内容时收尾，避免留下悬空的空映射。 */
    private fun cleanupPatchTail(text: String): String =
        if (text.isBlank()) "" else "$text\n"

    internal data class PackStrip(val text: String, val names: List<String>)

    /** 摘掉 custom.yaml 里所有 `<namespace>/packs` 声明，收集其中的词库名。 */
    internal fun stripPacksDeclarations(text: String, namespace: String): PackStrip {
        if (text.isBlank()) return PackStrip("", emptyList())
        val lines = text.lines().toMutableList()
        val names = ArrayList<String>()
        val drop = BooleanArray(lines.size)
        val keyRegex = Regex(
            "^[ \\t]*\"?${Regex.escape(namespace)}/packs(?:/\\+)?\"?[ \\t]*:(.*)$"
        )
        for (i in lines.indices) {
            val match = keyRegex.find(lines[i]) ?: continue
            drop[i] = true
            val value = match.groupValues[1].substringBefore('#').trim()
            if (value.startsWith("[")) {
                val inner = value.removePrefix("[").substringBefore("]")
                inner.split(',').forEach { token ->
                    token.trim().trim('"', '\'').takeIf { it.isNotEmpty() }?.let { names += it }
                }
            } else if (value.isNotEmpty()) {
                value.trim('"', '\'').takeIf { it.isNotEmpty() }?.let { names += it }
            } else {
                // 块列表：吃掉紧随其后的 `- 名字` 行（含空行后的续行）。
                var j = i + 1
                while (j < lines.size) {
                    val trimmed = lines[j].trim()
                    if (trimmed.isEmpty()) {
                        j++
                        continue
                    }
                    if (!trimmed.startsWith("- ")) break
                    trimmed.removePrefix("- ").trim().trim('"', '\'')
                        .takeIf { it.isNotEmpty() }?.let { names += it }
                    drop[j] = true
                    j++
                }
            }
        }
        // 模块删掉 key 行后留下的孤立 app 词库列表项（形如 `- xime_import_xxx`），
        // 不摘掉会让整个 custom.yaml 变成非法 YAML。
        val orphanRegex = Regex("^[ \\t]*-[ \\t]+${Regex.escape(PACK_PREFIX)}[A-Za-z0-9_-]+[ \\t]*$")
        for (i in lines.indices) {
            if (!drop[i] && orphanRegex.matches(lines[i])) drop[i] = true
        }
        val kept = ArrayList<String>(lines.size)
        for (i in lines.indices) if (!drop[i]) kept += lines[i]
        val result = kept.joinToString("\n")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trimEnd()
        return PackStrip(result, names.distinct())
    }

    /** 只读取 custom.yaml 里声明的词库名，不改内容。 */
    internal fun packsInCustom(text: String, namespace: String): List<String> =
        stripPacksDeclarations(text, namespace).names

    /**
     * 摘掉「键行已被删掉、只剩列表项」的残留行。
     *
     * librime-t9 修复畸形 packs 时只删含 `translator/packs` 的键行，序列项会留在
     * `patch:` 下（`- user_t9_pinyin`、`- xime_import_xxx`），整份 custom.yaml 因此
     * 不是合法 YAML。这里把这类孤儿项一并清掉，导入/部署时能自愈。
     */
    internal fun dropOrphanPackLines(text: String): String {
        if (text.isBlank()) return text
        val orphan = Regex(
            "^[ \\t]*-[ \\t]+(?:${Regex.escape(PACK_PREFIX)}|user_)[A-Za-z0-9_-]+[ \\t]*$"
        )
        val kept = text.lines().filterNot { orphan.matches(it) }
        return kept.joinToString("\n")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trimEnd()
    }

    internal fun removeManagedBlock(text: String): String {
        val pattern = Regex(
            "(?ms)^[ \\t]*${Regex.escape(BLOCK_START)}.*?^[ \\t]*${Regex.escape(BLOCK_END)}[ \\t]*\\r?\\n?"
        )
        return pattern.replace(text, "")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trimEnd()
    }

    /**
     * 读取 schema 顶层的 `<namespace>/packs` 列表（纯文本解析，不引入完整 YAML 解析，
     * 也避免兼容 `__include`/锚点等 Rime 扩展写法）。
     */
    internal fun parsePacks(schemaText: String, namespace: String): List<String> {
        val result = ArrayList<String>()
        var inSection = false
        var inPacks = false
        for (raw in schemaText.lineSequence()) {
            val line = raw.substringBefore('#').trimEnd()
            if (line.isBlank()) continue
            val indent = line.length - line.trimStart().length
            val trimmed = line.trim()
            if (!inSection) {
                if (indent == 0 && trimmed == "$namespace:") inSection = true
                continue
            }
            if (indent == 0) break
            if (!inPacks) {
                if (indent == 2 && trimmed == "packs:") inPacks = true
                continue
            }
            if (trimmed.startsWith("- ")) {
                val name = trimmed.removePrefix("- ").trim().trim('"', '\'')
                if (name.isNotEmpty()) result += name
            } else if (indent <= 2) {
                inPacks = false
            }
        }
        return result
    }

    internal data class TranslatorInfo(val component: String, val namespace: String)

    /** 从 schema 的 `engine/translators` 里找第一个 table/script translator。 */
    internal fun parseMainTranslator(schemaText: String): TranslatorInfo? {
        var inTranslators = false
        for (raw in schemaText.lineSequence()) {
            val line = raw.trim()
            if (!inTranslators) {
                if (line == "translators:") inTranslators = true
                continue
            }
            if (line.isEmpty() || line.startsWith("#")) continue
            if (!line.startsWith("-")) break
            val item = line.removePrefix("-").substringBefore('#').trim()
            if (item.isEmpty()) continue
            val component = item.substringBefore('@').trim()
            val namespace = if ('@' in item) item.substringAfter('@').trim() else "translator"
            if (component == "table_translator" || component == "script_translator") {
                return TranslatorInfo(component, namespace)
            }
        }
        return null
    }

    private fun resolveNamespaces(
        context: Context,
        schemeIds: List<String>,
    ): Map<String, String> {
        val namespaces = LinkedHashMap<String, String>()
        for (schemaId in schemeIds) {
            if (!isPinyinScheme(context, schemaId)) {
                throw IOException(tr(R.string.s_ciku_fanganbujianrong, schemaId))
            }
            val namespace = detectTranslator(context, schemaId)?.namespace
                ?: throw IOException(tr(R.string.s_ciku_wufanyiqi))
            namespaces[schemaId] = namespace
        }
        return namespaces
    }

    internal fun isPinyinScheme(context: Context, schemaId: String): Boolean {
        val schemaText = runCatching {
            File(SchemaManager.getRimeDir(context), "$schemaId.schema.yaml")
                .readText(Charsets.UTF_8)
        }.getOrNull() ?: return false
        return isPinyinSchemaText(schemaText)
    }

    /**
     * 主翻译器是 [script_translator] 即可挂拼音词库。
     *
     * 九键（`t9_pinyin`）以前被 `startsWith("t9")` 一刀切排除，导致九键用户进「导入词库」
     * 选不到方案：其实九键用的就是 `script_translator` + 拼音码表（`dictionary: pinyin_simp`，
     * 数字序列由 speller algebra 的 `derive/[abc]/2/` 展开），pack 里的拼音词条同样能被
     * 编进它自己的表里，没有理由排除。
     */
    internal fun isPinyinSchemaText(schemaText: String): Boolean =
        parseMainTranslator(schemaText)?.component == "script_translator"

    private fun detectTranslator(context: Context, schemaId: String): TranslatorInfo? {
        val schemaFile = File(SchemaManager.getRimeDir(context), "$schemaId.schema.yaml")
        if (!schemaFile.isFile) return null
        return runCatching {
            parseMainTranslator(schemaFile.readText(Charsets.UTF_8))
        }.getOrNull()
    }

    private suspend fun importEntries(
        context: Context,
        sourceName: String,
        schemeIds: List<String>,
        namespaces: Map<String, String>,
        writeContent: (file: File, id: String) -> ContentStats,
    ): ImportedDict {
        val rimeDir = SchemaManager.getRimeDir(context)
        val existing = list(context)
        val id = newId(rimeDir, sourceName)
        val dictFile = File(rimeDir, "$id.dict.yaml")
        val backups = mutableListOf<CustomBackup>()
        try {
            Log.i(TAG, "importEntries id=$id schemes=$schemeIds")
            val content = writeContent(dictFile, id)
            if (content.entryCount <= 0) {
                throw IOException(tr(R.string.s_ciku_wuneirong))
            }
            val record = ImportedDict(
                id = id,
                displayName = displayName(sourceName),
                entryCount = content.entryCount,
                attachedSchemas = schemeIds,
                namespaces = namespaces,
                createdAt = System.currentTimeMillis(),
                formatId = content.formatId,
                formatName = content.formatName,
                sourceName = sourceName,
                codeSystem = content.codeSystem.name,
                // 未挂载的导入先停用，避免出现在「已启用」状态却没有方案可生效。
                enabled = schemeIds.isNotEmpty(),
            )
            val planned = existing + record
            backups += applyPacksForSchemes(
                context = context,
                schemeIds = schemeIds,
                records = planned,
                namespaceHints = namespaces,
            )

            // 未挂载时不写 packs，也不会有 table 产物；等用户绑定后再编译。
            if (schemeIds.isNotEmpty()) {
                // 还没写库，部署期的 ensureCanonicalPacks 必须能看到这条新记录。
                var deploy = withPendingRecords(planned) {
                    SchemeDeployer.deploy(context)
                }
                var table = File(rimeDir, "build/$id.table.bin")
                if (!table.isFile) {
                    // 兜底：部署前 packs 可能被其它模块（如九键补丁）改写，
                    // 规范化后重编一次再判定。
                    FileLogger.w(TAG, "table missing after deploy, retry with canonical packs")
                    runCatching { ensureCanonicalPacks(context) }
                    deploy = withPendingRecords(planned) {
                        SchemeDeployer.deploy(context)
                    }
                    table = File(rimeDir, "build/$id.table.bin")
                }
                Log.i(TAG, "deploy ok=${deploy.ok} missing=${deploy.missingSchemas} table=${table.isFile}")
                if (!table.isFile) {
                    // 部署返回 false 也可能只是别的方案缺产物；这里只认本词库的编译产物。
                    throw IOException(
                        if (deploy.ok) tr(R.string.s_ciku_meiyouchanwu, id)
                        else tr(R.string.s_ciku_bushu_shibai)
                    )
                }
                // 防御：librime 的 packs 编译曾出现「文件存在但 0 条目」的产物
                // （同一 schema 有多个 packs 且前一个源文件缺失时 syllabary 被搬空）。
                if (tableEntryCount(table) == 0) {
                    throw IOException(tr(R.string.s_ciku_bianyi_weikong, id))
                }
            }

            dao(context).upsert(record.toEntity())
            return record
        } catch (e: Throwable) {
            // 覆盖 OutOfMemoryError：异常中断也要删掉写了一半的派生词典。
            Log.e(TAG, "importEntries failed: ${e.message}", e)
            dictFile.delete()
            restorePacks(backups)
            // 尽量把已部署的 pack 撤掉；失败也不再掩盖原始错误。
            runCatching { SchemeDeployer.deploy(context) }
            throw e
        }
    }

    /** 已导入词库改挂到新方案集合；旧方案不在新集合里就摘掉。 */
    suspend fun rebind(context: Context, id: String, schemeIds: List<String>): Result<Unit> = runCatching {
        val all = list(context)
        val index = all.indexOfFirst { it.id == id }
        if (index < 0) throw IOException("词库记录不存在")
        val selected = schemeIds.distinct()
        if (selected.isEmpty()) throw IOException(tr(R.string.s_ciku_xuanzefangan))
        val old = all[index]
        val namespaces = resolveNamespaces(context, selected)
        val updated = all.toMutableList()
        // 首次给未挂载词库绑定方案时自动启用。
        updated[index] = old.copy(
            attachedSchemas = selected,
            namespaces = namespaces,
            enabled = if (old.attachedSchemas.isEmpty()) true else old.enabled,
        )

        val affected = (old.attachedSchemas + selected).distinct()
        val hints = old.namespaces + namespaces
        val backups = applyPacksForSchemes(context, affected, updated, hints)
        try {
            withPendingRecords(updated) { SchemeDeployer.deploy(context) }
            val table = File(SchemaManager.getRimeDir(context), "build/${old.id}.table.bin")
            if (!table.isFile) throw IOException(tr(R.string.s_ciku_meiyouchanwu, old.id))
            dao(context).upsert(updated[index].toEntity())
        } catch (e: Exception) {
            restorePacks(backups)
            runCatching { SchemeDeployer.deploy(context) }
            throw e
        }
    }

    /**
     * 读 `Rime::Table/4.0` 表头里的 num_entries（偏移 0x28，小端）。
     * 只认这个格式；其它版本返回 null（不做判断）。
     */
    private fun tableEntryCount(file: File): Int? = runCatching {
        file.inputStream().use { input ->
            val header = ByteArray(0x2C)
            var read = 0
            while (read < header.size) {
                val n = input.read(header, read, header.size - read)
                if (n <= 0) return null
                read += n
            }
            val format = String(header, 0, 32, Charsets.US_ASCII).trimEnd('\u0000')
            if (!format.startsWith("Rime::Table/")) return null
            (header[0x28].toInt() and 0xff) or
                ((header[0x29].toInt() and 0xff) shl 8) or
                ((header[0x2a].toInt() and 0xff) shl 16) or
                ((header[0x2b].toInt() and 0xff) shl 24)
        }
    }.getOrNull()

    private fun newId(rimeDir: File, sourceName: String): String {
        repeat(20) {
            val seed = "$sourceName|${System.currentTimeMillis()}|${Random.nextLong()}"
            val hash = MessageDigest.getInstance("SHA-256")
                .digest(seed.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it.toInt() and 0xff) }
                .take(8)
            val id = "$PACK_PREFIX$hash"
            if (!File(rimeDir, "$id.dict.yaml").exists()) return id
        }
        throw IOException("无法生成词库文件名")
    }

    private fun displayName(sourceName: String): String {
        val base = sourceName.substringAfterLast('/').substringAfterLast('\\')
        val withoutDictSuffix = base.removeSuffix(".dict.yaml")
        val name = (if ('.' in withoutDictSuffix) {
            withoutDictSuffix.substringBeforeLast('.')
        } else {
            withoutDictSuffix
        }).trim().ifEmpty { "导入词库" }
        return name.take(60)
    }

    private fun manifestFile(context: Context): File =
        File(File(context.filesDir, MANIFEST_DIR), MANIFEST_FILE)

    private fun dao(context: Context): ImportedLexiconDao =
        XimeDatabase.getInstance(context).importedLexiconDao()

    private fun ImportedDict.toEntity(): ImportedLexiconEntity =
        ImportedLexiconEntity(
            id = id,
            displayName = displayName,
            dictFile = "$id.dict.yaml",
            formatId = formatId,
            formatName = formatName,
            codeSystem = codeSystem,
            entryCount = entryCount,
            schemes = encodeSchemes(attachedSchemas, namespaces),
            enabled = enabled,
            sourceName = sourceName,
            createdAt = createdAt,
        )

    /** 方案绑定序列化成 `schemaId=namespace;...`，避免为少量绑定单独建表。 */
    private fun encodeSchemes(
        schemas: List<String>,
        namespaces: Map<String, String>,
    ): String = schemas.joinToString(";") { schemaId ->
        "$schemaId=${namespaces[schemaId] ?: "translator"}"
    }

    private fun decodeSchemes(value: String): Pair<List<String>, Map<String, String>> {
        if (value.isBlank()) return emptyList<String>() to emptyMap()
        val namespaces = LinkedHashMap<String, String>()
        val schemas = ArrayList<String>()
        for (part in value.split(';')) {
            val schemaId = part.substringBefore('=').trim()
            if (schemaId.isEmpty()) continue
            schemas += schemaId
            namespaces[schemaId] = part.substringAfter('=', "translator").trim()
                .ifEmpty { "translator" }
        }
        return schemas to namespaces
    }

    private val legacyMutex = Mutex()

    @Volatile
    private var legacyMigrated = false

    /** 旧版本 manifest.json → Room；只跑一次，之后不再写 JSON。 */
    private suspend fun ensureLegacyMigrated(context: Context) {
        if (legacyMigrated) return
        legacyMutex.withLock {
            if (legacyMigrated) return
            val file = manifestFile(context)
            if (file.isFile) {
                val items = runCatching {
                    json.decodeFromString(Manifest.serializer(), file.readText(Charsets.UTF_8)).items
                }.getOrNull()
                if (items != null) {
                    val dao = dao(context)
                    items.forEach { old ->
                        if (dao.getById(old.id) == null) {
                            dao.upsert(old.toEntity())
                        }
                    }
                    file.renameTo(File(file.parentFile, "manifest.json.migrated"))
                }
            }
            legacyMigrated = true
        }
    }
}
