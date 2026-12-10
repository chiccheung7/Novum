package com.novum.tv.ui.screen.home

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.novum.tv.model.HomeEntry
import com.novum.tv.ui.component.NovumImage
import com.novum.tv.ui.component.backdropRequestSize
import com.novum.tv.ui.theme.NovumPalette

/**
 * 首页电影背景、独立纱罩与底色层。
 */

/**
 * 全屏背景层：背景铺满视口，延伸到顶栏背后。
 *
 * 背景随 Hero 条目交叉淡入；预取与显示使用相同的解码尺寸。
 * 遮罩维持内容可读性：顶部压暗、底部渐入页面底色，左侧压暗信息区。
 *
 *
 * Crossfade 只包图片层；占位与遮罩保持在图片层之外。
 *
 * @param entry 当前背景条目；null 时显示灰渐变占位。
 * @param progress 背景联动进度；绘制层读取 State 时只触发重绘，不触发重组。
 * @param driftPx 视差滞后下沉上限（px，f=1 时）。
 */
@Composable
internal fun FullScreenBackdrop(
    entry: HomeEntry?,
    progress: State<Pair<Float, Float>>,
    driftPx: Float,
    onBackdropSettled: (String) -> Unit,
) {
    // The image, cinematic scrim and background color are separate layers. The
    // featured artwork starts at x202 in a 960dp viewport; no baked-in lettering.
    Box(modifier = Modifier.fillMaxSize().background(NovumPalette.Ink)) {
        Box(
            modifier = Modifier.fillMaxWidth().height(HOME_HERO_HEIGHT)
                .graphicsLayer {
                    alpha = 1f - progress.value.second
                    translationY = -progress.value.first * driftPx
                },
        ) {
            Box(Modifier.fillMaxSize().padding(start = 202.dp).clipToBounds()) {
                Crossfade(
                    targetState = entry?.let { it.backdropUrl ?: it.imageUrl },
                    animationSpec = tween(durationMillis = HERO_BACKDROP_FADE_MS),
                    label = "homeBackdropImage",
                ) { backdrop ->
                    if (backdrop != null) {
                        NovumImage(
                            url = backdrop,
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            requestSize = heroBackdropPixelSize(
                                LocalWindowInfo.current.containerSize, LocalDensity.current,
                            ),
                            onSettled = { onBackdropSettled(backdrop) },
                        )
                    }
                }
            }
            Box(Modifier.fillMaxSize().background(BACKDROP_HORIZONTAL_MASK))
            Box(Modifier.fillMaxSize().background(BACKDROP_VERTICAL_MASK))
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = BACKDROP_DIM_MAX * progress.value.first }
                .background(NovumPalette.Ink))
        }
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
            (1f - HERO_EXIT_DISSOLVE) * rowsPastFirstContent.coerceIn(0f, 1f)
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
    val span = (heroRestBottomPx - backdropDeadZonePx).coerceAtLeast(1f)
    val f = ((scrolled - backdropDeadZonePx) / span).coerceIn(0f, 1f)
    // 溶解：Hero 滚过自身高度（正好完全离场）时到 HERO_EXIT_DISSOLVE，
    // 与下方「Hero 已离场」分支在边界处衔接，不跳变
    val heroHeight = (heroRestBottomPx - heroRestTopPx).coerceAtLeast(1f)
    val g = (scrolled / heroHeight).coerceIn(0f, 1f) * HERO_EXIT_DISSOLVE
    return f to g
}

/** The bottom ends exactly in the page color above the continue-watching row. */
private val BACKDROP_VERTICAL_MASK = Brush.verticalGradient(
    0f to NovumPalette.Ink.copy(alpha = 0.3f),
    0.35f to Color.Transparent,
    0.72f to NovumPalette.Ink.copy(alpha = 0.25f),
    1f to NovumPalette.Ink,
)

/** Keep the left content column independent from the brightness of the artwork. */
private val BACKDROP_HORIZONTAL_MASK = Brush.horizontalGradient(
    0f to NovumPalette.Ink,
    0.21f to NovumPalette.Ink,
    0.37f to NovumPalette.Ink.copy(alpha = 0.65f),
    0.68f to NovumPalette.Ink.copy(alpha = 0.1f),
    1f to Color.Transparent,
)

// 背景联动参数：视差、变暗与溶解。

/** Hero 行注册键，供布局注册和背景进度计算共用。 */
internal const val HERO_ROW_KEY = "hero"

/** 背景图上探比例：视差下沉不露底（静止基准位绘制期补偿一半）。 */

/** 背景视差滞后下沉上限（f=1 时；48dp < 上探余量 90dp，永不露底）。 */
internal val BACKDROP_DRIFT_DP = 24.dp

/** 背景联动完全展开时的最大遮罩 alpha。 */
private const val BACKDROP_DIM_MAX = 0.45f

/**
 * Hero 完全离场（滚过自身高度）时的溶解程度：0.5 = 半黑。
 *
 * 用户口径：「翻到继续观看行时应该半黑，到下面时应该全黑」。整组 alpha
 * 到 0 才算全黑，所以这里取一半，再往下滚一个内容行补到 1。
 */
internal const val HERO_EXIT_DISSOLVE = 0.5f

/**
 * 首个内容行在列表里的下标：0 = Hero，之后才是内容行。
 *
 * Hero 滚出视口后用它把「首可见行」换算成「离场后又滚了几行」。
 */
private const val FIRST_CONTENT_ROW_INDEX = 1

/** 背景视差死区（dp）：软斜坡起点，屏蔽横向移焦点引起的纵向微抖。 */
internal val BACKDROP_DEAD_ZONE_DP = 16.dp

/** Hero 背景随条目切换的 crossfade 时长。 */
private const val HERO_BACKDROP_FADE_MS = 300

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
