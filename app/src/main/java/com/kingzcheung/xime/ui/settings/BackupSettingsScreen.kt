package com.kingzcheung.xime.ui.settings

import com.kingzcheung.xime.R
import com.kingzcheung.xime.i18n.tr

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.twotone.Backup
import androidx.compose.material.icons.twotone.MenuBook
import androidx.compose.material.icons.twotone.Restore
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.kingzcheung.xime.dictionary.DictExportManager
import com.kingzcheung.xime.settings.BackupManager
import com.kingzcheung.xime.settings.RimeExportManager
import com.kingzcheung.xime.settings.SettingsPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 备份与恢复（离线构建）。
 *
 * 原页面以「备份插件（WebDAV / S3 等云端通道）」为核心，这些通道全部依赖网络，
 * 已随离线化移除，因此本页只保留**完全本地**的两条路径：
 * 1. 备份全部数据：把 rime 配置、方案、自造词快照与插件包流式打包成 zip 写入系统下载目录；
 * 2. 备份词库：把导入词库生成的派生词典合并成**一个**文本词库写入下载目录，
 *    之后可在「词库管理 → 导入词库」里原样再导入（见 [DictExportManager]）；
 * 3. 恢复到本机：从本地文件选择器挑一个备份包覆盖式恢复。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupSettingsContent(
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var isWorking by remember { mutableStateOf(false) }
    var lastBackupAt by remember { mutableStateOf(SettingsPreferences.getLastBackupAt(context)) }

    val timeFormatter = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()) }

    val restoreLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null || isWorking) return@rememberLauncherForActivityResult
        isWorking = true
        scope.launch {
            val result = withContext(Dispatchers.IO) { BackupManager.importLocal(context, uri) }
            isWorking = false
            val message = result.fold(
                onSuccess = { tr(R.string.s_huifuwancheng_zhongqiyingyongh_d8f09) },
                onFailure = { tr(R.string.s_huifushibai, it.message ?: "") },
            )
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = { Text(tr(R.string.s_beifenyuhuifu)) },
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
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = tr(R.string.s_benjibeifen),
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = tr(R.string.s_beifen_shuoming_offline),
                            style = MaterialTheme.typography.bodySmall,
                            color = settingsSecondaryColor()
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = if (lastBackupAt > 0L) {
                                tr(R.string.s_shangcibeifen, timeFormatter.format(Date(lastBackupAt)))
                            } else {
                                tr(R.string.s_haiweibeifen)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = settingsSecondaryColor()
                        )
                    }
                }
            }

            item {
                SettingsItem(
                    icon = Icons.TwoTone.Backup,
                    title = tr(R.string.s_lijibeifen),
                    subtitle = tr(R.string.s_daochudaoxiazaimulu),
                    onClick = {
                        if (isWorking) return@SettingsItem
                        isWorking = true
                        scope.launch {
                            val result = withContext(Dispatchers.IO) { RimeExportManager.exportArchive(context) }
                            isWorking = false
                            result.fold(
                                onSuccess = { export ->
                                    lastBackupAt = SettingsPreferences.getLastBackupAt(context)
                                    Toast.makeText(
                                        context,
                                        "${tr(R.string.s_beifenwancheng)}: ${export.fileName}",
                                        Toast.LENGTH_LONG
                                    ).show()
                                },
                                onFailure = { e ->
                                    Toast.makeText(
                                        context,
                                        tr(R.string.s_daochushibai, e.message ?: ""),
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            )
                        }
                    },
                    showArrow = true
                )
            }

            item {
                SettingsItem(
                    icon = Icons.TwoTone.MenuBook,
                    title = tr(R.string.s_beifenciku),
                    subtitle = tr(R.string.s_beifenciku_shuoming),
                    onClick = {
                        if (isWorking) return@SettingsItem
                        isWorking = true
                        scope.launch {
                            // 有没有可备份的东西由导出逻辑自己判断（导入词库/用户词库/快捷短语三类）
                            val result = withContext(Dispatchers.IO) { DictExportManager.export(context) }
                            isWorking = false
                            result.fold(
                                onSuccess = { backup ->
                                    // 词库与学习库可能只导出了其中一份（另一个为空），按实际情况拼提示
                                    val lines = buildList {
                                        backup.fileName?.let { name ->
                                            add(
                                                "${tr(R.string.s_cikubeifenwancheng)}: $name\n" + tr(
                                                    R.string.s_gongx_tiaociku,
                                                    backup.entryCount.toString(),
                                                    backup.dictCount.toString(),
                                                    backup.userDictEntryCount.toString(),
                                                    backup.phraseCount.toString(),
                                                )
                                            )
                                        }
                                        backup.learningFileName?.let { name ->
                                            add(
                                                tr(
                                                    R.string.s_xuexikubeifenwancheng,
                                                    name,
                                                    backup.learningWords.toString(),
                                                    backup.learningBigrams.toString(),
                                                )
                                            )
                                        }
                                    }
                                    Toast.makeText(
                                        context,
                                        lines.joinToString("\n"),
                                        Toast.LENGTH_LONG
                                    ).show()
                                },
                                onFailure = { e ->
                                    Toast.makeText(
                                        context,
                                        tr(R.string.s_cikubeifenshibai, e.message ?: ""),
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            )
                        }
                    },
                    showArrow = true
                )
            }

            item {
                SettingsItem(
                    icon = Icons.TwoTone.Restore,
                    title = tr(R.string.s_huifudaobenji),
                    subtitle = tr(R.string.s_huifugai_rime_muluxiatongmingp_8d548),
                    onClick = {
                        if (!isWorking) restoreLauncher.launch(arrayOf("application/zip", "*/*"))
                    },
                    showArrow = true
                )
            }

            if (isWorking) {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        CircularProgressIndicator()
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = tr(R.string.s_chulizhong),
                            style = MaterialTheme.typography.bodySmall,
                            color = settingsSecondaryColor()
                        )
                    }
                }
            }
        }
    }
}