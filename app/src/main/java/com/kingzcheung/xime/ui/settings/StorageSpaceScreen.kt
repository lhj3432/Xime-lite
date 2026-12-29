package com.kingzcheung.xime.ui.settings

import com.kingzcheung.xime.R

import com.kingzcheung.xime.i18n.tr

import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.twotone.Archive
import androidx.compose.material.icons.twotone.CloudDownload
import androidx.compose.material.icons.twotone.DataObject
import androidx.compose.material.icons.twotone.Description
import androidx.compose.material.icons.twotone.Folder
import androidx.compose.material.icons.twotone.Memory
import androidx.compose.material.icons.twotone.Schedule
import androidx.compose.material.icons.twotone.School
import androidx.compose.material.icons.twotone.Storage
import androidx.compose.material.icons.twotone.Widgets
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.kingzcheung.xime.settings.StorageStats
import com.kingzcheung.xime.viewmodel.StorageSpaceViewModel

/**
 * 存储空间（设置 → 关于 → 存储空间）：分类统计数据目录占用。
 *
 * 顶部卡片展示的是「可清理占用」——只有能就地清掉的类目才计入合计；卡片里再给
 * 「一键清理」按顺序清掉所有可清理项。不参与一键清理的类目压在页面最下方：学习记录
 * 可逐项清理，方案与词库只读展示并可跳转词库页；其他数据不出行，只在「不可清理占用」
 * 那一行里体现体积。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StorageSpaceScreen(
    onBack: () -> Unit,
    onOpenDictionary: () -> Unit = {},
) {
    val context = LocalContext.current
    val viewModel: StorageSpaceViewModel = viewModel()
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    val cleaningId by viewModel.cleaningId.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()

    var pendingClear by remember { mutableStateOf<StorageStats.Category?>(null) }
    var pendingClearAll by remember { mutableStateOf(false) }

    // 从插件/方案等页面返回后数字可能已经变了，回到前台就重新扫一次
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.refresh()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(message) {
        if (message != null) {
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            viewModel.consumeMessage()
        }
    }

    pendingClear?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingClear = null },
            title = { Text(tr(R.string.s_qingli, target.title)) },
            text = { Text(clearConfirmText(target.id)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.clear(target.id, target.title)
                        pendingClear = null
                    }
                ) { Text(tr(R.string.s_qingli_2)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingClear = null }) { Text(tr(R.string.s_quxiao)) }
            }
        )
    }

    if (pendingClearAll) {
        AlertDialog(
            onDismissRequest = { pendingClearAll = false },
            title = { Text(tr(R.string.s_yijianqingli)) },
            text = { Text(tr(R.string.s_yijianqingli_queren)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.clearAll()
                        pendingClearAll = false
                    }
                ) { Text(tr(R.string.s_qingli_2)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingClearAll = false }) { Text(tr(R.string.s_quxiao)) }
            }
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = { Text(tr(R.string.s_cunchukongjian)) },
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
        val list = categories
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
                ) {
                    Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                        Text(
                            text = tr(R.string.s_keqinglizhanyong),
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        if (list == null) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = tr(R.string.s_zhengzaisaomiao),
                                    fontSize = 13.sp,
                                    color = settingsSecondaryColor()
                                )
                            }
                        } else {
                            val clearable = StorageStats.clearableSize(list)
                            // 没有清理动作的类目合计（方案词库 + 其他数据）
                            val unclearableSize = list.filter { !it.clearable }.sumOf { it.sizeBytes }
                            // 一键清理放卡片右侧：左侧是数字与说明，右侧是唯一动作
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = Formatter.formatFileSize(context, clearable),
                                        fontSize = 24.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = tr(
                                            R.string.s_gongzhanyong,
                                            Formatter.formatFileSize(context, StorageStats.totalSize(list)),
                                        ),
                                        fontSize = 12.sp,
                                        color = settingsSecondaryColor()
                                    )
                                    // 明细加起来会比「共占」小：差额是方案词库、其他数据这类
                                    // 没有清理动作的类目，单独点明才不会让人以为数字算错了
                                    if (unclearableSize > 0) {
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = tr(
                                                R.string.s_bukeqingli_zhanyong,
                                                Formatter.formatFileSize(context, unclearableSize)
                                            ),
                                            fontSize = 12.sp,
                                            color = settingsSecondaryColor()
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = tr(R.string.s_keqinglizhanyong_shuoming),
                                        fontSize = 12.sp,
                                        color = settingsSecondaryColor(),
                                        lineHeight = 16.sp
                                    )
                                    if (clearable == 0L) {
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = tr(R.string.s_zanwukeqinglineirong),
                                            fontSize = 12.sp,
                                            color = settingsSecondaryColor()
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                TextButton(
                                    enabled = cleaningId == null && clearable > 0,
                                    onClick = { pendingClearAll = true },
                                ) {
                                    if (cleaningId == StorageSpaceViewModel.CLEAR_ALL_ID) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(14.dp),
                                            strokeWidth = 2.dp
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(tr(R.string.s_zhengzaisaomiao))
                                    } else {
                                        Text(tr(R.string.s_yijianqingli))
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (list != null) {
                // 分区：参与一键清理的在上，只能逐项清理的压在页面最下方——两者规则不同，
                // 混在一张卡里用户会以为「一键清理」也会动到学习记录。
                // 不可清理的类目（方案与词库、其他数据）不进入列表：它们没有可执行动作，
                // 列出来只会让人反复点；其体积仍计入上方的「本地数据共占」合计。
                val clearable = list.filter { it.clearAllEligible }
                // 底部区：不参与一键清理的全部类目。学习记录可逐项清理，
                // 方案与词库只读展示（点进去看词库），比彻底隐藏有用得多
                val manualOnly = list.filter { !it.clearAllEligible }

                if (clearable.isNotEmpty()) {
                    item { SectionLabel(tr(R.string.s_keqingli_fenqu)) }
                    item {
                        StorageCategoryCard(
                            categories = clearable,
                            cleaningId = cleaningId,
                            onClear = { pendingClear = it }
                        )
                    }
                }
                if (manualOnly.isNotEmpty()) {
                    item {
                        SectionLabel(
                            text = tr(R.string.s_buzaiyijian_qingli),
                            subtitle = tr(R.string.s_buzaiyijian_qingli_shuoming)
                        )
                    }
                    item {
                        StorageCategoryCard(
                            categories = manualOnly,
                            cleaningId = cleaningId,
                            onClear = { pendingClear = it },
                            onOpenCategory = { category ->
                                if (category.id == StorageStats.ID_SCHEMAS) onOpenDictionary()
                            }
                        )
                    }
                }
            }
        }
    }
}

private fun categoryIcon(id: String): ImageVector = when (id) {
    StorageStats.ID_MODELS -> Icons.TwoTone.Memory
    StorageStats.ID_SCHEMA_CACHE -> Icons.TwoTone.CloudDownload
    StorageStats.ID_SCHEMAS -> Icons.TwoTone.Description
    StorageStats.ID_MARKET_PACKAGES -> Icons.TwoTone.Archive
    StorageStats.ID_CLIPBOARD -> Icons.TwoTone.Widgets
    StorageStats.ID_LEARNING -> Icons.TwoTone.School
    StorageStats.ID_LOGS -> Icons.TwoTone.Schedule
    StorageStats.ID_CACHE -> Icons.TwoTone.Folder
    else -> Icons.TwoTone.DataObject
}

/** 剪贴板类目清理确认文案（清理剪贴板历史的唯一入口：关于 → 存储空间）。 */
internal fun clipboardClearConfirmText(): String =
    tr(R.string.s_jiangqingkongbendijiantiebanli_c4244)

private fun clearConfirmText(id: String): String = when (id) {
    StorageStats.ID_MODELS ->
        tr(R.string.s_jiangshanchusuoyouyixiazaideli_16cee)
    StorageStats.ID_SCHEMA_CACHE ->
        tr(R.string.s_jiangshanchushurufangandebiany_b1f06)
    StorageStats.ID_MARKET_PACKAGES ->
        tr(R.string.s_jiangshanchufanganshichangzhon_72ec1)
    StorageStats.ID_CLIPBOARD -> clipboardClearConfirmText()
    StorageStats.ID_LEARNING -> tr(R.string.s_jiangqingchubendixuexijilu)
    StorageStats.ID_LOGS ->
        tr(R.string.s_jiangshanchulishiyunxingrizhi_83024)
    StorageStats.ID_CACHE ->
        tr(R.string.s_jiangshanchutupianyulinshiwenj_f20ba)
    else -> tr(R.string.s_quedingqinglima)
}

/** 分组小标题：可带一句说明，避免在列表里堆说明文字。 */
@Composable
private fun SectionLabel(text: String, subtitle: String? = null) {
    Column(modifier = Modifier.padding(top = 8.dp, start = 4.dp, end = 4.dp)) {
        Text(
            text = text,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = settingsSecondaryColor()
        )
        if (subtitle != null) {
            Text(
                text = subtitle,
                fontSize = 12.sp,
                color = settingsSecondaryColor(),
                lineHeight = 16.sp
            )
        }
    }
}

/** 一组类目：同一张卡里逐行列出，行间用缩进分割线（两类分区共用）。 */
@Composable
private fun StorageCategoryCard(
    categories: List<StorageStats.Category>,
    cleaningId: String?,
    onClear: (StorageStats.Category) -> Unit,
    /** 只读行（没有清理动作）被点击时回调，null 表示整卡不带跳转。 */
    onOpenCategory: ((StorageStats.Category) -> Unit)? = null,
) {
    val context = LocalContext.current
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column {
            categories.forEachIndexed { index, category ->
                if (index > 0) {
                    SettingsRowDivider(startPadding = 52.dp)
                }
                val openable = onOpenCategory != null && !category.clearable
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (openable) {
                                Modifier.clickable { onOpenCategory?.invoke(category) }
                            } else {
                                Modifier
                            }
                        )
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = categoryIcon(category.id),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = category.title,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = category.description,
                            fontSize = 12.sp,
                            color = settingsSecondaryColor(),
                            lineHeight = 16.sp
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = Formatter.formatFileSize(context, category.sizeBytes),
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (category.clearable) {
                        TextButton(
                            enabled = cleaningId == null,
                            onClick = { onClear(category) }
                        ) {
                            if (cleaningId == category.id) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Text(tr(R.string.s_qingli_2))
                            }
                        }
                    }
                }
            }
        }
    }
}
