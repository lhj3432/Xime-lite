package com.kingzcheung.xime.ui.settings

import android.widget.Toast
import com.kingzcheung.xime.R
import com.kingzcheung.xime.i18n.tr

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import androidx.compose.ui.unit.dp
import com.kingzcheung.xime.learning.LearningProfile
import com.kingzcheung.xime.learning.WordLearningStore
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kingzcheung.xime.settings.SettingsPreferences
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
    val learningDir = remember { File(context.filesDir, "learning") }
    // 统计必须在 IO 线程算：满量学习库是 5000 词条 + 4 万搭配，
    // 在组合期同步扫文件会卡住首帧。null 表示「还没算出来」。
    var stats by remember { mutableStateOf<WordLearningStore.Stats?>(null) }
    var statsToken by remember { mutableIntStateOf(0) }
    LaunchedEffect(statsToken) {
        stats = withContext(Dispatchers.IO) {
            runCatching { WordLearningStore.stats(learningDir) }.getOrNull()
        } ?: WordLearningStore.Stats(0, 0)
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
    val statsSnapshot = stats ?: WordLearningStore.Stats(0, 0)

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
                SettingsSection(title = tr(R.string.s_zidongjici_qiangdu), content = {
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
                        if (index != LearningProfile.all.lastIndex) {
                            SettingsRowDivider()
                        }
                    }
                })
            }

            item {
                SettingsSection(title = tr(R.string.s_lianxiangxingwei), content = {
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
                })
            }

            item {
                SettingsSection(title = tr(R.string.s_baocunshiji), content = {
                    SAVE_IDLE_OPTIONS.forEachIndexed { index, option ->
                        LearningProfileOptionRow(
                            title = saveIdleTitle(option),
                            subtitle = saveIdleSubtitle(option),
                            selected = option == saveIdleSec,
                            onClick = {
                                saveIdleSec = option
                                runCatching {
                                    SettingsPreferences.setLearningSaveIdleSec(context, option)
                                }
                            }
                        )
                        if (index != SAVE_IDLE_OPTIONS.lastIndex) {
                            SettingsRowDivider()
                        }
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
                })
            }

            item {
                SettingsSection(title = tr(R.string.s_xuexishuju), content = {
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
                                    else -> tr(
                                        R.string.s_xuexijilu_tongji,
                                        statsSnapshot.words,
                                        statsSnapshot.bigrams
                                    )
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (statsSnapshot.trimmed > 0) {
                                Text(
                                    text = tr(
                                        R.string.s_yitaotai_tongji,
                                        statsSnapshot.trimmed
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
