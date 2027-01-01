package com.kingzcheung.xime.ui.settings

import android.widget.Toast
import com.kingzcheung.xime.R
import com.kingzcheung.xime.i18n.tr

import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.kingzcheung.xime.learning.LearningProfile
import com.kingzcheung.xime.learning.WordLearningStore
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kingzcheung.xime.settings.DictEntry
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.settings.UserDictProtection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 「输入学习」设置页：自动记词强度（保守/均衡/积极）+ 中文联想行为 + 清除学习记录。
 *
 * 从主设置页收纳成独立页，主页面只留一行入口，避免设置首页被三档单选撑得过长。
 * 偏好一律 runCatching 兜底：任何一步读失败都退回默认值，绝不让设置页因此崩溃。
 * 学习数据全部本地（files/learning/learning.tsv），切换档位不需要重启输入法。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LearningSettingsContent(onBack: () -> Unit) {
    val context = LocalContext.current
    var profile by remember {
        mutableStateOf(
            runCatching { SettingsPreferences.getLearningProfile(context) }
                .getOrDefault(LearningProfile.BALANCED)
        )
    }
    var spaceCommit by remember {
        mutableStateOf(
            runCatching { SettingsPreferences.isSpaceCommitAssociationEnabled(context) }
                .getOrDefault(false)
        )
    }
    var singleAssociation by remember {
        mutableStateOf(
            runCatching { SettingsPreferences.isSingleAssociationMode(context) }
                .getOrDefault(false)
        )
    }
    var generalAssociation by remember {
        mutableStateOf(
            runCatching { SettingsPreferences.isGeneralAssociationEnabled(context) }
                .getOrDefault(true)
        )
    }
    val learningDir = remember { File(context.filesDir, "learning") }
    // 统计必须在 IO 线程算：满量学习库是 5000 词条 + 4 万搭配，
    // 在组合期同步扫文件会卡住首帧。null 表示「还没算出来」。
    var stats by remember { mutableStateOf<WordLearningStore.Stats?>(null) }
    // 用户词库中「已经进了学习库」的词（这些才真的会被保护）；null = 读不到，不显示
    var learnedProtected by remember { mutableStateOf<Set<String>?>(null) }
    // 最近 7 天还活动过的词条数，用来估算「多久到上限」；null = 读不到
    var recentActive by remember { mutableStateOf<Int?>(null) }
    var statsToken by remember { mutableIntStateOf(0) }
    LaunchedEffect(statsToken) {
        val loaded = withContext(Dispatchers.IO) {
            val storeStats = runCatching { WordLearningStore.stats(learningDir) }.getOrNull()
                ?: WordLearningStore.Stats(0, 0)
            // 读 userdb 走 JNI，必须留在 IO 线程；关掉保护时按空处理，不白读一遍
            val protection = if (
                runCatching { SettingsPreferences.isUserDictProtectionEnabled(context) }
                    .getOrDefault(true)
            ) {
                // 键盘在跑时复用裁剪用的那份快照，避免为一行统计再遍历一次 userdb
                WordLearningStore.protectionSnapshotOrNull()
                    ?: runCatching { UserDictProtection.wordsOrNull(context) }.getOrNull()
            } else {
                emptySet()
            }
            // 只有「用户词库 ∩ 学习库」才算真被保护，只列用户词库会让数字虚高
            val learned = runCatching {
                WordLearningStore.learnedWords(learningDir, protection ?: emptySet())
            }.getOrNull()
            val recent = runCatching { WordLearningStore.recentActiveCount(learningDir, 7) }
                .getOrNull()
            Triple(storeStats, learned, recent)
        }
        stats = loaded.first
        learnedProtected = loaded.second
        recentActive = loaded.third
    }
    // 用户去别的应用打了一段字再回来，数字会变：回到前台重算一次，别显示过期统计。
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) statsToken++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    var showClearConfirm by remember { mutableStateOf(false) }
    // 「固定词」清单：点开才读（读 userdb 走 JNI），null 表示还没读或读不到
    var showProtectedList by remember { mutableStateOf(false) }
    var protectedEntries by remember { mutableStateOf<List<DictEntry>?>(null) }
    var showAllProtected by remember { mutableStateOf(false) }
    // 省电模式下实际写入间隔会被抬到 60 s，这里给一句提示，免得用户以为设置没生效
    val powerSaveActive = remember {
        runCatching {
            (context.getSystemService(android.content.Context.POWER_SERVICE)
                as? android.os.PowerManager)?.isPowerSaveMode == true
        }.getOrDefault(false)
    }
    var saveIdleSec by remember {
        mutableIntStateOf(runCatching { SettingsPreferences.getLearningSaveIdleSec(context) }
            .getOrDefault(SettingsPreferences.DEFAULT_LEARNING_SAVE_IDLE_SEC))
    }
    var maxWords by remember {
        mutableIntStateOf(
            runCatching { SettingsPreferences.getLearningMaxWords(context) }
                .getOrDefault(WordLearningStore.DEFAULT_MAX_WORDS)
        )
    }
    var showMaxWordsDialog by remember { mutableStateOf(false) }
    var maxWordsDraft by remember { mutableStateOf("") }
    var bigramsPerWord by remember {
        mutableIntStateOf(
            runCatching { SettingsPreferences.getLearningBigramsPerWord(context) }
                .getOrDefault(WordLearningStore.DEFAULT_BIGRAMS_PER_WORD)
        )
    }
    var showBigramsDialog by remember { mutableStateOf(false) }
    var bigramsDraft by remember { mutableStateOf("") }
    // 用户词库里的词是否免于冷词淘汰（默认开）
    var protectUserDict by remember {
        mutableStateOf(
            runCatching { SettingsPreferences.isUserDictProtectionEnabled(context) }
                .getOrDefault(true)
        )
    }

    // 选择项不再就地铺开：一行一个入口，点开底部面板再选，页面始终能一屏看完
    var openPanel by remember { mutableStateOf(LearningPanel.NONE) }

    // 写偏好 + 立即推给运行中的输入法（会顺带按新上限裁剪），统计随即重算，界面数字与上限同步
    val applyMaxWords: (Int) -> Unit = { raw ->
        val target = raw.coerceIn(WordLearningStore.MIN_MAX_WORDS, WordLearningStore.MAX_MAX_WORDS)
        maxWords = target
        runCatching { SettingsPreferences.setLearningMaxWords(context, target) }
        val live = runCatching { WordLearningStore.applyMaxWordsToActive(target) }
            .getOrDefault(false)
        stats = null
        statsToken++
        if (!live) {
            Toast.makeText(context, tr(R.string.s_cibiao_xiacishengxiao), Toast.LENGTH_SHORT).show()
        }
    }
    // 搭配系数：写偏好 + 推给运行中的输入法（会立即按新上限裁剪），统计随后重算
    val applyBigramsPerWord: (Int) -> Unit = { raw ->
        val target = raw.coerceIn(
            WordLearningStore.MIN_BIGRAMS_PER_WORD,
            WordLearningStore.MAX_BIGRAMS_PER_WORD
        )
        bigramsPerWord = target
        runCatching { SettingsPreferences.setLearningBigramsPerWord(context, target) }
        val live = runCatching { WordLearningStore.applyBigramsPerWordToActive(target) }
            .getOrDefault(false)
        stats = null
        statsToken++
        if (!live) {
            Toast.makeText(context, tr(R.string.s_cibiao_xiacishengxiao), Toast.LENGTH_SHORT).show()
        }
    }
    val statsSnapshot = stats ?: WordLearningStore.Stats(0, 0)

    /**
     * 按最近 7 天的活动词数估「还要多久撞上限」。
     *
     * @return 预计天数；预估不出（没余量 / 近期无活动 / 读不到）时返回 null，界面就不显示这一行
     */
    fun estimateTrimDays(): Int? {
        val remaining = maxWords - statsSnapshot.words
        val active = recentActive ?: return null
        if (remaining <= 0 || active <= 0) return null
        return ((remaining.toLong() * 7 + active - 1) / active).toInt().coerceAtLeast(1)
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = { Text(tr(R.string.s_shuruxuexi)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = tr(R.string.s_fanhui)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                )
            )
        }
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                Text(
                    text = tr(R.string.s_shuruxuexi_jianjie),
                    style = MaterialTheme.typography.bodySmall,
                    color = settingsSecondaryColor()
                )
            }

            item {
                SettingsEntrySection(
                    title = tr(R.string.s_zidongjici_qiangdu),
                    summary = learningProfileTitle(profile),
                    onClick = { openPanel = LearningPanel.PROFILE },
                )
            }

            item {
                SettingsEntrySection(
                    title = tr(R.string.s_lianxiangxingwei),
                    summary = tr(
                        R.string.s_lianxiang_zhaiyao,
                        onOffText(spaceCommit),
                        onOffText(singleAssociation),
                        onOffText(generalAssociation)
                    ),
                    onClick = { openPanel = LearningPanel.ASSOCIATION },
                )
            }

            item {
                SettingsEntrySection(
                    title = tr(R.string.s_baocunshiji),
                    summary = saveIdleTitle(saveIdleSec),
                    onClick = { openPanel = LearningPanel.SAVE_IDLE },
                )
            }

            // 词表与搭配两套上限同属「学多少」，面板里按子标题分区
            item {
                SettingsEntrySection(
                    title = tr(R.string.s_rongshangxian),
                    summary = tr(
                        R.string.s_rongshangxian_zhaiyao,
                        maxWords.toString(),
                        bigramsPerWord.toString()
                    ),
                    onClick = { openPanel = LearningPanel.LIMITS },
                )
            }

            item {
                SettingsSection(title = tr(R.string.s_xuexishuju), content = {
                    // 固定词清单：让用户能核对到底是哪几条被保护，而不是只看到一个数字
                    learnedProtected?.size?.takeIf { it > 0 }?.let { fixed ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showProtectedList = true }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = tr(R.string.s_chakangudingci),
                                    style = MaterialTheme.typography.bodyLarge
                                )
                                Text(
                                    text = tr(R.string.s_gudingci_shuoming, fixed),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        SettingsRowDivider()
                    }
                    // 换设备或想回到默认排序时用：清掉词频与搭配，键盘在跑也一并清内存
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showClearConfirm = true }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = tr(R.string.s_qingchuxuexijilu),
                                style = MaterialTheme.typography.bodyLarge
                            )
                            Text(
                                text = when {
                                    stats == null -> tr(R.string.s_xuexijilu_duquzhong)
                                    statsSnapshot.words == 0 && statsSnapshot.bigrams == 0 ->
                                        tr(R.string.s_xuexijilu_weikong)
                                    else -> {
                                        // 一行读完：学了多少、离上限还差多少、其中几条已固定
                                        val remaining = (maxWords - statsSnapshot.words)
                                            .coerceAtLeast(0)
                                        val fixed = learnedProtected?.size ?: 0
                                        if (fixed > 0) {
                                            tr(
                                                R.string.s_xuexijilu_yuliang_guding,
                                                statsSnapshot.words,
                                                statsSnapshot.bigrams,
                                                remaining,
                                                fixed
                                            )
                                        } else {
                                            tr(
                                                R.string.s_xuexijilu_yuliang,
                                                statsSnapshot.words,
                                                statsSnapshot.bigrams,
                                                remaining
                                            )
                                        }
                                    }
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            // 余量太抽象，给个时间预期；7 天内没有活动就实话说不估算
                            estimateTrimDays()?.let { days ->
                                Text(
                                    text = if (days > 365) {
                                        tr(R.string.s_yuji_buhuichufa)
                                    } else {
                                        tr(R.string.s_yuji_shangxian, days)
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (statsSnapshot.trimmed > 0) {
                                Text(
                                    text = tr(
                                        R.string.s_yitaotai_tongji,
                                        statsSnapshot.trimmed,
                                        maxWords
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                })
            }
        }
    }

    when (openPanel) {
        LearningPanel.PROFILE -> LearningOptionSheet(
            title = tr(R.string.s_zidongjici_qiangdu),
            onDismiss = { openPanel = LearningPanel.NONE },
        ) {
            LearningProfile.all.forEachIndexed { index, option ->
                LearningProfileOptionRow(
                    title = learningProfileTitle(option),
                    subtitle = learningProfileSubtitle(option),
                    selected = option == profile,
                    onClick = {
                        profile = option
                        runCatching { SettingsPreferences.setLearningProfile(context, option) }
                    }
                )
                if (index != LearningProfile.all.lastIndex) SettingsRowDivider()
            }
        }

        LearningPanel.ASSOCIATION -> LearningOptionSheet(
            title = tr(R.string.s_lianxiangxingwei),
            onDismiss = { openPanel = LearningPanel.NONE },
        ) {
            LearningSwitchRow(
                title = tr(R.string.s_konggelianxiangci),
                subtitle = tr(R.string.s_konggelianxiangci_shuoming),
                checked = spaceCommit,
                onCheckedChange = {
                    spaceCommit = it
                    runCatching { SettingsPreferences.setSpaceCommitAssociationEnabled(context, it) }
                }
            )
            SettingsRowDivider()
            LearningSwitchRow(
                title = tr(R.string.s_dancilianxiang),
                subtitle = tr(R.string.s_dancilianxiang_shuoming),
                checked = singleAssociation,
                onCheckedChange = {
                    singleAssociation = it
                    runCatching { SettingsPreferences.setAssociationSingleMode(context, it) }
                }
            )
            SettingsRowDivider()
            LearningSwitchRow(
                title = tr(R.string.s_tongyong_lianxiang),
                subtitle = tr(R.string.s_tongyong_lianxiang_shuoming),
                checked = generalAssociation,
                onCheckedChange = {
                    generalAssociation = it
                    runCatching { SettingsPreferences.setGeneralAssociationEnabled(context, it) }
                }
            )
        }

        LearningPanel.SAVE_IDLE -> LearningOptionSheet(
            title = tr(R.string.s_baocunshiji),
            onDismiss = { openPanel = LearningPanel.NONE },
        ) {
            SAVE_IDLE_OPTIONS.forEachIndexed { index, option ->
                LearningProfileOptionRow(
                    title = saveIdleTitle(option),
                    subtitle = saveIdleSubtitle(option),
                    selected = option == saveIdleSec,
                    onClick = {
                        saveIdleSec = option
                        runCatching { SettingsPreferences.setLearningSaveIdleSec(context, option) }
                    }
                )
                if (index != SAVE_IDLE_OPTIONS.lastIndex) SettingsRowDivider()
            }
            if (powerSaveActive) {
                SettingsRowDivider()
                Text(
                    text = tr(R.string.s_shengdianmoshi_tishi),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                )
            }
        }

        LearningPanel.LIMITS -> LearningOptionSheet(
            title = tr(R.string.s_rongshangxian),
            onDismiss = { openPanel = LearningPanel.NONE },
        ) {
            Text(
                text = tr(R.string.s_cibiao_dangqian, statsSnapshot.words, maxWords),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            )
            Text(
                text = tr(
                    R.string.s_cibiao_dapei,
                    WordLearningStore.bigramCapFor(maxWords, bigramsPerWord).toString(),
                    bigramsPerWord.toString()
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            )
            Text(
                text = tr(R.string.s_cibiaoshangxian_jianjie),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            )
            // 用量压到上限 95% 时提前提醒：等到真开始淘汰冷词再说，用户只会觉得「候选变笨了」
            if (stats != null && statsSnapshot.words >= maxWords * 0.95f) {
                Text(
                    text = tr(R.string.s_cibiao_jinlin),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                )
            }
            LimitSubheading(tr(R.string.s_cibiaoshangxian))
            MAX_WORD_OPTIONS.forEach { option ->
                LearningProfileOptionRow(
                    title = maxWordsTitle(option),
                    subtitle = maxWordsSubtitle(option),
                    selected = maxWords == option,
                    onClick = { applyMaxWords(option) }
                )
                SettingsRowDivider()
            }
            // 自定义优先：预设之外允许输入任意条数，范围与学习库夹取保持一致
            LearningProfileOptionRow(
                title = tr(R.string.s_cibiao_zidingyi),
                subtitle = if (maxWords in MAX_WORD_OPTIONS) {
                    tr(R.string.s_cibiao_zidingyi_shuoming)
                } else {
                    tr(R.string.s_cibiao_tiao, maxWords)
                },
                selected = maxWords !in MAX_WORD_OPTIONS,
                onClick = {
                    maxWordsDraft = maxWords.toString()
                    showMaxWordsDialog = true
                }
            )
            SettingsRowDivider()
            LearningSwitchRow(
                title = tr(R.string.s_yonghuciku_miantaotai),
                subtitle = tr(R.string.s_yonghuciku_miantaotai_shuoming),
                checked = protectUserDict,
                onCheckedChange = {
                    protectUserDict = it
                    runCatching { SettingsPreferences.setUserDictProtectionEnabled(context, it) }
                }
            )
            LimitSubheading(tr(R.string.s_dapeishangxian))
            Text(
                text = tr(R.string.s_dapei_xishu_jianjie),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            )
            BIGRAM_OPTIONS.forEach { option ->
                LearningProfileOptionRow(
                    title = tr(R.string.s_dapei_xishu_title, option.toString()),
                    subtitle = bigramsSubtitle(option),
                    selected = bigramsPerWord == option,
                    onClick = { applyBigramsPerWord(option) }
                )
                SettingsRowDivider()
            }
            LearningProfileOptionRow(
                title = tr(R.string.s_dapei_zidingyi),
                subtitle = if (bigramsPerWord in BIGRAM_OPTIONS) {
                    tr(R.string.s_dapei_zidingyi_shuoming)
                } else {
                    tr(R.string.s_dapei_tiao, bigramsPerWord.toString())
                },
                selected = bigramsPerWord !in BIGRAM_OPTIONS,
                onClick = {
                    bigramsDraft = bigramsPerWord.toString()
                    showBigramsDialog = true
                }
            )
        }

        LearningPanel.NONE -> Unit
    }

    if (showMaxWordsDialog) {
        AlertDialog(
            onDismissRequest = { showMaxWordsDialog = false },
            title = { Text(tr(R.string.s_cibiaoshangxian)) },
            text = {
                OutlinedTextField(
                    value = maxWordsDraft,
                    onValueChange = { input ->
                        maxWordsDraft = input.filter { it.isDigit() }.take(5)
                    },
                    singleLine = true,
                    label = { Text(tr(R.string.s_cibiao_shuru_tishi)) },
                    supportingText = { Text(tr(R.string.s_cibiao_fanwei_tishi)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val value = maxWordsDraft.toIntOrNull()
                    if (value == null ||
                        value < WordLearningStore.MIN_MAX_WORDS ||
                        value > WordLearningStore.MAX_MAX_WORDS
                    ) {
                        Toast.makeText(context, tr(R.string.s_cibiao_fanwei_tishi), Toast.LENGTH_SHORT)
                            .show()
                    } else {
                        showMaxWordsDialog = false
                        applyMaxWords(value)
                    }
                }) {
                    Text(tr(R.string.s_queding))
                }
            },
            dismissButton = {
                TextButton(onClick = { showMaxWordsDialog = false }) {
                    Text(tr(R.string.s_quxiao))
                }
            }
        )
    }

    // 固定词清单：打开时才读词库，读完缓存到本页状态，反复开关不重读
    if (showProtectedList) {
        val all = protectedEntries
        LaunchedEffect(Unit) {
            if (protectedEntries == null) {
                protectedEntries = withContext(Dispatchers.IO) {
                    runCatching { UserDictProtection.entriesOrNull(context) }.getOrNull()
                }
            }
        }
        val learned = learnedProtected ?: emptySet()
        val fixed = all?.let { entries ->
            if (showAllProtected) entries else entries.filter { it.word in learned }
        }
        AlertDialog(
            onDismissRequest = { showProtectedList = false },
            title = { Text(tr(R.string.s_gudingci_biaoti, fixed?.size ?: learned.size)) },
            text = {
                when {
                    fixed == null -> Text(tr(R.string.s_gudingci_duquzhong))
                    all == null -> Text(tr(R.string.s_gudingci_duquzhong))
                    all.isEmpty() -> Text(tr(R.string.s_gudingci_kong))
                    fixed.isEmpty() -> Column {
                        Text(tr(R.string.s_gudingci_douweixueguo))
                        TextButton(onClick = { showAllProtected = true }) {
                            Text(tr(R.string.s_kansuoyou, all.size))
                        }
                    }
                    else -> Column {
                        TextButton(onClick = { showAllProtected = !showAllProtected }) {
                            Text(
                                if (showAllProtected) {
                                    tr(R.string.s_kanyixue, learned.size)
                                } else {
                                    tr(R.string.s_kansuoyou, all.size)
                                }
                            )
                        }
                        LazyColumn(modifier = Modifier.fillMaxWidth()) {
                            items(fixed.size) { index ->
                                val entry = fixed[index]
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = entry.word,
                                        style = MaterialTheme.typography.bodyLarge,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(
                                        text = entry.code,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showProtectedList = false }) {
                    Text(tr(R.string.s_quxiao))
                }
            }
        )
    }

    if (showBigramsDialog) {
        AlertDialog(
            onDismissRequest = { showBigramsDialog = false },
            title = { Text(tr(R.string.s_dapeishangxian)) },
            text = {
                OutlinedTextField(
                    value = bigramsDraft,
                    onValueChange = { input -> bigramsDraft = input.filter { it.isDigit() }.take(2) },
                    singleLine = true,
                    label = { Text(tr(R.string.s_dapei_shuru_tishi)) },
                    supportingText = { Text(tr(R.string.s_dapei_fanwei_tishi)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val value = bigramsDraft.toIntOrNull()
                    if (value == null ||
                        value < WordLearningStore.MIN_BIGRAMS_PER_WORD ||
                        value > WordLearningStore.MAX_BIGRAMS_PER_WORD
                    ) {
                        Toast.makeText(context, tr(R.string.s_dapei_fanwei_tishi), Toast.LENGTH_SHORT)
                            .show()
                    } else {
                        showBigramsDialog = false
                        applyBigramsPerWord(value)
                    }
                }) {
                    Text(tr(R.string.s_queding))
                }
            },
            dismissButton = {
                TextButton(onClick = { showBigramsDialog = false }) {
                    Text(tr(R.string.s_quxiao))
                }
            }
        )
    }

    // 二次确认：学习数据是不可逆的本地积累，误触一次等于把几个月的候选排序养成都清了。
    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text(tr(R.string.s_qingchuxuexijilu_queren)) },
            text = {
                Text(
                    tr(
                        R.string.s_qingchuxuexijilu_queren_shuoming,
                        statsSnapshot.words,
                        statsSnapshot.bigrams
                    )
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showClearConfirm = false
                    runCatching { WordLearningStore.clearAll(learningDir) }
                    // 清完立刻重算（走同一套 IO 路径），避免界面上还挂着旧数字
                    stats = null
                    statsToken++
                    Toast.makeText(
                        context,
                        tr(R.string.s_qingchuxuexijilu_wancheng),
                        Toast.LENGTH_SHORT
                    ).show()
                }) {
                    Text(tr(R.string.s_queding))
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) {
                    Text(tr(R.string.s_quxiao))
                }
            }
        )
    }
}

internal fun learningProfileTitle(profile: LearningProfile): String = when (profile) {
    LearningProfile.CONSERVATIVE -> tr(R.string.s_jici_baoshou)
    LearningProfile.BALANCED -> tr(R.string.s_jici_junheng)
    LearningProfile.AGGRESSIVE -> tr(R.string.s_jici_jiji)
}

internal fun learningProfileSubtitle(profile: LearningProfile): String = when (profile) {
    LearningProfile.CONSERVATIVE -> tr(R.string.s_jici_baoshou_shuoming)
    LearningProfile.BALANCED -> tr(R.string.s_jici_junheng_shuoming)
    LearningProfile.AGGRESSIVE -> tr(R.string.s_jici_jiji_shuoming)
}

/** 记词强度单选项（单选祖 + 标题/说明）。 */
@Composable
private fun LearningProfileOptionRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 8.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column(modifier = Modifier
            .weight(1f)
            .padding(start = 4.dp)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** 联想行为开关行。 */
@Composable
private fun LearningSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier
            .weight(1f)
            .padding(end = 12.dp)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

/** 词表上限预设（条）：覆盖「够用 / 默认 / 专业 / 大词量」四档，超出范围用自定义。 */
private val MAX_WORD_OPTIONS = listOf(3000, 5000, 10000, 20000)

/** 开关状态文案（折叠摘要用，两个字足够）。 */
private fun onOffText(enabled: Boolean): String =
    tr(if (enabled) R.string.s_kaiqi else R.string.s_guanbi)

/** 折叠组内的子标题（词表上限 / 搭配上限）。 */
@Composable
private fun LimitSubheading(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)
    )
}

/** 搭配系数预设：省内存 / 默认 / 弱搭配多一点 / 重度使用。 */
private val BIGRAM_OPTIONS = listOf(4, 8, 12, 16)

private fun bigramsSubtitle(perWord: Int): String = when (perWord) {
    4 -> tr(R.string.s_dapei_4_shuoming)
    12 -> tr(R.string.s_dapei_12_shuoming)
    16 -> tr(R.string.s_dapei_16_shuoming)
    else -> tr(R.string.s_dapei_8_shuoming)
}

private fun maxWordsTitle(words: Int): String = when (words) {
    3000 -> tr(R.string.s_cibiao_3000)
    10000 -> tr(R.string.s_cibiao_10000)
    20000 -> tr(R.string.s_cibiao_20000)
    else -> tr(R.string.s_cibiao_5000)
}

private fun maxWordsSubtitle(words: Int): String = when (words) {
    3000 -> tr(R.string.s_cibiao_3000_shuoming)
    10000 -> tr(R.string.s_cibiao_10000_shuoming)
    20000 -> tr(R.string.s_cibiao_20000_shuoming)
    else -> tr(R.string.s_cibiao_5000_shuoming)
}

/** 「保存时机」可选项（秒）。0 = 立即保存。 */
private val SAVE_IDLE_OPTIONS = listOf(0, 30, 60)

private fun saveIdleTitle(seconds: Int): String = when (seconds) {
    0 -> tr(R.string.s_baocun_liji)
    60 -> tr(R.string.s_baocun_60miao)
    else -> tr(R.string.s_baocun_30miao)
}

private fun saveIdleSubtitle(seconds: Int): String = when (seconds) {
    0 -> tr(R.string.s_baocun_liji_shuoming)
    60 -> tr(R.string.s_baocun_60miao_shuoming)
    else -> tr(R.string.s_baocun_30miao_shuoming)
}

/** 学习页上可点开的面板，一次只开一个。 */
private enum class LearningPanel { NONE, PROFILE, ASSOCIATION, SAVE_IDLE, LIMITS }

/**
 * 选项面板：底部抽屉，标题 + 可滚动选项。
 *
 * 选项一多时抽屉比就地展开更好用：页面本身不被撑长，回到列表还是原位置。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LearningOptionSheet(
    title: String,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 24.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)
            )
            content()
        }
    }
}
