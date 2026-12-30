package com.novum.tv.ui.screen.home

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.novum.tv.model.HomeEntry
import coil3.size.Precision
import com.novum.tv.ui.component.NovumBackdropImage
import com.novum.tv.ui.component.prefetchImages
import com.novum.tv.ui.component.backdropRequestSize
import com.novum.tv.ui.theme.NovumPalette

/** The focused section can leave the Hero partly onscreen even when the list has settled. */
internal enum class HomeFocusArea(val dissolve: Float) {
    Hero(0f), Resume(HERO_EXIT_DISSOLVE), Library(1f),
}

/**
 * 全屏背景层：背景铺满视口，延伸到顶栏背后。
 *
 * 背景随 Hero 条目交叉淡入；预取与显示使用相同的解码尺寸。
 * 遮罩维持内容可读性：顶部压暗、底部渐入页面底色，左侧压暗信息区。
 *
 *
 * 图片就绪后再淡入，避免弱网切换作品时先淡出到黑屏。
 *
 * @param entry 当前背景条目；null 时显示灰渐变占位。
 * @param focusArea 当前获焦区域决定背景至少淡出多少，控件失焦时保留上一状态。
 * @param progress 背景联动进度；绘制层读取 State 时只触发重绘，不触发重组。
 * @param driftPx 视差滞后下沉上限（px，f=1 时）。
 */
@Composable
internal fun FullScreenBackdrop(
    entry: HomeEntry?,
    focusArea: HomeFocusArea,
    progress: State<Pair<Float, Float>>,
    driftPx: Float,
    onBackdropSettled: (String?) -> Unit,
    imageLoadEnabled: Boolean = true,
) {
    val height = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    val focusFade = animateFloatAsState(focusArea.dissolve, tween(180), label = "Home backdrop")
    Box(modifier = Modifier.fillMaxSize().background(NovumPalette.Ink)) {
        Box(
            // A stable full-height canvas preserves the artwork composition while
            // the content moves. A short banner crops away a third of 16:9 images.
            modifier = Modifier.fillMaxWidth().height(height)
                .graphicsLayer {
                    alpha = 1f - maxOf(progress.value.second, focusFade.value)
                    translationY = -progress.value.first * driftPx
                },
        ) {
            Box(Modifier.fillMaxSize().clipToBounds()) {
                NovumBackdropImage(entry?.heroImageUrl, imageLoadEnabled = imageLoadEnabled,
                    onSettled = onBackdropSettled)
            }
            Box(Modifier.fillMaxSize().background(BACKDROP_HORIZONTAL_MASK))
            Box(Modifier.fillMaxSize().background(BACKDROP_VERTICAL_MASK))
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = BACKDROP_DIM_MAX * progress.value.first }
                .background(NovumPalette.Ink))
        }
    }
}

internal val HomeEntry.heroImageUrl: String?
    get() = backdropUrl?.takeIf(String::isNotBlank) ?: imageUrl?.takeIf(String::isNotBlank)

/** Keep one neighbor in each direction. A shared image never competes with the visible request. */
internal fun adjacentHeroImages(pages: List<HomeEntry>, index: Int): List<String> {
    if (pages.size < 2 || index !in pages.indices) return emptyList()
    val current = pages[index].heroImageUrl
    return listOfNotNull(
        pages[(index + 1) % pages.size].heroImageUrl,
        pages[(index + pages.lastIndex) % pages.size].heroImageUrl,
    ).distinct().filterNot { it == current }
}

@Composable
internal fun PrefetchHeroBackdrops(pages: List<HomeEntry>, index: Int) {
    val context = LocalContext.current
    val size = heroBackdropPixelSize(LocalWindowInfo.current.containerSize, LocalDensity.current)
    val window by rememberUpdatedState(adjacentHeroImages(pages, index))
    LaunchedEffect(context, size) {
        // NovumBackdropImage executes a FIT/EXACT request before drawing the cropped painter.
        snapshotFlow { window }.prefetchImages(context, size, ContentScale.Fit, Precision.EXACT)
    }
}

/** 从可见 Hero 和保存的滚动位置恢复静止边界；无需把列表先滚回顶部。 */
internal fun recoverHeroRestBounds(
    heroOffset: Int,
    heroHeight: Int,
    firstVisibleIndex: Int,
    firstVisibleScrollOffset: Int,
    savedRestTop: Float,
    defaultRestTop: Float,
): Pair<Float, Float> {
    val top = when {
        firstVisibleIndex == 0 -> heroOffset.toFloat() + firstVisibleScrollOffset
        savedRestTop.isFinite() -> savedRestTop
        else -> defaultRestTop
    }
    return top to top + heroHeight
}

/**
 * 背景两联动进度：(视差/变暗，整组溶解)。Hero 离场后用首个可见内容行延续溶解。
 * 几何尚未恢复时暂时隐藏；[recoverHeroRestBounds] 在 Hero 可见后立即恢复边界。
 * 绘制期读取列表状态，仅触发重绘。
 */
internal fun backdropProgress(
    listState: LazyListState,
    heroRestTopPx: Float,
    heroRestBottomPx: Float,
    backdropDeadZonePx: Float,
): Pair<Float, Float> {
    if (heroRestTopPx.isNaN() || heroRestBottomPx.isNaN()) return 1f to 1f
    val hero = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == HERO_ROW_KEY }
    if (hero == null) {
        val first = listState.layoutInfo.visibleItemsInfo.firstOrNull() ?: return 1f to 1f
        // 行内已滚过的比例：0 = 该行贴顶，1 = 该行刚好整行滚出
        val withinRow = if (first.size > 0) {
            (-first.offset.toFloat() / first.size).coerceIn(0f, 1f)
        } else {
            0f
        }
        val rowsPastFirstContent = (first.index - FIRST_CONTENT_ROW_INDEX) + withinRow
        val g = HERO_EXIT_DISSOLVE +
            (1f - HERO_EXIT_DISSOLVE) * smoothHeroProgress(rowsPastFirstContent)
        return 1f to g
    }
    return visibleHeroBackdropProgress(
        hero.offset.toFloat(), heroRestTopPx, heroRestBottomPx, backdropDeadZonePx,
    )
}

internal fun visibleHeroBackdropProgress(
    heroTop: Float,
    heroRestTopPx: Float,
    heroRestBottomPx: Float,
    backdropDeadZonePx: Float,
): Pair<Float, Float> {
    // 软斜坡（替代硬钳制死区）：
    //   横向移焦点时 bring-into-view 会产生几像素纵向偏移，需要屏蔽；但硬钳制
    //   （<T 取 0、≥T 取实际值）在阈值处会**跳变**——25px 偏移瞬间让背景位移
    //   2.4px，纵向滚动起步时肉眼可见「咔」一下。
    //   软斜坡把阈值从曲线上**平移掉**：f = (scrolled − T) / (span − T)
    //   在 T 处 f=0 且连续，hero 完全离场时仍恰好 f=1（满视差）。
    //   代价：视差起步滞后 T（16dp），远小于一行的行程，不可感知。
    val scrolled = (heroRestTopPx - heroTop).coerceAtLeast(0f)
    val heroHeight = (heroRestBottomPx - heroRestTopPx).coerceAtLeast(1f)
    val span = (heroHeight - backdropDeadZonePx).coerceAtLeast(1f)
    val f = smoothHeroProgress((scrolled - backdropDeadZonePx) / span)
    // 溶解：Hero 滚过自身高度（正好完全离场）时到 HERO_EXIT_DISSOLVE，
    // 与下方「Hero 已离场」分支在边界处衔接，不跳变
    val g = smoothHeroProgress(scrolled / heroHeight) * HERO_EXIT_DISSOLVE
    return f to g
}

/** Position drives all layers together, with zero velocity at the handoff points. */
internal fun smoothHeroProgress(value: Float): Float {
    val t = value.coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/** The bottom ends exactly in the page color above the continue-watching row. */
private val BACKDROP_VERTICAL_MASK = Brush.verticalGradient(
    0f to NovumPalette.Ink.copy(alpha = 0.55f),
    0.28f to Color.Transparent,
    0.66f to NovumPalette.Ink.copy(alpha = 0.2f),
    1f to NovumPalette.Ink,
)

/** Keep the left content column independent from the brightness of the artwork. */
private val BACKDROP_HORIZONTAL_MASK = Brush.horizontalGradient(
    0f to NovumPalette.Ink.copy(alpha = 0.86f),
    0.25f to NovumPalette.Ink.copy(alpha = 0.64f),
    0.46f to NovumPalette.Ink.copy(alpha = 0.28f),
    0.62f to NovumPalette.Ink.copy(alpha = 0.04f),
    1f to Color.Transparent,
)

// 背景联动参数：视差、变暗与溶解。

/** Hero 行注册键，供布局注册和背景进度计算共用。 */
internal const val HERO_ROW_KEY = "hero"

/** 向上滚动时的最大背景位移。 */
internal val BACKDROP_DRIFT_DP = 24.dp

/** 背景联动完全展开时的最大遮罩 alpha。 */
private const val BACKDROP_DIM_MAX = 0.45f

/** 续播获焦时至少淡出一半，媒体库获焦时完全淡出。 */
internal const val HERO_EXIT_DISSOLVE = 0.5f

/**
 * 首个内容行在列表里的下标：0 = Hero，之后才是内容行。
 *
 * Hero 滚出视口后用它把「首可见行」换算成「离场后又滚了几行」。
 */
private const val FIRST_CONTENT_ROW_INDEX = 1

/** 背景视差死区（dp）：软斜坡起点，屏蔽横向移焦点引起的纵向微抖。 */
internal val BACKDROP_DEAD_ZONE_DP = 16.dp

/**
 * Hero 背景图的解码像素尺寸：预取与显示消费点共用——
 * Coil 缓存 key 含解码尺寸，必须严格一致，否则预取等于白做。
 *
 * 解码尺寸为窗口宽度的 2/3、高度的 2/3 × 5/4，以适配背景扩展后的显示比例。
 * 预取和显示共用此函数，保证 Coil 缓存键一致。
 */
internal fun heroBackdropPixelSize(
    windowSize: IntSize,
    density: Density,
): IntSize = backdropRequestSize(windowSize, density)
