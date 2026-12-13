package com.kingzcheung.xime.dictionary

import com.kingzcheung.xime.settings.DictEntry
import com.kingzcheung.xime.settings.DictionaryHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportedDictManagerTest {

    @Test
    fun `buildDictYaml writes rime header and entries`() {
        val text = ImportedDictManager.buildDictYaml(
            id = "xime_import_ab12cd34",
            entries = listOf(
                DictEntry("你好", "ni hao", 1),
                DictEntry("中国", "zhong guo", null),
            ),
        )

        assertTrue(text.contains("name: xime_import_ab12cd34"))
        assertTrue(text.contains("sort: by_weight"))
        assertTrue(text.contains("你好\tni hao\t1"))
        assertTrue(text.contains("中国\tzhong guo\n"))

        val parsed = DictionaryHelper.parseDictEntries(text)
        assertEquals(2, parsed.size)
        assertEquals("你好", parsed[0].word)
        assertEquals("ni hao", parsed[0].code)
    }

    @Test
    fun `real errenzhuan scel generates a complete rime dict`() {
        val bytes = javaClass.classLoader!!.getResourceAsStream("scel/errenzhuan.scel")!!
            .use { it.readBytes() }
        val parsed = com.kingzcheung.xime.lexicon.SogouScelLexiconParser
            .parse("二人转词汇大全.scel", bytes)
        val entries = parsed.entries.map { DictEntry(it.word, it.code, it.weight) }
        val text = ImportedDictManager.buildDictYaml("xime_import_real_test", entries)

        assertTrue(text.contains("name: xime_import_real_test"))
        assertTrue(text.contains("矮子步\tai zi bu\t1"))

        val roundTrip = DictionaryHelper.parseDictEntries(text)
        assertEquals(2615, roundTrip.size)
        assertEquals("矮子步", roundTrip.first().word)
        assertEquals("ai zi bu", roundTrip.first().code)
        assertEquals("坐中央", roundTrip.last().word)
        assertEquals("zuo zhong yang", roundTrip.last().code)
    }

    @Test
    fun `upsert creates patch block when missing`() {
        val result = ImportedDictManager.upsertManagedPackBlock(
            original = "patch:\n  menu/page_size: 7\n",
            namespace = "translator",
            packNames = listOf("xime_import_ab12cd34"),
        )

        assertTrue(result.contains("\"translator/packs\": [\"xime_import_ab12cd34\"]"))
        assertTrue(result.contains("menu/page_size: 7"))
    }

    @Test
    fun `upsert replaces inline empty patch`() {
        val result = ImportedDictManager.upsertManagedPackBlock(
            original = "patch: {}\n",
            namespace = "translator",
            packNames = listOf("xime_import_ab12cd34"),
        )

        assertTrue(result.startsWith("patch:\n"))
        assertTrue(result.contains("[\"xime_import_ab12cd34\"]"))
        assertFalse(result.contains("{}"))
    }

    @Test
    fun `upsert is idempotent and keeps user content`() {
        val first = ImportedDictManager.upsertManagedPackBlock(
            original = "patch:\n  menu/page_size: 7\n",
            namespace = "translator",
            packNames = listOf("xime_import_ab12cd34"),
        )
        val second = ImportedDictManager.upsertManagedPackBlock(
            original = first,
            namespace = "translator",
            packNames = listOf("xime_import_ab12cd34", "xime_import_ff00aa11"),
        )

        assertEquals(1, Regex("\"translator/packs\":").findAll(second).count())
        assertTrue(second.contains("\"xime_import_ab12cd34\""))
        assertTrue(second.contains("\"xime_import_ff00aa11\""))
        assertTrue(second.contains("menu/page_size: 7"))
    }

    @Test
    fun `removing managed block restores original patch`() {
        val original = "patch:\n  menu/page_size: 7\n"
        val withBlock = ImportedDictManager.upsertManagedPackBlock(
            original = original,
            namespace = "translator",
            packNames = listOf("xime_import_ab12cd34"),
        )
        val cleaned = ImportedDictManager.removeManagedBlock(withBlock)

        assertEquals(original.trimEnd(), cleaned)
        assertFalse(cleaned.contains("xime-imported-dicts"))
    }

    @Test
    fun `namespaced translator uses its own packs key`() {
        val result = ImportedDictManager.upsertManagedPackBlock(
            original = "",
            namespace = "my_translator",
            packNames = listOf("xime_import_ab12cd34"),
        )

        assertTrue(result.contains("\"my_translator/packs\":"))
        assertFalse(result.contains("\"translator/packs\""))
    }

    @Test
    fun `parsePacks reads list under translator section`() {
        val schema = """
            speller:
              alphabet: abc
            translator:
              dictionary: pinyin_simp
              packs:
                - user_simp
                - custom_pack
              preedit_format:
                - xform/a/b/
            other:
              packs:
                - ignored
        """.trimIndent()

        assertEquals(listOf("user_simp", "custom_pack"), ImportedDictManager.parsePacks(schema, "translator"))
        assertEquals(emptyList<String>(), ImportedDictManager.parsePacks(schema, "unknown"))
    }

    @Test
    fun `parsePacks stops at next top level section`() {
        val schema = """
            translator:
              packs:
                - a
            punctuator:
              packs:
                - b
        """.trimIndent()

        assertEquals(listOf("a"), ImportedDictManager.parsePacks(schema, "translator"))
    }

    @Test
    fun `replace mode overrides packs instead of appending`() {
        val original = """
            patch:
              # >>> xime-imported-dicts
              "translator/packs/+":
                - old
              # <<< xime-imported-dicts
        """.trimIndent() + "\n"
        val text = ImportedDictManager.upsertManagedPackBlock(
            original,
            "translator",
            listOf("xime_import_1"),
            replacePacks = true,
        )

        assertTrue(text.contains("\"translator/packs\":"))
        assertFalse(text.contains("\"translator/packs/+\":"))
        assertTrue(text.contains("\"xime_import_1\""))
        assertFalse(text.contains("old"))
    }

    @Test
    fun `t9 schema is accepted as pinyin scheme for lexicon packs`() {
        // 九键的 translators 里除 script_translator 还有 t9_date_translator / punct_translator，
        // 取到 script_translator 就说明能挂拼音词库
        val t9 = """
            engine:
              translators:
                - t9_date_translator
                - punct_translator
                - script_translator
              filters:
                - t9_filter
        """.trimIndent()
        assertTrue(ImportedDictManager.isPinyinSchemaText(t9))
        assertEquals("translator", ImportedDictManager.parseMainTranslator(t9)?.namespace)
        // 纯表形码方案仍然不行
        assertFalse(
            ImportedDictManager.isPinyinSchemaText(
                "engine:\n  translators:\n    - table_translator\n"
            )
        )
    }

    @Test
    fun `parseMainTranslator handles standard and namespaced translators`() {
        val standard = """
            engine:
              translators:
                - punct_translator
                - script_translator
        """.trimIndent()
        assertEquals(
            ImportedDictManager.TranslatorInfo("script_translator", "translator"),
            ImportedDictManager.parseMainTranslator(standard),
        )

        val namespaced = """
            engine:
              translators:
                - punct_translator
                - table_translator@custom
        """.trimIndent()
        assertEquals(
            ImportedDictManager.TranslatorInfo("table_translator", "custom"),
            ImportedDictManager.parseMainTranslator(namespaced),
        )

        assertNull(ImportedDictManager.parseMainTranslator("engine:\n  translators:\n    - punct_translator\n"))
    }

    // ── 九键 packs 共存与历史损坏修复 ──

    @Test
    fun `t9 pack is placed first so the t9 patcher keeps the list`() {
        val text = ImportedDictManager.upsertManagedPackBlock(
            original = "patch:\n  menu/page_size: 7\n",
            namespace = "translator",
            packNames = listOf("user_t9_pinyin", "xime_import_ab12cd34"),
            replacePacks = true,
        )

        val names = ImportedDictManager.packsInCustom(text, "translator")
        assertEquals(listOf("user_t9_pinyin", "xime_import_ab12cd34"), names)
        assertFalse(text.contains("packs/+"))
        // 模块只看 packs 行的第一个 token 是否 user_ 开头，首项必须是它。
        val firstItem = Regex("\"translator/packs\": \\[\"([A-Za-z0-9_-]+)\"")
            .find(text)?.groupValues?.get(1)
        assertEquals("user_t9_pinyin", firstItem)
    }

    @Test
    fun `packs line is inline so the native t9 patcher keeps every pack`() {
        // 复刻 librime-t9 的 EvaluatePacksState：只在同一行里找 [] 的首个 token。
        // 块列表（值写在下一行）会被判成畸形 → 删键行 → 悬空 `- 名字` →
        // custom.yaml 非法 → 只挂九键时导入词库失败。
        val text = ImportedDictManager.upsertManagedPackBlock(
            original = "patch:\n",
            namespace = "translator",
            packNames = listOf("user_t9_pinyin", "xime_import_ab12cd34"),
            replacePacks = true,
        )
        val keyLine = text.lineSequence().first { "translator/packs" in it }
        assertTrue("packs 必须写成行内列表：$keyLine", keyLine.contains("["))
        val inner = keyLine.substringAfter("[").substringBefore("]")
        assertEquals("user_t9_pinyin", inner.split(',').first().trim().trim('"'))
        assertEquals(
            listOf("user_t9_pinyin", "xime_import_ab12cd34"),
            ImportedDictManager.packsInCustom(text, "translator"),
        )
    }

    @Test
    fun `upsert repairs orphan items left by the t9 patcher and keeps other patches`() {
        // 旧版本 `packs/+` 块被 t9 模块删掉 key 行后留下的样子，
        // 再加上模块自己追加的 packs 行与其它补丁。
        val damaged = """
            patch:
              # >>> xime-imported-dicts
                - xime_import_ab12cd34
              # <<< xime-imported-dicts
              "translator/packs": ["user_t9_pinyin"]
              "engine/processors/@before 0": t9_processor
              "t9/isDisplayOriginalPreedit": false
        """.trimIndent() + "\n"

        val text = ImportedDictManager.upsertManagedPackBlock(
            damaged,
            "translator",
            listOf("user_t9_pinyin", "xime_import_ab12cd34"),
            replacePacks = true,
        )

        assertEquals(1, Regex("translator/packs").findAll(text).count())
        assertEquals(
            listOf("user_t9_pinyin", "xime_import_ab12cd34"),
            ImportedDictManager.packsInCustom(text, "translator"),
        )
        assertTrue(text.contains("t9_processor"))
        assertTrue(text.contains("isDisplayOriginalPreedit"))
        // 不再有任何孤立的列表项残留（模块删键行后留下的 `- xime_import_...`）
        val orphans = Regex("(?m)^[ \\t]*-[ \\t]+xime_import_[A-Za-z0-9_-]+[ \\t]*$")
        assertEquals(0, orphans.findAll(text).count())
    }

    @Test
    fun `packsInCustom reads block list and inline list`() {
        val block = """
            patch:
              "translator/packs":
                - a_pack
                - b_pack
        """.trimIndent()
        assertEquals(listOf("a_pack", "b_pack"), ImportedDictManager.packsInCustom(block, "translator"))

        val inline = """patch:
  "translator/packs": ["c_pack", "d_pack"]
""".trimIndent()
        assertEquals(listOf("c_pack", "d_pack"), ImportedDictManager.packsInCustom(inline, "translator"))
    }

    private fun record(id: String, enabled: Boolean = true) =
        ImportedDictManager.ImportedDict(
            id = id,
            displayName = id,
            entryCount = 1,
            attachedSchemas = listOf("pinyin_simp"),
            enabled = enabled,
        )

    @Test
    fun `mergePendingRecords keeps not yet stored imports visible`() {
        val stored = listOf(record("xime_import_a"))
        val pending = listOf(record("xime_import_a"), record("xime_import_b"))

        val merged = ImportedDictManager.mergePendingRecords(stored, pending)

        // 第二个词库还没写库，但必须出现在规范化后的 packs 里，否则部署时会把它抹掉。
        assertEquals(listOf("xime_import_a", "xime_import_b"), merged.map { it.id })
        // 同 id 以 pending 为准，不重复。
        assertEquals(2, merged.size)
    }

    @Test
    fun `mergePendingRecords falls back to stored records`() {
        val stored = listOf(record("xime_import_a"), record("xime_import_b"))
        assertEquals(stored, ImportedDictManager.mergePendingRecords(stored, null))
        assertEquals(stored, ImportedDictManager.mergePendingRecords(stored, emptyList()))
    }

    @Test
    fun `t9 detection mirrors the native patch module`() {
        val dir = java.nio.file.Files.createTempDirectory("rime").toFile()
        try {
            java.io.File(dir, "pinyin_simp.schema.yaml").writeText("schema_id: pinyin_simp\n")
            java.io.File(dir, "shuangpin.schema.yaml").writeText("schema_id: t9_pinyin\n")
            assertFalse(ImportedDictManager.isT9LikeSchema(dir, "pinyin_simp"))
            assertTrue(ImportedDictManager.isT9LikeSchema(dir, "shuangpin"))
            assertTrue(ImportedDictManager.isT9LikeSchema(dir, "t9_pinyin"))
            assertEquals("user_t9_pinyin", ImportedDictManager.t9UserPackName("t9-pinyin"))
        } finally {
            dir.deleteRecursively()
        }
    }

}
