package com.kingzcheung.xime.ui.settings

import com.kingzcheung.xime.i18n.tr

import android.content.Intent

import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.twotone.LibraryBooks
import androidx.compose.material.icons.twotone.Backup
import androidx.compose.material.icons.twotone.Ballot

import androidx.compose.material.icons.twotone.Build
import androidx.compose.material.icons.twotone.ContentPaste
import androidx.compose.material.icons.twotone.Info
import androidx.compose.material.icons.twotone.Keyboard
import androidx.compose.material.icons.automirrored.twotone.MenuBook
import androidx.compose.material.icons.twotone.KeyboardAlt
import androidx.compose.material.icons.twotone.Palette
import androidx.compose.material.icons.twotone.TableChart
import androidx.compose.material.icons.twotone.ToggleOn
import androidx.compose.material.icons.twotone.Translate
import androidx.compose.material.icons.twotone.TypeSpecimen
import androidx.compose.material.icons.twotone.Vibration
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MediumTopAppBar
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusEvent
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.kingzcheung.xime.R
import com.kingzcheung.xime.settings.SettingsPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsMainContent(
    onNavigateToSchema: () -> Unit,
    onNavigateToTheme: () -> Unit,
    onNavigateToKeyEffect: () -> Unit,
    onNavigateToLayoutDisplay: () -> Unit,
    onNavigateToDictionary: () -> Unit,
    onNavigateToFuzzyPinyin: () -> Unit = {},
    onNavigateToAbout: () -> Unit,
    onNavigateToClipboard: () -> Unit = {},
    onNavigateToBackup: () -> Unit = {},
    onNavigateToLearning: () -> Unit = {}
) {
    val context = LocalContext.current
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            MediumTopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    scrolledContainerColor = MaterialTheme.colorScheme.surface,
                    navigationIconContentColor = Color.Unspecified,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                    actionIconContentColor = Color.Unspecified
                ),
                scrollBehavior = scrollBehavior
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .nestedScroll(scrollBehavior.nestedScrollConnection)
                .consumeWindowInsets(innerPadding)
                .padding(horizontal = 16.dp)
                .imePadding(),
            contentPadding = innerPadding,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                SettingsSection(title = tr(R.string.s_shurufa), content = {
                    SettingsItem(
                        icon = Icons.TwoTone.Keyboard,
                        title = tr(R.string.s_qiyongshurufa),
                        subtitle = tr(R.string.s_zaixitongshezhizhongqiyongxima_44550),
                        onClick = {
                            val intent = Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)
                            context.startActivity(intent)
                        }
                    )
                    SettingsRowDivider()
                    SettingsItem(
                        icon = Icons.TwoTone.ToggleOn,
                        title = tr(R.string.s_xuanzeshurufa),
                        subtitle = tr(R.string.s_jiangximasheweidangqianshurufa),
                        onClick = {
                            val imm = context.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) 
                                as InputMethodManager
                            imm.showInputMethodPicker()
                        }
                    )
                    SettingsRowDivider()
                    // 旋转后 Activity/Compose 重建会丢焦点，键盘跟着收起；
                    // 用 rememberSaveable 记住「刚才在打字」，重建后主动夺回焦点。
                    var testText by rememberSaveable { mutableStateOf("") }
                    var isFocused by rememberSaveable { mutableStateOf(false) }
                    val testFieldFocus = remember { FocusRequester() }
                    LaunchedEffect(Unit) {
                        if (isFocused) runCatching { testFieldFocus.requestFocus() }
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .onFocusEvent { isFocused = it.isFocused }
                                .clip(RoundedCornerShape(28.dp))
                                .background(
                                    if (isFocused) MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                                    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.04f)
                                )
                                .padding(horizontal = 16.dp, vertical = 14.dp)
                        ) {
                            BasicTextField(
                                value = testText,
                                onValueChange = { testText = it },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(testFieldFocus),
                                textStyle = MaterialTheme.typography.bodyMedium.copy(
                                    color = MaterialTheme.colorScheme.onSurface
                                ),
                                singleLine = false,
                                maxLines = 3,
                                decorationBox = { innerTextField ->
                                    Box {
                                        if (testText.isEmpty() && !isFocused) {
                                            Text(
                                                tr(R.string.s_dianjicichukaishishuruceshi),
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = settingsSecondaryColor().copy(alpha = 0.6f)
                                            )
                                        }
                                        innerTextField()
                                    }
                                }
                            )
                        }
                        if (testText.isNotEmpty()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 8.dp),
                                horizontalArrangement = Arrangement.End
                            ) {
                                TextButton(onClick = { testText = "" }) {
                                    Text(
                                        tr(R.string.s_qingchu),
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                }
                            }
                        }
                    }
                })
            }

            item {
                SettingsSection(title = stringResource(R.string.settings_section_appearance), content = {
                    SettingsItem(
                        icon = Icons.TwoTone.Palette,
                        title = tr(R.string.s_zhutiyudingzhi),
                        subtitle = tr(R.string.s_zidingyiwaiguanheyangshi),
                        onClick = onNavigateToTheme,
                        showArrow = true
                    )
                    SettingsRowDivider()
                    SettingsItem(
                        icon = Icons.TwoTone.Vibration,
                        title = tr(R.string.s_anjianxiaoguo),
                        subtitle = tr(R.string.s_anjianyinxiaohezhendongfankui),
                        onClick = onNavigateToKeyEffect,
                        showArrow = true
                    )
                    SettingsRowDivider()
                    SettingsItem(
                        icon = Icons.TwoTone.TableChart,
                        title = tr(R.string.s_bujuyuxianshi),
                        subtitle = tr(R.string.s_houxuancixianshi_jianpanbujudeng),
                        onClick = onNavigateToLayoutDisplay,
                        showArrow = true
                    )
                })
            }

            item {
                SettingsSection(title = tr(R.string.s_fanganyuciku), content = {
                    SettingsItem(
                        icon = Icons.TwoTone.KeyboardAlt,
                        title = tr(R.string.s_shurufangan),
                        subtitle = tr(R.string.s_guanlishurufangan),
                        onClick = onNavigateToSchema,
                        showArrow = true
                    )
                    SettingsRowDivider()
                    SettingsItem(
                        icon = Icons.TwoTone.Ballot,
                        title = tr(R.string.s_cikuguanli),
                        subtitle = tr(R.string.s_yonghuciku_kuaijieduanyuyuciti_be6d2),
                        onClick = onNavigateToDictionary,
                        showArrow = true
                    )
                    SettingsRowDivider()
                    // 模糊拼音改的是全拼方案的拼写规则（写 custom.yaml、需部署），归方案类
                    SettingsItem(
                        icon = Icons.TwoTone.Translate,
                        title = tr(R.string.s_mohupinyin),
                        subtitle = tr(R.string.s_mohupinyin_jianjie),
                        onClick = onNavigateToFuzzyPinyin,
                        showArrow = true
                    )
                    SettingsRowDivider()
                    // 输入学习收纳成独立页：三档单选 + 两个联想开关 + 清除记录，
                    // 放在首页会把整页撑长，这里只留一行入口。
                    SettingsItem(
                        icon = Icons.AutoMirrored.TwoTone.MenuBook,
                        title = tr(R.string.s_shuruxuexi),
                        subtitle = tr(R.string.s_shuruxuexi_jianjie),
                        onClick = onNavigateToLearning,
                        showArrow = true
                    )
                })
            }

            item {
                // 分组含"本地数据/数据流向"设置：剪贴板（内容与同步）、设备互联（配对）、
                // 词典与配置的同步备份。设备互联虽然也服务于剪贴板同步，但配对是独立任务，
                // 需要从主设置页一键直达；埋在 剪贴板 → 剪贴板同步 第三层时几乎找不到入口。
                SettingsSection(title = tr(R.string.s_shujuyutongbu), content = {
                    SettingsItem(
                        icon = Icons.TwoTone.ContentPaste,
                        title = tr(R.string.s_jiantieban),
                        subtitle = tr(R.string.s_tupianjilu_tijixianzhi_zhanyon_fa4c6),
                        onClick = onNavigateToClipboard,
                        showArrow = true
                    )
                    SettingsRowDivider()
                    SettingsItem(
                        icon = Icons.TwoTone.Backup,
                        title = tr(R.string.s_tongbuyubeifen),
                        subtitle = tr(R.string.s_duoshebeicidianhutongyupeizhib_1efa8),
                        onClick = onNavigateToBackup,
                        showArrow = true
                    )
                })
            }

            item {
                SettingsSection(title = tr(R.string.s_guanyu), content = {
                    SettingsItem(
                        icon = Icons.TwoTone.Info,
                        title = tr(R.string.s_banbenyuxinxi),
                        subtitle = tr(R.string.s_banbenxinxi_kaifazhe_lianxifangshi),
                        onClick = onNavigateToAbout,
                        showArrow = true
                    )
                })
            }
        }
    }
}
