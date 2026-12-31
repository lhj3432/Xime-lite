package com.kingzcheung.xime.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.content.Context
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.kingzcheung.xime.R
import com.kingzcheung.xime.i18n.tr
import com.kingzcheung.xime.dictionary.ImportedDictManager
import com.kingzcheung.xime.learning.WordLearningStore
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.viewmodel.ImportedDictUiItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import com.kingzcheung.xime.viewmodel.ImportedDictViewModel

/**
 * 「词库管理 → 导入词库」。
 *
 * 只管理 app 自己生成的派生词库；方案自带的静态词表仍去「输入方案 → 方案词表」看。
 * 导入复用 [com.kingzcheung.xime.settings.ImportManager]，本页只负责列表/启停/删除。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportedDictContent(onBack: () -> Unit) {
    val viewModel: ImportedDictViewModel = viewModel()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var pendingDelete by remember { mutableStateOf<ImportedDictUiItem?>(null) }
    var pendingImport by remember { mutableStateOf<android.net.Uri?>(null) }
    var pendingLearning by remember { mutableStateOf<LearningSnapshot?>(null) }
    var pendingRebind by remember { mutableStateOf<ImportedDictUiItem?>(null) }
    var showMenu by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // 选中的文件先判类型：是「备份词库」导出的学习记录就转去合并，不当词库硬导
    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val snapshot = withContext(Dispatchers.IO) { readLearningSnapshot(context, uri) }
            if (snapshot != null) pendingLearning = snapshot else pendingImport = uri
        }
    }

    LaunchedEffect(uiState.message) {
        val message = uiState.message ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        viewModel.consumeMessage()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(tr(R.string.s_daoruciku)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = tr(R.string.s_fanhui),
                        )
                    }
                },
                actions = {
                    Box {
                        IconButton(
                            onClick = { showMenu = true },
                            enabled = !uiState.isWorking,
                        ) {
                            Icon(
                                Icons.Default.MoreVert,
                                contentDescription = tr(R.string.s_gengduo),
                            )
                        }
                        DropdownMenu(
                            expanded = showMenu,
                            onDismissRequest = { showMenu = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text(tr(R.string.s_daoruciku_congwenjian)) },
                                onClick = {
                                    showMenu = false
                                    importLauncher.launch(arrayOf("*/*"))
                                },
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                ),
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (uiState.isWorking) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            when {
                uiState.isLoading && uiState.items.isEmpty() -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
                uiState.items.isEmpty() -> {
                    EmptyImportedDict(
                        onImport = { importLauncher.launch(arrayOf("*/*")) },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 8.dp),
                    ) {
                        item {
                            Text(
                                text = tr(R.string.s_daoruciku_shuoming),
                                style = MaterialTheme.typography.bodySmall,
                                color = settingsSecondaryColor(),
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                            )
                        }
                        items(uiState.items, key = { it.id }) { item ->
                            ImportedDictCard(
                                item = item,
                                busy = uiState.isWorking,
                                onEnabledChange = { viewModel.setEnabled(item, it) },
                                onRebind = { pendingRebind = item },
                                onDelete = { pendingDelete = item },
                            )
                        }
                    }
                }
            }
        }
    }

    pendingLearning?.let { snapshot ->
        val analysis = snapshot.analysis
        val currentMaxWords = remember(snapshot) {
            runCatching { SettingsPreferences.getLearningMaxWords(context) }
                .getOrDefault(WordLearningStore.DEFAULT_MAX_WORDS)
        }
        val currentPerWord = remember(snapshot) {
            runCatching { SettingsPreferences.getLearningBigramsPerWord(context) }
                .getOrDefault(WordLearningStore.DEFAULT_BIGRAMS_PER_WORD)
        }
        val capsDiffer = analysis.differsFrom(currentMaxWords, currentPerWord)
        var syncCaps by remember(snapshot) { mutableStateOf(true) }
        AlertDialog(
            onDismissRequest = { pendingLearning = null },
            title = { Text(tr(R.string.s_xuexijilu_daoru)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        tr(
                            R.string.s_xuexijilu_daoru_shuoming,
                            analysis.fileWords,
                            analysis.fileBigrams,
                        )
                    )
                    Text(tr(R.string.s_xuexijilu_daoru_xinzeng, analysis.newWords, analysis.newBigrams))
                    // 文件头记录的上限与本机不同：同步过来才不会被新上限立刻裁掉
                    if (capsDiffer) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.clickable { syncCaps = !syncCaps }
                        ) {
                            Checkbox(checked = syncCaps, onCheckedChange = { syncCaps = it })
                            Text(
                                tr(
                                    R.string.s_xuexijilu_daoru_tongbu,
                                    analysis.maxWords ?: currentMaxWords,
                                    analysis.bigramsPerWord ?: currentPerWord,
                                )
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingLearning = null
                        scope.launch {
                            val learningDir = File(context.filesDir, "learning")
                            if (capsDiffer && syncCaps) {
                                analysis.maxWords?.let { words ->
                                    runCatching { SettingsPreferences.setLearningMaxWords(context, words) }
                                    runCatching { WordLearningStore.applyMaxWordsToActive(words) }
                                }
                                analysis.bigramsPerWord?.let { perWord ->
                                    runCatching {
                                        SettingsPreferences.setLearningBigramsPerWord(context, perWord)
                                    }
                                    runCatching {
                                        WordLearningStore.applyBigramsPerWordToActive(perWord)
                                    }
                                }
                            }
                            val result = withContext(Dispatchers.IO) {
                                runCatching {
                                    WordLearningStore.importSnapshot(learningDir, snapshot.text)
                                }
                            }
                            val message = result.fold(
                                onSuccess = { imported ->
                                    if (imported.merged) {
                                        tr(
                                            R.string.s_xuexijilu_daoru_wancheng,
                                            imported.fileWords,
                                            imported.fileBigrams,
                                        )
                                    } else {
                                        tr(R.string.s_xuexijilu_daoru_wuxinzeng)
                                    }
                                },
                                onFailure = { tr(R.string.s_xuexijilu_daoru_shibai) },
                            )
                            snackbarHostState.showSnackbar(message)
                        }
                    }
                ) {
                    Text(tr(R.string.s_queding))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingLearning = null }) {
                    Text(tr(R.string.s_quxiao))
                }
            },
        )
    }

    pendingImport?.let { uri ->
        SchemePickerDialog(
            options = uiState.schemeOptions,
            initialSelected = emptySet(),
            onDismiss = { pendingImport = null },
            onConfirm = { schemeIds ->
                pendingImport = null
                viewModel.import(uri, schemeIds)
            },
        )
    }

    pendingRebind?.let { item ->
        SchemePickerDialog(
            options = uiState.schemeOptions,
            initialSelected = item.schemeIds.toSet(),
            onDismiss = { pendingRebind = null },
            onConfirm = { schemeIds ->
                pendingRebind = null
                viewModel.rebind(item, schemeIds)
            },
        )
    }


    pendingDelete?.let { item ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(tr(R.string.s_daoruciku_shanchu)) },
            text = { Text(tr(R.string.s_daoruciku_shanchu_queren, item.displayName)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDelete = null
                        viewModel.delete(item)
                    }
                ) {
                    Text(tr(R.string.s_shanchu))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text(tr(R.string.s_quxiao))
                }
            },
        )
    }
}

@Composable
private fun EmptyImportedDict(
    onImport: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = tr(R.string.s_daoruciku_kong),
            style = MaterialTheme.typography.titleMedium,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = tr(R.string.s_daoruciku_shuoming),
            style = MaterialTheme.typography.bodySmall,
            color = settingsSecondaryColor(),
        )
        Spacer(Modifier.height(20.dp))
        Button(onClick = onImport) {
            Text(tr(R.string.s_daoruciku_tianjia))
        }
    }
}

@Composable
private fun ImportedDictCard(
    item: ImportedDictUiItem,
    busy: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    onRebind: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "${item.formatName} · ${item.codeSystem} · " +
                            tr(R.string.s_daoruciku_tiaoshu, item.entryCount),
                        style = MaterialTheme.typography.bodySmall,
                        color = settingsSecondaryColor(),
                    )
                }
                Switch(
                    checked = item.enabled,
                    onCheckedChange = onEnabledChange,
                    // 未挂载词库先让用户选方案，避免出现“已启用但不生效”。
                    enabled = !busy && item.schemeIds.isNotEmpty(),
                )
                IconButton(onClick = onDelete, enabled = !busy) {
                    Icon(
                        Icons.Outlined.DeleteOutline,
                        contentDescription = tr(R.string.s_daoruciku_shanchu),
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = tr(
                        R.string.s_daoruciku_guazai,
                        item.schemeNames.joinToString("、")
                            .ifEmpty { tr(R.string.s_ciku_weiguazai) },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = settingsSecondaryColor(),
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onRebind, enabled = !busy) {
                    Text(tr(R.string.s_daoruciku_genggaifangan))
                }
            }
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (item.schemeIds.isEmpty()) {
                    StatusBadge(
                        text = tr(R.string.s_ciku_weiguazai),
                        container = MaterialTheme.colorScheme.errorContainer,
                        content = MaterialTheme.colorScheme.onErrorContainer,
                    )
                } else if (!item.enabled) {
                    StatusBadge(
                        text = tr(R.string.s_daoruciku_tingyong),
                        container = MaterialTheme.colorScheme.surfaceVariant,
                        content = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (item.compiled) {
                    StatusBadge(
                        text = tr(R.string.s_daoruciku_yibianyi),
                        container = MaterialTheme.colorScheme.primaryContainer,
                        content = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                } else {
                    StatusBadge(
                        text = tr(R.string.s_daoruciku_weibianyi),
                        container = MaterialTheme.colorScheme.errorContainer,
                        content = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusBadge(
    text: String,
    container: androidx.compose.ui.graphics.Color,
    content: androidx.compose.ui.graphics.Color,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = content,
        modifier = Modifier
            .background(container, RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}


@Composable
private fun SchemePickerDialog(
    options: List<ImportedDictManager.SchemeOption>,
    initialSelected: Set<String>,
    onDismiss: () -> Unit,
    onConfirm: (List<String>) -> Unit,
) {
    val optionIds = options.map { it.id }.toSet()
    var selected by remember(initialSelected, optionIds) {
        mutableStateOf(initialSelected.intersect(optionIds))
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr(R.string.s_daoruciku_xuanzefangan)) },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                if (options.isEmpty()) {
                    Text(
                        text = tr(R.string.s_daoruciku_wukexuan),
                        style = MaterialTheme.typography.bodyMedium,
                        color = settingsSecondaryColor(),
                    )
                } else {
                    options.forEach { option ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selected = if (option.id in selected) {
                                        selected - option.id
                                    } else {
                                        selected + option.id
                                    }
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = option.id in selected,
                                onCheckedChange = { checked ->
                                    selected = if (checked) {
                                        selected + option.id
                                    } else {
                                        selected - option.id
                                    }
                                },
                            )
                            Text(
                                text = option.name,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(selected.toList()) },
                enabled = selected.isNotEmpty(),
            ) {
                Text(tr(R.string.s_queding))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(tr(R.string.s_quxiao))
            }
        },
    )
}

/** 一次导入读取的上限：满量学习库约 2–3 MB，超过 8 MB 基本不可能是学习记录。 */
private const val LEARNING_SNAPSHOT_MAX_BYTES = 8 * 1024 * 1024

/** 「备份词库」导出文件头里的标识，用来和普通词表区分。 */
private const val LEARNING_HEADER_MARK = "Xime 本地学习记录"

/** 选中文件里读出来的学习记录（原文 + 导入前分析）。 */
private data class LearningSnapshot(
    val text: String,
    val analysis: WordLearningStore.ImportAnalysis,
)

/**
 * 判断选中的文件是不是学习记录，是则整份读出来。
 *
 * 只认两种证据：导出文件里的注释头，或前几行就是 `W<TAB>` / `B<TAB>` 行。
 * 其他文件一律交回词库导入，避免普通词表被误判成学习记录。
 */
private fun readLearningSnapshot(context: Context, uri: Uri): LearningSnapshot? {
    val text = runCatching {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            val buffer = ByteArray(LEARNING_SNAPSHOT_MAX_BYTES)
            var read = 0
            while (read < buffer.size) {
                val n = stream.read(buffer, read, buffer.size - read)
                if (n <= 0) break
                read += n
            }
            if (read == 0) null else String(buffer, 0, read, Charsets.UTF_8)
        }
    }.getOrNull() ?: return null

    val head = text.lineSequence().take(6).toList()
    val looksLearning = head.any { it.contains(LEARNING_HEADER_MARK) } ||
        head.any { it.startsWith("W\t") || it.startsWith("B\t") }
    if (!looksLearning) return null
    val analysis = WordLearningStore.analyzeImport(File(context.filesDir, "learning"), text)
    if (analysis.fileWords == 0 && analysis.fileBigrams == 0) return null
    return LearningSnapshot(text, analysis)
}
