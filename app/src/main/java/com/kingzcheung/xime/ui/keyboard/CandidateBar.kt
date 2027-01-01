package com.kingzcheung.xime.ui.keyboard

import com.kingzcheung.xime.i18n.tr

import android.annotation.SuppressLint
import android.view.WindowManager
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.twotone.Image
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import coil.compose.AsyncImage
import com.kingzcheung.xime.R
import com.kingzcheung.xime.clipboard.ClipboardItem
import com.kingzcheung.xime.keyboard.KeyboardPage
import com.kingzcheung.xime.keyboard.OverlayRoute
import com.kingzcheung.xime.keyboard.PanelType
import com.kingzcheung.xime.keyboard.ToolbarAction
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.ui.CLIPBOARD_CHIP_MAX_PX
import com.kingzcheung.xime.ui.rememberClipboardImageRequest
import java.io.File

@Immutable
data class CandidateBarVisuals(
    val backgroundColor: Color,
    val textColor: Color,
    val dividerColor: Color,
    val accentColor: Color = Color(0xFF1A73E8),
    val selectedTextColor: Color = Color(0xFF1A73E8),
    /** 选中候选的背景色；Unspecified 时按强调色 20% 透明派生。 */
    val selectedBackgroundColor: Color = Color.Unspecified,
    val isDarkTheme: Boolean = false,
    /** 按键底色：深色下圆形图标按钮与按键同材质（半透明白叠在键盘背景上）。 */
    val keyBgColor: Color = Color.Unspecified,
)

/**
 * 候选栏条目：候选与联想词同处一条横向列表，靠下标区分点选去向
 * （候选走引擎下标，联想词走联想列表下标）。
 */
internal data class CandidateBarEntry(
    val text: String,
    /** 引擎候选下标；联想词为 -1 */
    val candidateIndex: Int = -1,
    /** 联想词下标；候选为 -1 */
    val associationIndex: Int = -1,
    /** 剪贴板图片候选（非图片位为 null） */
    val image: ClipboardItem? = null,
) {
    val isAssociation: Boolean get() = associationIndex >= 0
}

/** 联想词在候选栏里的落位结果：能显示哪些、是否有塞不下的。 */
internal data class AssociationFit(
    val shown: List<String>,
    val truncated: Boolean,
)

/**
 * 按剩余宽度给联想词落位：能塞几条塞几条，塞不下的置 [AssociationFit.truncated]
 * （由右侧展开按钮兜底，展开页里联想词与候选同流，一个都不丢）。
 *
 * [moreSlotPx] 是展开箭头的槽位宽：只有**确实塞不下**时才从可用宽度里扣掉它——
 * 一条都截断不了就不扣，整行宽度全给联想词，右侧不留空位。
 * 纯函数，可 JVM 单测。
 */
internal fun fitAssociation(
    associations: List<String>,
    hasCandidates: Boolean,
    measureText: (String) -> Float,
    candidateWidthPx: Float,
    rowWidthPx: Float,
    itemPaddingPx: Float,
    spacingPx: Float,
    dividerPx: Float,
    moreSlotPx: Float = 0f,
): AssociationFit {
    fun fitWithin(widthPx: Float): AssociationFit {
        val available = if (hasCandidates) widthPx - candidateWidthPx - dividerPx else widthPx
        var used = 0f
        val shown = mutableListOf<String>()
        for (word in associations) {
            val width = measureText(word) + itemPaddingPx + if (shown.isEmpty()) 0f else spacingPx
            if (used + width <= available) {
                used += width
                shown += word
            } else {
                break
            }
        }
        return AssociationFit(shown = shown, truncated = shown.size < associations.size)
    }
    val full = fitWithin(rowWidthPx)
    if (!full.truncated || moreSlotPx <= 0f) return full
    return fitWithin(rowWidthPx - moreSlotPx)
}

data class CandidateBarCallbacks(
    val onCandidateSelect: (Int) -> Unit,
    val onLogoClick: (() -> Unit)? = null,
    val onBack: (() -> Unit)? = null,
    val onHideKeyboard: (() -> Unit)? = null,
    val onShowMoreCandidates: (() -> Unit)? = null,
    val onInputTextClick: (() -> Unit)? = null,
    val onAssociationSelect: ((Int) -> Unit)? = null,
    /** 联想词在栏内实际显示的条数：展开页据此跳过栏内已显示的部分，不重复展示 */
    val onAssociationShownCount: ((Int) -> Unit)? = null,
    // 长按候选：抛事件给宿主（键盘视图内弹确认覆盖层，不弹独立窗口——
    // 焦点型弹窗会抢焦点导致 IME 被系统收起）。
    val onCandidateLongPress: ((Int) -> Unit)? = null,
)

@Composable
fun CandidateBar(
    state: CandidateBarState,
    page: KeyboardPage = KeyboardPage.Main(com.kingzcheung.xime.keyboard.MainType.FULL),
    candidatePageExpanded: Boolean = false,
    toolbarActions: List<ToolbarAction> = emptyList(),
    visuals: CandidateBarVisuals,
    callbacks: CandidateBarCallbacks,
    inlineSuggestions: List<*> = listOf<Any>(),
    @SuppressLint("ModifierParameter") modifier: Modifier = Modifier,
    isFloatingMode: Boolean = false,
    /** 剪贴板图片候选 → 本地文件（null 时渲染占位图标）。 */
    clipboardImageFileOf: ((ClipboardItem) -> File?)? = null,
) {
    val configuration = LocalConfiguration.current
    val isLandscape = !isFloatingMode && configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    // 统一 8dp 靠边；横屏挖孔/导航栏的物理避让由服务层内容容器的边衬区 padding 统一处理，
    // 不再叠加手机横屏专用的 50dp 缩进
    val horizontalPadding = 8.dp
    val context = LocalContext.current

    // 圆形图标按钮底色（logo / 返回 / 收起）：深色下与按键同材质——按键就是半透明白叠在
    // 键盘背景上；若仍用 surface 与 primary 混色，surface 在深色下只有 6% 亮度，混出的圆底
    // 与键盘背景几乎同色，圆底等于不存在。亮色下按键是纯白，图标按钮改用混合色更耐看。
    // 统一限制最大不透明度：图片/渐变/彩色键盘背景下不形成实心圆，透出背景更自然。
    val iconButtonBase = if (visuals.isDarkTheme && visuals.keyBgColor != Color.Unspecified) {
        visuals.keyBgColor
    } else {
        androidx.compose.ui.graphics.lerp(
            MaterialTheme.colorScheme.surface,
            MaterialTheme.colorScheme.primary,
            0.15f
        )
    }
    val iconButtonContainer = iconButtonBase.copy(
        alpha = iconButtonBase.alpha.coerceAtMost(0.5f)
    )
    val iconButtonTint = MaterialTheme.colorScheme.onSurfaceVariant
    val showComments = SettingsPreferences.showCandidateComments(context)
    val inputTextLocation = SettingsPreferences.getInputTextLocation(context)
    val showInputBoxStyle = inputTextLocation == SettingsPreferences.INPUT_TEXT_INPUT_BOX
    val candidateTextSize = SettingsPreferences.getCandidateTextSize(context)
    val candidateFontFamily = AppFonts.candidateFontFamily
    val commentFontFamily = AppFonts.commentFontFamily

    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val itemPaddingPx = with(density) { 8.dp.toPx() }
    val spacingPx = with(density) { 4.dp.toPx() }

    val screenWidthPx = with(density) { LocalConfiguration.current.screenWidthDp.dp.toPx() }
    // 左右各 8dp 边距（horizontalPadding 两侧合计）
    val rowPaddingPx = with(density) { 16.dp.toPx() }
    // 展开箭头槽位：不预留在宽度里，只由 fitAssociation 在"确实塞不下"时扣掉，
    // 否则右侧会留下一段空白。收起键盘按钮只在 Idle 态渲染（不排版候选），也不预留
    val moreSlotPx = with(density) {
        if (callbacks.onShowMoreCandidates != null) 38.dp.toPx() + 8.dp.toPx() else 0f
    }

    // 候选行滚动状态：需在 state 分支前声明——ChineseCandidates 的 hasAnyMore
    // 叠加 canScrollForward 判断（见分支内注释）
    val candidateListState = rememberLazyListState()

    /** 候选栏只有一条列表：候选在前、联想词紧随其后，靠下标区分点选去向。 */
    val displayEntries: List<CandidateBarEntry>
    /** 联想词有没显示出来的（宽度不够）：展开按钮据此出现，保证联想词一个都不丢。 */
    val associationTruncated: Boolean
    val hasAnyMore: Boolean
    val showInputTextRow: Boolean
    val showLeftIcon: Boolean

    // 候选与联想共用的落位口径：词宽按当前候选字号实测，行宽 = 屏宽 − 左侧预留 − 右侧按钮组。
    // 打字态（候选 + 联想同排）与纯联想态（只有联想词）用同一套算法，避免两处各算一套。
    val measureWordWidth: (String) -> Float = { text ->
        textMeasurer.measure(
            text = AnnotatedString(text),
            style = TextStyle(fontSize = candidateTextSize.sp)
        ).size.width.toFloat()
    }
    // 整行可用内容宽（屏宽减去左右各 8dp 边距）
    val rowWidthPx = screenWidthPx - rowPaddingPx
    val dividerWidthPx = with(density) { 9.dp.toPx() }

    when (val s = state) {
        is CandidateBarState.Idle -> {
            displayEntries = emptyList()
            associationTruncated = false
            hasAnyMore = false
            showLeftIcon = true
        }
        is CandidateBarState.ChineseCandidates -> {
            val taken = s.candidates.take(20)
            // 候选栏按设置的"每页候选词数"显示引擎当前页，可左右滑动查看放不下的候选
            val candidateEntries = taken.mapIndexed { index, text ->
                CandidateBarEntry(text = text, candidateIndex = index)
            }
            // 候选自己溢出（可横滑 / 还有下一页）时展开箭头一定要出现，槽位先扣掉；
            // 否则交给 fitAssociation 两段式判断，塞得下就不扣
            val candidateOverflow = s.hasMore || candidateListState.canScrollForward
            val fit = remember(
                s.associationCandidates, taken, s.inputText, textMeasurer,
                candidateTextSize, candidateOverflow
            ) {
                fitAssociation(
                    associations = s.associationCandidates,
                    hasCandidates = taken.isNotEmpty(),
                    measureText = measureWordWidth,
                    candidateWidthPx = taken.sumOf { it ->
                        measureWordWidth(it).toDouble() + itemPaddingPx
                    }.toFloat(),
                    rowWidthPx = if (candidateOverflow) rowWidthPx - moreSlotPx else rowWidthPx,
                    itemPaddingPx = itemPaddingPx,
                    spacingPx = spacingPx,
                    dividerPx = dividerWidthPx,
                    moreSlotPx = moreSlotPx,
                )
            }
            displayEntries = candidateEntries + fit.shown.mapIndexed { index, text ->
                CandidateBarEntry(text = text, associationIndex = index)
            }
            associationTruncated = fit.truncated
            hasAnyMore = s.hasMore || candidateListState.canScrollForward || fit.truncated
            showLeftIcon = false
        }
        is CandidateBarState.AssociationOnly -> {
            // 纯联想态（编码已上屏、只剩联想词）：与打字态同一套落位——放得下的直接显示，
            // 放不下的收进展开页，右侧同样亮起展开箭头，不再靠横滑去找后半截
            val fit = remember(s.candidates, textMeasurer, candidateTextSize) {
                fitAssociation(
                    associations = s.candidates,
                    hasCandidates = false,
                    measureText = measureWordWidth,
                    candidateWidthPx = 0f,
                    rowWidthPx = rowWidthPx,
                    itemPaddingPx = itemPaddingPx,
                    spacingPx = spacingPx,
                    dividerPx = dividerWidthPx,
                    moreSlotPx = moreSlotPx,
                )
            }
            displayEntries = fit.shown.mapIndexed { index, text ->
                CandidateBarEntry(text = text, associationIndex = index)
            }
            associationTruncated = fit.truncated
            hasAnyMore = s.hasMore || fit.truncated
            showLeftIcon = false
        }
        is CandidateBarState.EnglishCandidates -> {
            displayEntries = s.candidates.take(20).mapIndexed { index, text ->
                CandidateBarEntry(text = text, candidateIndex = index)
            }
            associationTruncated = false
            hasAnyMore = false
            showLeftIcon = false
        }
        is CandidateBarState.ClipboardDisplay -> {
            // images 与 candidates 由服务层按同一列表同序构造，take 必须同源同步，否则索引错位
            val taken = s.candidates.take(20)
            val images = s.images.take(20)
            displayEntries = taken.mapIndexed { index, text ->
                CandidateBarEntry(text = text, candidateIndex = index, image = images.getOrNull(index))
            }
            associationTruncated = false
            hasAnyMore = false
            showLeftIcon = true
        }
        is CandidateBarState.Calculator -> {
            displayEntries = s.candidates.take(20).mapIndexed { index, text ->
                CandidateBarEntry(text = text, candidateIndex = index)
            }
            associationTruncated = false
            hasAnyMore = false
            showLeftIcon = false
        }
    }
    showInputTextRow = when (page) {
        is KeyboardPage.Overlay -> page.route !is OverlayRoute.Clipboard
        else -> true
    }

    LaunchedEffect(displayEntries) {
        candidateListState.scrollToItem(0)
    }

    // 栏内显示了几条联想词：上报给宿主，展开页据此跳过（不重复展示栏内已有的词）
    val associationShownCount = displayEntries.count { it.isAssociation }
    LaunchedEffect(associationShownCount, callbacks.onAssociationShownCount) {
        callbacks.onAssociationShownCount?.invoke(associationShownCount)
    }

    // 编码气泡由独立 Popup 渲染；文本直接取当前候选状态，避免在组合期回写状态。
    val chineseState = state as? CandidateBarState.ChineseCandidates
    val preeditBubbleText = chineseState?.preeditText ?: chineseState?.inputText.orEmpty()
    val preeditBubbleCaret = chineseState?.preeditCaretPos ?: -1
    val showPreeditBubble = showInputTextRow && preeditBubbleText.isNotEmpty() && !showInputBoxStyle

    Column(
        modifier = modifier
            .fillMaxWidth()
            .height(IconButtonRowHeight)
            .background(visuals.backgroundColor)
            .padding(horizontal = horizontalPadding),
        verticalArrangement = Arrangement.Center
    ) {
        // 编码气泡：独立小窗（Popup）渲染，绘制在候选栏上沿之外。
        // 输入法窗口按键盘高度裁剪（窗口一放大，窗口背景模糊就会糊到键盘上方），
        // 所以气泡不能靠在窗口内越界绘制，必须自带一个小窗。
        if (showPreeditBubble) {
            PreeditBubblePopup(
                text = preeditBubbleText,
                caretOffset = preeditBubbleCaret,
                bubbleColor = visuals.backgroundColor,
                textColor = visuals.textColor,
            )
        }
        // 编码显示在候选栏顶部的独立气泡里，栏内不保留布局空间——
        // 打字态与联想态的候选行共用同一垂直位置。

        Row(
            modifier = Modifier
                .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (showLeftIcon) {
                when (state) {
                    is CandidateBarState.Idle -> {
                        if (page is KeyboardPage.Overlay && page.route is OverlayRoute.SchemaList && callbacks.onBack != null) {
                            Box(
                                modifier = Modifier
                                    .size(IconButtonSize)
                                    .clip(CircleShape)
                                    .background(iconButtonContainer)
                                    .clickable { callbacks.onBack() },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                                    contentDescription = tr(R.string.s_fanhuicaidan),
                                    tint = visuals.accentColor,
                                    modifier = Modifier.size(IconButtonGlyphSize)
                                )
                            }
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(IconButtonSize)
                                    .clip(CircleShape)
                                    .background(iconButtonContainer)
                                    .clickable { callbacks.onLogoClick?.invoke() },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    painter = painterResource(id = if (visuals.isDarkTheme) R.drawable.logo_dark else R.drawable.logo),
                                    contentDescription = tr(R.string.s_xima_logo),
                                    tint = Color.Unspecified,
                                    modifier = Modifier.size(IconButtonGlyphSize)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                    }
                    is CandidateBarState.ClipboardDisplay -> {
                        Row(
                            modifier = Modifier.padding(end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.ContentCopy,
                                contentDescription = tr(R.string.s_jianqieban),
                                tint = visuals.accentColor,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                    else -> {}
                }
            }

            if (inlineSuggestions.isNotEmpty()) {
                BoxWithConstraints(modifier = Modifier.weight(1f)) {
                    // 建议宽度不超过本行实际分到的栏宽（独占候选栏时仍为 180dp）：
                    // 与候选/剪贴板同显时本行只有一半栏宽，固定 180dp 会越界——
                    // InlineContentView 是独立 surface 渲染，clipToBounds 裁不住，
                    // 越界部分会压到右侧候选上（issue #1136）。
                    val suggestionWidth = minOf(maxWidth, 180.dp)
                    LazyRow(
                        // 占满配额：内容少时建议靠左、右侧留白到收起按钮（收起按钮
                        // 因此固定最右）；内容超出配额时占满并可横向滑动查看后续建议；
                        // clipToBounds：滑动时滑出边界的建议裁剪掉，避免与左侧 logo 重叠
                        modifier = Modifier
                            .fillMaxWidth()
                            .clipToBounds(),
                    ) {
                        itemsIndexed(inlineSuggestions, key = { index, _ -> index }) { _, suggestion ->
                            Box(modifier = Modifier.fillMaxHeight()) {
                                InlineSuggestionView(
                                    suggestion = suggestion,
                                    modifier = Modifier
                                        .fillMaxHeight()
                                        .width(suggestionWidth),
                                )
                                // 每条尾部 1dp 分隔线：条目之间为间隔，最后一条的尾线
                                // 同时充当与候选词区的分界（与旧平铺布局视觉一致）
                                InlineSuggestionDivider(
                                    modifier = Modifier.align(Alignment.CenterEnd),
                                    color = visuals.dividerColor,
                                )
                            }
                        }
                    }
                }
            }

            LazyRow(
                modifier = if (state is CandidateBarState.Idle) Modifier else Modifier.weight(1f),
                state = candidateListState,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                // 图片候选芯片比文字候选高：居中对齐，避免同排文字候选被顶到上沿
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 一条列表装完候选与联想词：联想词就是紧跟候选的条目，不再单开一段
                itemsIndexed(displayEntries, key = { index, _ -> index }) { index, entry ->
                    val assocState = state as? CandidateBarState.AssociationOnly
                    // 联想词的起点：左侧有打字候选时插 1dp 竖线做分界（纯联想态不画，
                    // 否则竖线孤悬在最左缘）
                    val startsAssociation = entry.associationIndex == 0 && index > 0
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (startsAssociation) {
                            Box(
                                modifier = Modifier
                                    .padding(horizontal = 4.dp)
                                    .width(1.dp)
                                    .height(20.dp)
                                    .background(visuals.dividerColor.copy(alpha = 0.5f))
                            )
                        }
                        val imageItem = entry.image
                        if (imageItem != null) {
                            // 图片候选：Gboard 风格芯片（圆角矩形底 + 圆形缩略图 + "图片"）
                            ClipboardImageCandidateItem(
                                file = clipboardImageFileOf?.invoke(imageItem),
                                isSelected = entry.candidateIndex == 0,
                                onClick = { callbacks.onCandidateSelect(entry.candidateIndex) },
                                onLongClick = if (callbacks.onCandidateLongPress != null) {
                                    { callbacks.onCandidateLongPress(entry.candidateIndex) }
                                } else null,
                                containerColor = visuals.textColor.copy(alpha = 0.10f),
                                textColor = visuals.textColor,
                                accentColor = visuals.accentColor,
                                dividerColor = visuals.dividerColor,
                                selectedBackgroundColor = visuals.selectedBackgroundColor,
                                fontSize = candidateTextSize.sp,
                                fontFamily = candidateFontFamily,
                            )
                        } else if (entry.isAssociation) {
                            CandidateItem(
                                text = entry.text,
                                index = -1,
                                onClick = {
                                    callbacks.onAssociationSelect?.invoke(entry.associationIndex)
                                },
                                onLongClick = null,
                                textColor = visuals.textColor,
                                comment = if (assocState != null) {
                                    assocState.comments.getOrElse(entry.associationIndex) { "" }
                                } else "",
                                isSelected = assocState?.highlightIndex == entry.associationIndex,
                                accentColor = visuals.accentColor,
                                selectedTextColor = visuals.selectedTextColor,
                                selectedBackgroundColor = visuals.selectedBackgroundColor,
                                fontSize = candidateTextSize.sp,
                                candidateFontFamily = candidateFontFamily,
                                commentFontFamily = commentFontFamily
                            )
                        } else {
                            val candidateIndex = entry.candidateIndex
                            CandidateItem(
                                text = entry.text,
                                index = candidateIndex,
                                onClick = { callbacks.onCandidateSelect(candidateIndex) },
                                onLongClick = if (callbacks.onCandidateLongPress != null) {
                                    { callbacks.onCandidateLongPress(candidateIndex) }
                                } else null,
                                textColor = visuals.textColor,
                                comment = if (showComments) {
                                    when (val s = state) {
                                        is CandidateBarState.ChineseCandidates -> s.comments.getOrElse(candidateIndex) { "" }
                                        is CandidateBarState.EnglishCandidates -> s.comments.getOrElse(candidateIndex) { "" }
                                        else -> ""
                                    }
                                } else "",
                                isSelected = candidateIndex == 0,
                                accentColor = visuals.accentColor,
                                selectedTextColor = visuals.selectedTextColor,
                                selectedBackgroundColor = visuals.selectedBackgroundColor,
                                fontSize = candidateTextSize.sp,
                                candidateFontFamily = candidateFontFamily,
                                commentFontFamily = commentFontFamily
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            when {
                state is CandidateBarState.Idle -> {
                    // 显示内联建议时隐藏工具栏按钮区，把宽度让给建议；logo 与
                    // 收起按钮保留，退格回到 idle 时的状态感知不变
                    if (inlineSuggestions.isEmpty()) {
                        Row(
                            modifier = Modifier
                                .weight(1f, fill = true)
                                .horizontalScroll(rememberScrollState()),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.End,
                        ) {
                            if (toolbarActions.isNotEmpty()) {
                                toolbarActions.forEach { action ->
                                    val interactionSource = remember { MutableInteractionSource() }
                                    val isPressed by interactionSource.collectIsPressedAsState()
                                    Box(
                                        modifier = Modifier
                                            .padding(horizontal = 5.dp)
                                            .size(IconButtonSize)
                                            // 工具栏在 horizontalScroll 内：用 tolerantClick 容忍轻点的小位移，
                                            // 避免 ROM 手势判定吃掉点击（与候选条目同因）
                                            .tolerantClick(
                                                showRipple = false,
                                                interactionSource = interactionSource,
                                                onClick = action.onClick
                                            ),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        ToolbarButtonIcon(
                                            item = action.item,
                                            tint = if (isPressed) iconButtonTint.copy(alpha = 0.6f) else iconButtonTint,
                                            modifier = Modifier.size(IconButtonGlyphSize),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (callbacks.onHideKeyboard != null) {
                        val hideKeyboardInteractionSource = remember { MutableInteractionSource() }
                        val isHideKeyboardPressed by hideKeyboardInteractionSource.collectIsPressedAsState()

                        Spacer(modifier = Modifier.width(4.dp))

                        Box(
                            modifier = Modifier
                                .size(IconButtonSize)
                                .clickable(
                                    interactionSource = hideKeyboardInteractionSource,
                                    indication = null,
                                    onClick = { callbacks.onHideKeyboard() }
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.KeyboardArrowDown,
                                contentDescription = tr(R.string.s_shouqijianpan),
                                tint = if (isHideKeyboardPressed) iconButtonTint.copy(alpha = 0.6f) else iconButtonTint,
                                modifier = Modifier.size(IconButtonGlyphSize)
                            )
                        }
                    }
                }
                candidatePageExpanded -> {
                    if (callbacks.onBack != null) {
                        Box(
                            modifier = Modifier
                                .size(IconButtonSize)
                                .clip(CircleShape)
                                .background(iconButtonContainer)
                                .clickable { callbacks.onBack() },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.KeyboardArrowUp,
                                contentDescription = tr(R.string.s_fanhuijianpan),
                                tint = visuals.accentColor,
                                modifier = Modifier.size(IconButtonGlyphSize)
                            )
                        }
                    }
                }
                hasAnyMore && callbacks.onShowMoreCandidates != null -> {
                    val moreInteractionSource = remember { MutableInteractionSource() }
                    val isMorePressed by moreInteractionSource.collectIsPressedAsState()

                    Spacer(modifier = Modifier.width(4.dp))
                    Box(
                        modifier = Modifier
                            .width(30.dp)
                            .height(24.dp)
                            .clip(CircleShape)
                            .background(
                                if (isMorePressed) (if (visuals.isDarkTheme) Color.White.copy(alpha = 0.15f) else Color.Black.copy(
                                    alpha = 0.1f
                                ))
                                else Color.Transparent
                            )
                            .clickable(
                                interactionSource = moreInteractionSource,
                                indication = null,
                                onClick = { callbacks.onShowMoreCandidates() }
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = tr(R.string.s_gengduohouxuan),
                            tint = if (isMorePressed) visuals.textColor.copy(alpha = 0.6f) else visuals.textColor,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * 候选栏的**图片候选**芯片（Gboard 剪贴板样式）：
 * 大圆角矩形底 + 左侧圆形缩略图 + 右侧「图片」二字；整体高度与候选栏行高一致。
 *
 * 「图片」只是标注型标签（主角是缩略图），字号取候选字号的 70% 并夹在 11–16sp：
 * 直接沿用候选字号会比 28dp 缩略图还抢眼，且各机型候选字号档位差异很大。
 *
 * [file] 为 null（图片已被配额淘汰/清理）时退化为占位图标，点击仍按图片链路处理
 * （服务层会提示"图片已不在本地"）。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ClipboardImageCandidateItem(
    file: File?,
    onClick: () -> Unit,
    containerColor: Color,
    textColor: Color,
    accentColor: Color,
    dividerColor: Color = Color.Unspecified,
    isSelected: Boolean = false,
    selectedBackgroundColor: Color = Color.Unspecified,
    fontSize: androidx.compose.ui.unit.TextUnit = 16.sp,
    fontFamily: androidx.compose.ui.text.font.FontFamily = androidx.compose.ui.text.font.FontFamily.Default,
    onLongClick: (() -> Unit)? = null,
) {
    val selectedBg = if (selectedBackgroundColor == Color.Unspecified) {
        accentColor.copy(alpha = 0.2f)
    } else {
        selectedBackgroundColor
    }
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(
                if (isSelected) selectedBg else containerColor
            )
            .tolerantClick(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 5.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(accentColor.copy(alpha = 0.15f))
                .then(
                    if (dividerColor != Color.Unspecified) {
                        Modifier.border(1.dp, dividerColor, CircleShape)
                    } else {
                        Modifier
                    }
                ),
            contentAlignment = Alignment.Center
        ) {
            if (file != null) {
                AsyncImage(
                    // 显式上限：28dp 圆形缩略图按 128px 方框降采样，不整图解码
                    model = rememberClipboardImageRequest(file, CLIPBOARD_CHIP_MAX_PX),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = Icons.TwoTone.Image,
                    contentDescription = null,
                    tint = textColor.copy(alpha = 0.45f),
                    modifier = Modifier.size(15.dp)
                )
            }
        }
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = tr(R.string.s_tupian_2),
            color = textColor,
            // 标注型标签：比候选文字小一档，并夹住上下限（超大字号设置下也不至于撑满芯片）
            fontSize = (fontSize.value * 0.7f).coerceIn(11f, 16f).sp,
            fontFamily = fontFamily,
            maxLines = 1
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CandidateItem(
    text: String,
    index: Int,
    onClick: () -> Unit,
    textColor: Color,
    comment: String = "",
    isSelected: Boolean = false,
    accentColor: Color = Color(0xFF1A73E8),
    selectedTextColor: Color = Color(0xFF1A73E8),
    selectedBackgroundColor: Color = Color.Unspecified,
    @SuppressLint("ModifierParameter") modifier: Modifier = Modifier,
    fontSize: androidx.compose.ui.unit.TextUnit = 19.sp,
    candidateFontFamily: androidx.compose.ui.text.font.FontFamily = androidx.compose.ui.text.font.FontFamily.Default,
    commentFontFamily: androidx.compose.ui.text.font.FontFamily = androidx.compose.ui.text.font.FontFamily.Default,
    onLongClick: (() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(5.dp))
            .background(
                if (isSelected) {
                    if (selectedBackgroundColor == Color.Unspecified) {
                        accentColor.copy(alpha = 0.2f)
                    } else {
                        selectedBackgroundColor
                    }
                } else {
                    Color.Transparent
                }
            )
            // 候选栏在 LazyRow 内且外层还有滚动手势：用 tolerantClick 容忍轻点的小位移，
            // 避免 ROM 手势判定吃掉点击（部分平板/高采样率屏幕会表现为“点候选没反应”）
            .tolerantClick(
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = text,
            color = if (isSelected) selectedTextColor else textColor,
            fontSize = fontSize,
            fontWeight = if (isSelected) FontWeight.Medium else FontWeight.Normal,
            maxLines = 1,
            fontFamily = candidateFontFamily
        )
        if (comment.isNotEmpty()) {
            Spacer(modifier = Modifier.width(3.dp))
            Text(
                text = comment,
                color = if (isSelected) selectedTextColor.copy(alpha = 0.6f) else textColor.copy(alpha = 0.5f),
                fontSize = (fontSize.value * 11f / 19f).sp,
                fontWeight = FontWeight.Normal,
                maxLines = 1,
                fontFamily = commentFontFamily
            )
        }
    }
}

/**
 * 编码气泡：独立小窗里的圆角胶囊，浮在候选栏上沿之外。
 *
 * 为什么要单开一个窗口：输入法窗口必须按键盘高度裁剪（窗口一放大，窗口背景模糊就会
 * 把键盘上方的应用画面一起糊掉），而气泡要画在候选栏顶边之外——窗口内越界绘制会被裁。
 * 小窗不受输入法窗口裁剪，两者可以并存。
 *
 * 视觉：浅色近白底 / 深色深灰底的圆角胶囊（62% 不透明），无边框无阴影，编码文字
 * 垂直居中，与候选栏之间留 2dp 间隙。深浅底色由候选文字亮度推断（候选栏传入的
 * backgroundColor 可能是透明，实底由外层绘制）。
 */
/** 气泡贴在候选栏左上，右缘超界时整体左移；始终位于候选栏上方。 */
internal fun preeditBubbleOffset(
    anchorBounds: IntRect,
    windowSize: IntSize,
    popupContentSize: IntSize,
    leftInsetPx: Int,
    gapPx: Int,
    screenMarginPx: Int,
): IntOffset {
    val maxX = (windowSize.width - popupContentSize.width - screenMarginPx)
        .coerceAtLeast(screenMarginPx)
    val x = (anchorBounds.left + leftInsetPx).coerceIn(screenMarginPx, maxX)
    return IntOffset(x = x, y = anchorBounds.top - popupContentSize.height - gapPx)
}

/** -1/越界表示光标在末尾或非编辑态，不显示竖线；有效偏移原样返回。 */
internal fun preeditCaretDisplayOffset(caretOffset: Int, textLength: Int): Int? =
    caretOffset.takeIf { it in 0 until textLength }

@Composable
private fun PreeditBubblePopup(
    text: String,
    caretOffset: Int,
    bubbleColor: Color,
    textColor: Color,
) {
    val density = LocalDensity.current
    val gapPx = with(density) { 2.dp.roundToPx() }
    val leftInsetPx = with(density) { 8.dp.roundToPx() }
    val screenMarginPx = with(density) { 4.dp.roundToPx() }
    val isDarkTheme = textColor.luminance() > 0.5f
    val bubbleBaseColor = if (bubbleColor.alpha > 0.01f) {
        bubbleColor
    } else {
        if (isDarkTheme) Color(0xFF2D2F31) else Color(0xFFFAFAFA)
    }
    val positionProvider = remember(leftInsetPx, gapPx, screenMarginPx) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ): IntOffset = preeditBubbleOffset(
                anchorBounds = anchorBounds,
                windowSize = windowSize,
                popupContentSize = popupContentSize,
                leftInsetPx = leftInsetPx,
                gapPx = gapPx,
                screenMarginPx = screenMarginPx,
            )
        }
    }
    Popup(
        popupPositionProvider = positionProvider,
        properties = PopupProperties(
            // 气泡只负责显示：不抢焦点、不吃触摸、允许画到输入法窗口顶边之外。
            flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
        ),
        onDismissRequest = {},
    ) {
        Row(
            modifier = Modifier
                .background(bubbleBaseColor.copy(alpha = 0.62f), RoundedCornerShape(4.dp))
                .padding(horizontal = 8.dp, vertical = 2.dp)
                .clearAndSetSemantics {},
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val caret = preeditCaretDisplayOffset(caretOffset, text.length)
            if (caret != null) {
                Text(
                    text = text.substring(0, caret),
                    color = textColor.copy(alpha = 0.9f),
                    fontSize = 12.sp,
                    lineHeight = 14.sp,
                    maxLines = 1,
                )
                Box(
                    modifier = Modifier
                        .width(1.5.dp)
                        .height(14.dp)
                        .background(textColor)
                )
                Text(
                    text = text.substring(caret),
                    color = textColor.copy(alpha = 0.9f),
                    fontSize = 12.sp,
                    lineHeight = 14.sp,
                    maxLines = 1,
                )
            } else {
                Text(
                    text = text,
                    color = textColor.copy(alpha = 0.9f),
                    fontSize = 12.sp,
                    lineHeight = 14.sp,
                    maxLines = 1,
                )
            }
        }
    }
}
