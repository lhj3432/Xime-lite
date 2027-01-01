package com.kingzcheung.xime.service

import com.kingzcheung.xime.learning.CandidateRanker
import com.kingzcheung.xime.learning.ChineseTokenizer
import com.kingzcheung.xime.learning.GeneralLexicon
import com.kingzcheung.xime.rime.RimeEngine
import com.kingzcheung.xime.rime.T9InputController
import com.kingzcheung.xime.rime.buildT9DisplayState
import com.kingzcheung.xime.settings.SchemaManager
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.ui.keyboard.isT9Schema
import com.kingzcheung.xime.util.FileLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 候选重排缓存容量：够覆盖「同一编码的多次渲染 / 翻页回退」，又不至于占内存。 */
private const val RANK_CACHE_CAPACITY = 32

/** 重排结果：显示文本/注释与每项的引擎候选下标（点选走引擎，所以映射必须跟着一起换）。 */
private data class RankedCandidates(
    val texts: List<String>,
    val comments: List<String>,
    val engineIndices: List<Int>,
    val reordered: Boolean,
)

/**
 * 输入会话组合/UI 更新与方案开关。
 *
 * 承载 Rime composition 到候选栏状态的映射（applyComposition/updateUIWithResult）、
 * 方案名称/开关刷新与切换、T9 切离提交等逻辑。共享状态通过 service 引用访问。
 */
internal class ImeSessionController(private val service: XimeInputMethodService) {

    /**
     * 候选重排缓存：同一编码在同一套学习数据下重复渲染时直接复用上次顺序。
     *
     * 每键对整页候选逐个打分（每次都加锁查表），而重组、翻页回退会拿同样的输入
     * 反复走这条路。以「编码 + 上文词 + 档位 + 学习版本 + 九键标记」为 key，
     * 学习数据一变（[LearningLookup.statVersion] 自增）就自然失效。
     */
    private val rankCache = object : LinkedHashMap<String, List<Int>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Int>>?): Boolean =
            size > RANK_CACHE_CAPACITY
    }

    /**
     * 候选实时重排（仅非 T9、中文模式、且学习词表已就绪）。
     *
     * 用本地学习信号（词频/最近使用/上下文搭配）在原始位次上做有限幅度上移，
     * 返回的 [RankedCandidates.engineIndices] 供 candidateActions 使用——
     * 点选仍然落到正确的引擎候选，不会因为显示重排而「点 A 上 B」。
     */
    private fun rankForLearning(
        texts: List<String>,
        comments: List<String>,
        isAscii: Boolean,
        isT9: Boolean = false,
        composingTail: String = "",
    ): RankedCandidates {
        val identity = RankedCandidates(texts, comments, texts.indices.toList(), reordered = false)
        if (isAscii || texts.size < 2) return identity
        // 学习链路整体兜底：任何异常都退回引擎原始顺序，绝不把异常抛进上屏/刷新流程
        val order = runCatching {
            if (!service.predictionManager.isLearningReady) return@runCatching null
            val profile = service.predictionManager.currentProfile()
            val lookup = service.predictionManager.learningLookup
            // 九键：正在组合的 partial 段还没上屏，但用户眼里的"上文"就是它，
            // 续接候选要接着它排；没有 partial 时退回全局上一词。
            val prev = if (composingTail.isNotEmpty()) {
                ChineseTokenizer
                    .trailingToken(composingTail, isKnown = lookup::isKnownWord)
                    ?.takeIf { it.isNotEmpty() }
                    ?: lookup.lastToken
            } else {
                lookup.lastToken
            }
            // 通用词库就绪与否会改变接续证据，必须进缓存 key：否则预热完成前算出的顺序
            // 会一直命中，直到学习数据变动才更新。
            val generalReady = GeneralLexicon.isReady()
            val key = rankCacheKey(
                profile.id, isT9, lookup.statVersion, prev, generalReady, texts, comments
            )
            if (key != null) {
                synchronized(rankCache) { rankCache[key] }?.let { return@runCatching it }
            }
            val result = CandidateRanker.rankOrder(
                candidates = texts,
                lookup = lookup,
                profile = profile,
                prev = prev,
                // 九键首选位固定：空格与首选上屏都按引擎第 0 个候选走，
                // 让学习信号只调整 1..N 位，避免"显示第一、上屏第二"。
                pinFirst = isT9,
                // 内置词库的接续证据（今天→天气）：学习库没有搭配时也能参与排序
                continues = { word -> GeneralLexicon.continues(prev, word) },
            )
            if (key != null) synchronized(rankCache) { rankCache[key] = result }
            result
        }.getOrNull() ?: return identity
        if (order == texts.indices.toList()) return identity
        return RankedCandidates(
            texts = order.map { texts[it] },
            comments = order.map { comments.getOrElse(it) { "" } },
            engineIndices = order,
            reordered = true,
        )
    }

    /** 缓存 key；学习数据不支持版本号（返回 0）时不做缓存，避免读到过期顺序。 */
    private fun rankCacheKey(
        profileId: String,
        isT9: Boolean,
        version: Long,
        prev: String,
        generalReady: Boolean,
        texts: List<String>,
        comments: List<String>,
    ): String? {
        if (version == 0L) return null
        return buildString(64 + texts.size * 8) {
            append(profileId).append('|').append(if (isT9) "t9" else "full")
            append('|').append(version).append('|').append(if (generalReady) "g1" else "g0")
            append('|').append(prev)
            texts.forEach { append('|').append(it) }
            comments.forEach { append('|').append(it) }
        }
    }

    internal fun applyComposition(
        composition: com.kingzcheung.xime.rime.RimeComposition,
    ) {
        val inputText = composition.input
        val codeInInputBox = SettingsPreferences.getInputTextLocation(service) == SettingsPreferences.INPUT_TEXT_INPUT_BOX
        val preeditText = composition.preedit
        val candidatesWithComments = composition.candidates.toList()
        val isAsciiMode = composition.isAsciiMode
        val hasNextPage = composition.hasNextPage
        val hasPrevPage = composition.hasPrevPage

        val pendingEnglish = service.candidateState.value.pendingEnglishText

        val (filteredTexts, filteredComments) = if (isAsciiMode) {
            val filtered = candidatesWithComments.filterNot { candidate ->
                candidate.text.any { it.code in 0x4E00..0x9FFF }
            }
            filtered.map { it.text } to filtered.map { it.comment }
        } else {
            candidatesWithComments.map { it.text } to candidatesWithComments.map { it.comment }
        }

        val isT9Schema = isT9Schema(service.uiState.value.currentSchemaId)
        // T9 候选词过滤：根据左侧选择历史过滤不匹配的候选词
        val (t9FilteredTexts, t9FilteredComments) = if (isT9Schema) {
            service.keyboardCallbacks?.onFilterT9Candidates?.invoke(filteredTexts, filteredComments)
                ?: (filteredTexts to filteredComments)
        } else {
            filteredTexts to filteredComments
        }
        val displayText: String
        val displayCandidates: List<String>
        val displayComments: List<String>
        val isComposing: Boolean
        var t9CandidateActions: List<CandidateAction> = emptyList()
        var rankedActions: List<CandidateAction> = emptyList()
        if (isT9Schema) {
            // T9 编码显示永不回退原始数字 input：preedit 缺失，或含未转换数字
            //（合成切不出词时引擎把原始输入当编码回退，如全拼+简拼混合态）时，
            // 保留上一帧字母编码，用户看到的编码必须是字母
            val rawPreedit = when {
                preeditText.isNotEmpty() && preeditText.none { it.isDigit() } -> preeditText
                inputText.isEmpty() -> ""
                else -> service.candidateState.value.preeditText
            }
            FileLogger.d(
                XimeInputMethodService.TAG,
                "T9 display: enginePreedit='$preeditText' rawPreedit='$rawPreedit' input='$inputText' partials=${service.t9PartialSegments.size}"
            )
            // preedit 转换由 C++ t9_filter 完成，Kotlin 侧直接使用引擎输出的 preedit
            // 九键候选学习重排：等长的一屏同音候选里，把用户常用的词/贴合上文的词
            // 往前挪（首位固定，避免和空格首选上屏错位）。注释跟着文本一起换，点选时
            // C++ 仍按 (comment, text) 定位，不会错码。
            val t9Ranked = rankForLearning(
                texts = t9FilteredTexts,
                comments = t9FilteredComments,
                isAscii = isAsciiMode,
                isT9 = true,
                composingTail = service.t9PartialSegments.joinToString("") { it.text },
            )
            val display = buildT9DisplayState(
                service.t9PartialSegments.map { it.text }, rawPreedit, inputText,
                t9Ranked.texts, t9Ranked.comments
            )
            displayText = display.displayText
            displayCandidates = display.displayCandidates
            displayComments = display.displayComments
            isComposing = display.isComposing
            // 右选/长按删除都按显示位置取词，重排后必须把「显示位 → 引擎位」映射带过去，
            // 否则长按删除会删到同位置上的另一个词。只在两列表长度一致时启用映射
            //（RightCommit 展示态会把候选替换成单个 partial 词，此时保持恒等映射）。
            t9CandidateActions = if (
                t9Ranked.reordered && display.displayCandidates.size == t9Ranked.engineIndices.size
            ) {
                t9Ranked.engineIndices.map { CandidateAction.engine(it) }
            } else {
                display.displayCandidates.indices.map { CandidateAction.engine(it) }
            }
        } else {
            // 非 T9 方案：preeditText 用引擎回显（带音节分隔符，如全拼 ni'hao）供候选栏展示；
            // inputText 保留原始键入串（无分隔）——空格/切模式等提交路径会把它直接上屏，
            // 不能混入回显字符。历史上曾整体用 input 规避自装双拼插件的展开编码显示，
            // 代价是全拼丢失分隔符；现仅显示层恢复 librime 标准回显。
            displayText = if (preeditText.isNotEmpty()) preeditText else inputText
            // 学习重排：中文模式按词频/最近使用/上下文搭配做有限位次调整
            val ranked = rankForLearning(filteredTexts, filteredComments, isAsciiMode)
            displayCandidates = ranked.texts
            displayComments = ranked.comments
            if (ranked.reordered) {
                rankedActions = ranked.engineIndices.map { CandidateAction.engine(it) }
            }
            isComposing = inputText.isNotEmpty()
        }

        // 用户开始实际输入时，清除候选栏中残留的 inline suggestions
        if (displayText.isNotEmpty() || displayCandidates.isNotEmpty()) {
            service.dismissInlineSuggestions()
        }

        service.candidateState.value = service.candidateState.value.copy(
            // T9 保持合成显示态同源；非 T9 仅显示层用 preedit 回显，inputText 保留原始键入串
            inputText = if (isT9Schema) displayText else inputText,
            preeditText = displayText,
            candidates = displayCandidates,
            candidateComments = displayComments,
            isComposing = isComposing,
            associationCandidates = if ((isAsciiMode || !service.isChineseMode) && pendingEnglish.isEmpty()) emptyList() else service.candidateState.value.associationCandidates,
            isShowingRecentClipboard = false,
            hasNextPage = hasNextPage,
            hasPrevPage = hasPrevPage,
            candidateActions = if (isT9Schema) t9CandidateActions else rankedActions,
            preeditCaretPos = displayCaretOffset(displayText, inputText)
        )
        if (isAsciiMode != service.uiState.value.isAsciiMode) {
            FileLogger.i(XimeInputMethodService.TAG, "applyComposition: ascii ${service.uiState.value.isAsciiMode}->$isAsciiMode")
        }
        // 展开态时刷新跨页全量候选并重置页码（编码已变化）
        service.refreshExpandedCandidates()
        if (pendingEnglish.isNotEmpty() && !service.isSecretEditor() && service.supportsEnglishCandidateReplace()) {
            service.serviceScope.launch {
                val candidates = service.predictionManager.getEnglishAssociations(pendingEnglish, PredictionManager.MAX_ASSOCIATION_COUNT)
                withContext(Dispatchers.Main) {
                    val current = service.candidateState.value
                    // 在途联想过期校验：pendingEnglish 已变/已清（如点击候选栏"清空"）→
                    // 丢弃迟到回填，防止"清了又冒出来"与旧联想覆盖新联想的竞态
                    if (current.pendingEnglishText == pendingEnglish) {
                        service.candidateState.value = current.copy(associationCandidates = candidates)
                    }
                }
            }
        }

        if (codeInInputBox) {
            val ic = service.currentInputConnection
            if (isComposing && displayText.isNotEmpty()) {
                showInputBoxComposition(ic, displayText, preeditCaretOffsetForInputBox(displayText))
            } else {
                service.endComposingInputBox()
            }
        }
    }

    /** 在输入框模式向编辑器写入编码文本。 */
    private fun showInputBoxComposition(
        ic: android.view.inputmethod.InputConnection,
        displayText: String,
        caretOffset: Int = -1,
    ) {
        // 标记输入框存在 composing 区域：endComposingInputBox 仅在此标记下执行 setComposingText("") 清空，
        // 否则该调用会在光标处插入空串，光标处有选中文字时等于删除选区。
        service.markInputBoxComposing()
        ic.beginBatchEdit()
        try {
            // 1 = 光标落到编码末尾；该参数挪不动组合区内的光标（真机实测 1..6 都落在末尾），
            // 编码内编辑光标只能在写入后 setSelection。
            // API 37 起顺带带上 TextAttribute（是否含已选候选），让 TalkBack 能区分拼音编码与候选定案。
            ComposingTextCompat.setComposingText(
                ic,
                displayText,
                1,
                suggestionSelected = ComposingTextCompat.looksLikeSelectedCandidate(displayText),
            )
        } finally {
            ic.endBatchEdit()
        }

        // 编码在输入框里与上屏文字混在同一段文本中，落点一律按宿主真实回报反推：
        // 起点 = 刚写完的光标（组合区末尾）− 编码长度。改在批处理结束后读取——
        // 批处理期间读到的是旧选区，用它算起点会让光标乱跳。
        if (caretOffset >= 0 && caretOffset < displayText.length) {
            val regionEnd = selectionStartOf(ic)
            val start = composingStartFromRegionEnd(regionEnd, displayText.length)
            if (start != null) {
                val caret = start + caretOffset
                // 登记自身写入位移：宿主回传的选区变化不是用户移动光标，不能被
                // onUpdateSelection 判成移动而丢弃组合态（部分宿主不回报组合区区间，
                // 光靠「光标仍在组合区内」挡不住）。
                service.noteSelfWriteCaretDelta(caret - regionEnd)
                ic.setSelection(caret, caret)
            }
        }
    }

    /** 宿主当前光标位置；未回报（部分输入框返回 -1）时返回 -1。 */
    private fun selectionStartOf(ic: android.view.inputmethod.InputConnection): Int {
        return try {
            ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)
                ?.selectionStart ?: -1
        } catch (_: Exception) {
            -1
        }
    }

    /** 取刚组装进 candidateState 的显示光标偏移（输入框 composing 光标用）。 */
    private fun preeditCaretOffsetForInputBox(displayText: String): Int {
        return service.candidateState.value.preeditCaretPos.takeIf { displayText.isNotEmpty() } ?: -1
    }

    /**
     * 计算编码显示串中的光标偏移（字符，-1 = 末尾/非编辑态）。
     *
     * 编辑光标由宿主维护（service.editingCaretPos，相对 raw input）；librime caret
     * 恒在编码末尾，引擎返回的光标信息不反映编辑位置。此处把 raw 偏移映射到显示串：
     * 逐字符对应、跳过音节分隔符（' 或空格）——全拼的音节分隔回显可精确对应；
     * 显示格式差异大的方案（双拼展开等）仅影响竖线视觉位置，编辑位置仍按 raw input。
     *
     * 失同步自愈：编码为空、光标越界，或编码与编辑态快照不一致（Shift+字母清组合、
     * 选词、外部 clearComposition 等非编辑路径改动过编码）时复位编辑态，
     * 防止残留位置导致竖线错位或编辑拦截在错误位置删除/插入。
     */
    private fun displayCaretOffset(displayText: String, inputText: String): Int {
        val editingCaret = service.editingCaretPos
        if (editingCaret < 0 || inputText.isEmpty() || displayText.isEmpty() ||
            editingCaret >= inputText.length || service.editingCaretInput != inputText
        ) {
            service.editingCaretPos = -1
            service.editingCaretInput = ""
            return -1
        }
        if (displayText == inputText) return editingCaret
        var raw = 0
        var disp = 0
        while (disp < displayText.length && raw < editingCaret) {
            val ch = displayText[disp]
            if (ch == '\'' || ch == ' ') {
                disp++
                continue
            }
            raw++
            disp++
        }
        return if (disp >= displayText.length) -1 else disp
    }

    internal fun updateUIWithResult(
        result: com.kingzcheung.xime.rime.RimeProcessResult,
    ) {
        val isAsciiMode = result.isAsciiMode
        val candidatesWithComments = result.candidates

        val pendingEnglish = service.candidateState.value.pendingEnglishText

        val (filteredTexts, filteredComments) = if (isAsciiMode) {
            val filtered = candidatesWithComments.filterNot { candidate ->
                candidate.text.any { it.code in 0x4E00..0x9FFF }
            }
            filtered.map { it.text } to filtered.map { it.comment }
        } else {
            candidatesWithComments.map { it.text } to candidatesWithComments.map { it.comment }
        }

        // 非 T9 方案（如双拼）使用原始输入文本显示，
        // 避免显示 rime speller 展开后的编码（如双拼 i → ch）
        val isT9Schema = isT9Schema(service.uiState.value.currentSchemaId)
        // T9 候选词过滤：根据左侧选择历史（全拼/简拼）过滤不匹配的候选词
        val (t9FilteredTexts, t9FilteredComments) = if (isT9Schema) {
            service.keyboardCallbacks?.onFilterT9Candidates?.invoke(filteredTexts, filteredComments)
                ?: (filteredTexts to filteredComments)
        } else {
            filteredTexts to filteredComments
        }
        val displayText: String
        val displayCandidates: List<String>
        val displayComments: List<String>
        val isComposing: Boolean
        var rankedActions: List<CandidateAction> = emptyList()
        if (isT9Schema) {
            // 同 applyComposition：T9 编码显示永不回退原始数字 input，
            // preedit 缺失或含未转换数字时保留上一帧字母编码
            val rawPreedit = when {
                result.preeditText.isNotEmpty() && result.preeditText.none { it.isDigit() } -> result.preeditText
                result.inputText.isEmpty() -> ""
                else -> service.candidateState.value.preeditText
            }
            val display = buildT9DisplayState(
                service.t9PartialSegments.map { it.text }, rawPreedit, result.inputText, t9FilteredTexts, t9FilteredComments
            )
            displayText = display.displayText
            displayCandidates = display.displayCandidates
            displayComments = display.displayComments
            isComposing = display.isComposing
        } else {
            // 非 T9 方案：preeditText 用引擎回显（带音节分隔符，如全拼 ni'hao），空则回退 input；
            // inputText 保留原始键入串供提交路径直接上屏（见 applyComposition 注释）。
            displayText = if (result.preeditText.isNotEmpty()) result.preeditText else result.inputText
            // 学习重排：与 applyComposition 同一套规则
            val ranked = rankForLearning(filteredTexts, filteredComments, isAsciiMode)
            displayCandidates = ranked.texts
            displayComments = ranked.comments
            if (ranked.reordered) {
                rankedActions = ranked.engineIndices.map { CandidateAction.engine(it) }
            }
            isComposing = result.inputText.isNotEmpty()
        }

        // 用户开始实际输入时，清除候选栏中残留的 inline suggestions
        if (displayText.isNotEmpty() || displayCandidates.isNotEmpty()) {
            service.dismissInlineSuggestions()
        }

        service.candidateState.value = service.candidateState.value.copy(
            inputText = if (isT9Schema) displayText else result.inputText,
            preeditText = displayText,
            candidates = displayCandidates,
            candidateComments = displayComments,
            isComposing = isComposing,
            associationCandidates = if ((isAsciiMode || !service.isChineseMode) && pendingEnglish.isEmpty()) emptyList() else service.candidateState.value.associationCandidates,
            isShowingRecentClipboard = false,
            hasNextPage = result.hasNextPage,
            hasPrevPage = result.hasPrevPage,
            candidateActions = rankedActions,
            preeditCaretPos = displayCaretOffset(displayText, result.inputText)
        )
        service.uiState.value = service.uiState.value.copy(isAsciiMode = isAsciiMode)
        // 展开态时刷新跨页全量候选并重置页码（编码已变化）
        service.refreshExpandedCandidates()
        // 候选展开页：编码删空（候选与联想均空）时自动收起，不留空页
        service.maybeCollapseCandidatePage()
        if (pendingEnglish.isNotEmpty() && !service.isSecretEditor() && service.supportsEnglishCandidateReplace()) {
            service.serviceScope.launch {
                val candidates = service.predictionManager.getEnglishAssociations(pendingEnglish, PredictionManager.MAX_ASSOCIATION_COUNT)
                withContext(Dispatchers.Main) {
                    val current = service.candidateState.value
                    // 在途联想过期校验：pendingEnglish 已变/已清 → 丢弃迟到回填
                    if (current.pendingEnglishText == pendingEnglish) {
                        service.candidateState.value = current.copy(associationCandidates = candidates)
                    }
                }
            }
        }

        if (SettingsPreferences.getInputTextLocation(service) == SettingsPreferences.INPUT_TEXT_INPUT_BOX) {
            val ic = service.currentInputConnection
            if (isComposing && displayText.isNotEmpty()) {
                showInputBoxComposition(ic, displayText, preeditCaretOffsetForInputBox(displayText))
            } else {
                service.endComposingInputBox()
            }
        }
    }

    internal fun updateSchemaName() {
        val context = service
        service.serviceScope.launch(Dispatchers.IO) {
            val engineSchemaId = service.rimeEngine.getCurrentSchema()
            // session 未就绪时 getCurrentSchema() 返回空串：用持久化方案兜底，
            // 避免空值覆盖已正确的 currentSchemaId/schemaName 导致键盘退化为全键盘
            val currentSchemaId = if (engineSchemaId.isNotEmpty()) {
                engineSchemaId
            } else {
                SettingsPreferences.getCurrentSchema(context)
            }
            val name = SchemaManager.getSchemaDisplayName(context, currentSchemaId)

            val enabledIds = SchemaManager.getEnabledSchemas(context)
            val allSchemas = SchemaManager.discoverSchemas(context)
            val schemas = allSchemas
                .filter { meta -> meta.schemaId in enabledIds && SchemaManager.isSchemaCompiled(context, meta.schemaId) }
                .map { meta ->
                    com.kingzcheung.xime.settings.SchemaInfo(
                        schemaId = meta.schemaId,
                        name = meta.name,
                        version = meta.version,
                        author = meta.author,
                        description = meta.description,
                        isDownloaded = true
                    )
                }

            withContext(Dispatchers.Main) {
                service.uiState.value = service.uiState.value.copy(
                    schemaName = name ?: currentSchemaId,
                    currentSchemaId = currentSchemaId,
                    schemas = schemas
                )
                refreshSchemaSwitches()
            }
        }
    }

    /** 读取当前引擎方案 `switches` 的实际取值，组装成菜单栏可展示的状态。 */
    private fun loadSchemaSwitches(schemaId: String): List<com.kingzcheung.xime.viewmodel.SchemaSwitchUiState> {
        if (schemaId.isEmpty()) return emptyList()
        val defs = SchemaManager.getSchemaSwitches(service, schemaId)
        return defs.map { def ->
            val index = when {
                def.name.isNotEmpty() && def.states.isNotEmpty() ->
                    if (service.rimeEngine.getOption(def.name)) minOf(1, def.states.size - 1) else 0
                def.options.isNotEmpty() -> {
                    val active = def.options.indexOfFirst { service.rimeEngine.getOption(it) }
                    if (active < 0) 0 else active
                }
                else -> 0
            }
            com.kingzcheung.xime.viewmodel.SchemaSwitchUiState(
                name = def.name,
                options = def.options,
                states = def.states,
                abbrev = def.abbrev,
                currentIndex = index
            )
        }
    }

    /** 在引擎线程上刷新菜单栏方案开关状态。 */
    private fun refreshSchemaSwitches() {
        service.serviceScope.launch(service.keyProcessingDispatcher) {
            val schemaId = service.rimeEngine.getCurrentSchema()
            val switches = loadSchemaSwitches(schemaId)
            withContext(Dispatchers.Main) {
                service.uiState.value = service.uiState.value.copy(schemaSwitches = switches)
            }
        }
    }

    /** 菜单栏方案开关点击：切换引擎选项并刷新状态。 */
    internal fun toggleSchemaSwitch(sw: com.kingzcheung.xime.viewmodel.SchemaSwitchUiState) {
        service.serviceScope.launch(service.keyProcessingDispatcher) {
            if (sw.name == "ascii_mode") {
                // 菜单中西切换 = 用户显式操作（USER_TOGGLE，会话级，不持久化）
                service.asciiModeController.switchAscii(AsciiModeController.Reason.USER_TOGGLE)
            } else if (sw.name.isNotEmpty()) {
                val newValue = !service.rimeEngine.getOption(sw.name)
                service.rimeEngine.setOption(sw.name, newValue)
                persistSchemaOption(sw.name, newValue)
                service.updateUI()
            } else if (sw.options.isNotEmpty()) {
                val nextIndex = (sw.currentIndex + 1) % sw.options.size
                sw.options.forEachIndexed { i, opt ->
                    service.rimeEngine.setOption(opt, i == nextIndex)
                    persistSchemaOption(opt, i == nextIndex)
                }
                service.updateUI()
            }
            refreshSchemaSwitches()
        }
    }

    /** 将方案选项状态写入 librime user.yaml（var/option/<name>）。 */
    internal fun persistSchemaOption(name: String, value: Boolean) {
        if (RimeEngine.isInitialized()) {
            service.rimeEngine.setUserConfigBool("var/option/$name", value)
        }
    }

    /** 从 librime user.yaml 恢复方案选项（简/繁等），在切换方案后调用。
     *  ascii_mode 不在此恢复：由 AsciiModeController.applyStartDecision 按编辑框
     *  类型与用户显式选择决策，避免通用恢复盖过会话级决策。 */
    internal fun restorePersistedSchemaOptions() {
        if (!RimeEngine.isInitialized()) return
        val schemaId = service.rimeEngine.getCurrentSchema()
        if (schemaId.isEmpty()) return
        val defs = SchemaManager.getSchemaSwitches(service, schemaId)
        for (def in defs) {
            if (def.name.isNotEmpty()) {
                if (def.name == "ascii_mode") continue
                // 用户显式切换过才覆盖；从未设置时保留方案 switches.reset 的默认值
                // （否则会把「简入繁出」默认的 zh_trad=true 覆盖成 false）
                service.rimeEngine.getUserConfigBoolOrNull("var/option/${def.name}")?.let { persisted ->
                    service.rimeEngine.setOption(def.name, persisted)
                }
            } else if (def.options.isNotEmpty()) {
                val activeIndex = def.options.indexOfFirst { service.rimeEngine.getUserConfigBool("var/option/$it") }
                if (activeIndex >= 0) {
                    def.options.forEachIndexed { i, opt -> service.rimeEngine.setOption(opt, i == activeIndex) }
                }
            }
        }
    }

    /**
     * T9 键盘切换离开时：提交右侧候选词列表首位候选词并清理 T9 和 Rime 状态。
     * 运行在 keyProcessingDispatcher 线程。
     */
    internal suspend fun commitFirstCandidateAndClearT9() {
        val isT9 = isT9Schema(service.uiState.value.currentSchemaId)
        if (!isT9) return

        val candState = service.candidateState.value
        val candidates = candState.candidates

        if (candidates.isNotEmpty()) {
            if (service.rimeEngine.selectCandidate(0)) {
                val committedText = service.rimeEngine.commit()
                if (committedText.isNotEmpty()) {
                    withContext(Dispatchers.Main) {
                        service.commitText(committedText)
                    }
                }
            }
        }

        service.rimeEngine.clearComposition()

        withContext(Dispatchers.Main) {
            service.keyboardCallbacks?.onT9ReplaceFullPinyin?.invoke(T9InputController.CLEAR_ALL)
            service.uiState.value = service.uiState.value.copy(
                t9ResetSignal = service.uiState.value.t9ResetSignal + 1,
                t9RightCandidateSelectedCount = 0,
                t9SelectedCandidatePinyin = ""
            )
            service.t9PartialSegments.clear()
            service.candidateState.value = service.candidateState.value.copy(
                inputText = "",
                preeditText = "",
                candidates = emptyList(),
                candidateComments = emptyList(),
                isComposing = false,
                associationCandidates = emptyList(),
                hasNextPage = false,
                hasPrevPage = false,
                candidateActions = emptyList()
            )
        }
    }

}