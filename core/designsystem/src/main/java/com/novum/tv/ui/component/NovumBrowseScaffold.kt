package com.novum.tv.ui.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListDefaults
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.novum.tv.ui.theme.NovumDimens
import com.novum.tv.ui.theme.NovumFocusTokens
import com.novum.tv.ui.theme.NovumPalette

/**
 * 浏览页骨架。
 *
 * 职责：首焦重试与重锚、行下标自动分配、内容出血以及纵向焦点滚动边距。
 * 页面特有的 Back 分层与退出确认由宿主页处理。
 *
 * @param listState 可注入列表状态；有行级滚动语义时由宿主持有。
 * @param cacheWindow 纵向列表的预布局范围，默认沿用 Compose 的滚动预取。
 * @param topInset 列表顶部留白。
 * @param includeTabInsetInFocusMargin 计算焦点边距时读取当前顶栏余量，避免滚动逐帧重组页面。
 * @param focusBottomMargin 移焦时读取底部余量，返回 null 使用卡片文字和缩放预算。
 * @param firstFocus 首焦目标；null 表示页面自管。
 * @param focusEpoch 重锚版本号；null 表示仅首次挂载时抓焦。
 * @param enter 是否播放入场动画。
 * @param backgroundColor 骨架底色；背景全出血页面可传透明色。
 * @param content 行注册域。
 */
@Composable
fun NovumBrowseScaffold(
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    topInset: Dp = 0.dp,
    rowGap: Dp = NovumDimens.RowGap,
    focusTopMargin: Dp = NovumDimens.FocusBleed,
    includeTabInsetInFocusMargin: Boolean = false,
    focusBottomMargin: () -> Dp? = { null },
    firstFocus: FocusRequester? = null,
    focusEpoch: Any? = null,
    enter: Boolean = false,
    backgroundColor: Color = NovumPalette.Ink,
    cacheWindow: LazyLayoutCacheWindow = LazyListDefaults.cacheWindow(listState),
    content: NovumBrowseScope.() -> Unit,
) {
    NovumTabScrollBinding(listState)
    // 机制①：首焦重试 + 重锚（统一走共享实现）
    if (firstFocus != null) {
        NovumInitialFocus(firstFocus, key = focusEpoch ?: firstFocus)
    }

    // repeat 键流期间由下方 onPreviewKeyEvent 消费并 syncStep 移焦，位移交给
    // bring-into-view；「按住快滚自建重复」已退役——TCL 键流带原生 repeatCount，
    // 不再需要 KeyDown/KeyUp 计时合成。
    val focusManager = LocalFocusManager.current
    val repeatGate = remember { BrowseRepeatGate() }
    val syncStep: (FocusDirection) -> Unit = { dir ->
        // 只 moveFocus，位移交给 bring-into-view，避免同帧叠加滚动。
        focusManager.moveFocus(dir)
    }

    // 机制④的动效侧：入场动画在绘制期读值（graphicsLayer 回调内），
    // 逐帧只重绘不重组，也不触发 Lazy 重测量
    val animateEntrance = rememberBrowseEntrance(enter)
    val enterAnim = remember { Animatable(if (animateEntrance) 0f else 1f) }
    if (animateEntrance) {
        LaunchedEffect(Unit) {
            enterAnim.animateTo(1f, animationSpec = tween(durationMillis = ENTER_ANIMATION_MS))
        }
    }

    Box(modifier = modifier.fillMaxSize().background(backgroundColor)) {
        // 纵向焦点滚动边距：底边覆盖标准卡图下的文字块；预算包含图文间距、文字高度、底部安全区、缩放外溢和落地余摆。
        val captionHeight = LocalDensity.current.mediaCardCaptionHeight()
        val focusGrowth = (NovumDimens.PosterCardWidth / POSTER_ASPECT + captionHeight) *
            (NovumFocusTokens.CardScale - 1f) / 2f
        val cardBottomMargin = captionHeight + NovumDimens.SafeVertical + focusGrowth + COLUMN_BOTTOM_SETTLE_DEAD_ZONE
        NovumColumnFocusScrollScope(
            topMargin = focusTopMargin,
            includeTabInset = includeTabInsetInFocusMargin,
            bottomMargin = { focusBottomMargin() ?: cardBottomMargin },
        ) {
            LazyColumn(
                state = listState,
                cacheWindow = cacheWindow,
                modifier = Modifier
                    .fillMaxSize()
                    // Save this level of the nested lazy focus path for content restoration.
                    .focusRestorer()
                    // Handle native repeats once, with enough time between focus steps for lazy layout.
                    .onPreviewKeyEvent { event ->
                        val isNavDown = event.type == KeyEventType.KeyDown &&
                            (event.key == Key.DirectionUp || event.key == Key.DirectionDown)
                        if (!isNavDown) return@onPreviewKeyEvent false
                        val native = event.nativeKeyEvent
                        if (native.repeatCount == 0) {
                            repeatGate.accept(native.keyCode, native.eventTime, repeat = false)
                            NovumFastNav.onNavKeyDown()
                            false
                        } else {
                            NovumFastNav.poke()
                            // TV remotes can emit 30+ repeats per second. Keep
                            // one useful focus step per short interval so lazy
                            // composition and the current scroll can progress.
                            if (repeatGate.accept(native.keyCode, native.eventTime, repeat = true)) {
                                syncStep(if (event.key == Key.DirectionDown) FocusDirection.Down else FocusDirection.Up)
                            }
                            true
                        }
                    }
                    .graphicsLayer {
                        alpha = enterAnim.value
                        val scale = ENTER_SCALE_START + (1f - ENTER_SCALE_START) * enterAnim.value
                        scaleX = scale
                        scaleY = scale
                    },
                verticalArrangement = Arrangement.spacedBy(rowGap),
                // 机制③：顶部留白由宿主按页面形态注入（首页 = 安全区；详情页 = 0）
                contentPadding = PaddingValues(
                    top = topInset,
                    // 底部安全区由区块间距与垂直安全区组成，确保末行文字滚动到底时仍留有安全边距。
                    bottom = NovumDimens.SectionGap + NovumDimens.SafeVertical + novumTabScrollBottomInset(),
                ),
            ) {
                // 机制②：注册域每次列表重建时新建，cursor 从 0 起确定性计数
                NovumBrowseScope(this).content()
            }
        }
    }
}

/**
 * 浏览页行注册域（[NovumBrowseScaffold] 的 content 接收者）。
 *
 * 只用 [row]/[rows] 注册内容——它们保证下标自动分配正确；绕过它们直接调
 * LazyListScope 会拿不到正确的绝对行下标。
 */
class NovumBrowseScope internal constructor(
    private val list: LazyListScope,
) {
    private var cursor = 0

    /**
     * 注册单行。
     *
     * @param key 复用键（与 LazyColumn item key 语义一致）。
     * @param contentType 复用类型标记。
     * @param content 行内容；`row` 参数 = 该行在列表中的绝对下标。
     */
    fun row(
        key: Any? = null,
        contentType: Any? = null,
        content: @Composable LazyItemScope.(row: Int) -> Unit,
    ) {
        val index = cursor++
        list.item(key = key, contentType = contentType) { content(index) }
    }

    /**
     * 注册同构行组（如逐库行）：组内下标与绝对行下标同时交给内容。
     *
     * @param count 行数。
     * @param key 组内下标 → 复用键。
     * @param contentType 组内下标 → 复用类型标记。
     * @param content 行内容；`row` = 绝对下标（对齐用），`index` = 组内下标（取数用）。
     */
    fun rows(
        count: Int,
        key: (index: Int) -> Any,
        contentType: (index: Int) -> Any? = { null },
        content: @Composable LazyItemScope.(row: Int, index: Int) -> Unit,
    ) {
        if (count <= 0) return
        val base = cursor
        cursor += count
        list.items(
            count = count,
            key = { index -> key(index) },
            contentType = { index -> contentType(index) },
        ) { index -> content(base + index, index) }
    }
}

/** 浏览页入场动画时长（轻微放大 + 淡入）。 */
private const val ENTER_ANIMATION_MS = 500

/** 入场起始缩放：1.02 只做纵深感，不做「弹出来」。 */
private const val ENTER_SCALE_START = 1.02f

/** Bound held vertical navigation work while accepting taps and direction reversals immediately. */
internal class BrowseRepeatGate(private val intervalMs: Long = 80L) {
    private var lastKeyCode = -1
    private var lastStepTimeMs = Long.MIN_VALUE

    fun accept(keyCode: Int, eventTimeMs: Long, repeat: Boolean): Boolean {
        if (!repeat || keyCode != lastKeyCode || eventTimeMs < lastStepTimeMs ||
            eventTimeMs - lastStepTimeMs >= intervalMs
        ) {
            lastKeyCode = keyCode
            lastStepTimeMs = eventTimeMs
            return true
        }
        return false
    }
}

/** A saved destination is already revealed by NavHost's return transition. */
@Composable
internal fun rememberBrowseEntrance(enter: Boolean): Boolean {
    var entered by rememberSaveable { mutableStateOf(false) }
    val animate = remember(enter) { enter && !entered }
    SideEffect { if (enter) entered = true }
    return animate
}
