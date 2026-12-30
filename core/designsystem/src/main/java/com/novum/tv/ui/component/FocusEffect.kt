package com.novum.tv.ui.component

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidatePlacement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import com.novum.tv.ui.theme.NovumDimens
import com.novum.tv.ui.theme.NovumFocusTokens
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 不带阴影的轻量焦点动效，用于图标按钮等只需缩放反馈的元素。
 *
 * 使用 `hasFocus` 支持包含可聚焦子项的容器，如 [NovumCard] 的图片与文字。
 * 焦点交接只更新放置层级，动画值在图层中读取，避免重新组合和测量卡片内容。
 *
 * @param scale 聚焦缩放比例。
 */
fun Modifier.tvFocusScale(scale: Float = NovumDimens.FocusScale): Modifier =
    this then FocusScaleElement(scale)

private data class FocusScaleElement(val scale: Float) : ModifierNodeElement<FocusScaleNode>() {
    override fun create() = FocusScaleNode(scale)
    override fun update(node: FocusScaleNode) = node.updateScale(scale)
    override fun InspectorInfo.inspectableProperties() {
        name = "tvFocusScale"
        properties["scale"] = scale
    }
}

private class FocusScaleNode(private var scale: Float) :
    Modifier.Node(), FocusEventModifierNode, LayoutModifierNode {
    override val shouldAutoInvalidate = false
    private var focused = false
    private var animatedScale by mutableFloatStateOf(1f)
    private var animation: Job? = null
    private val layer: GraphicsLayerScope.() -> Unit = {
        scaleX = animatedScale
        scaleY = animatedScale
        clip = false
    }

    override fun onFocusEvent(focusState: FocusState) {
        if (focused == focusState.hasFocus) return
        focused = focusState.hasFocus
        invalidatePlacement()
        animateScale()
    }

    fun updateScale(value: Float) {
        if (scale == value) return
        scale = value
        if (focused && isAttached) animateScale()
    }

    private fun animateScale() {
        animation?.cancel()
        animation = coroutineScope.launch {
            animate(
                initialValue = animatedScale,
                targetValue = if (focused) scale else 1f,
                animationSpec = tween(
                    durationMillis = NovumDimens.FocusAnimationMs,
                    easing = FastOutSlowInEasing,
                ),
            ) { value, _ -> animatedScale = value }
        }
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            placeable.placeWithLayer(
                0, 0,
                zIndex = if (focused) NovumFocusTokens.FocusZIndex else 0f,
                layerBlock = layer,
            )
        }
    }

    override fun onReset() {
        resetAnimation()
        invalidatePlacement()
    }

    override fun onDetach() = resetAnimation()

    private fun resetAnimation() {
        animation?.cancel()
        animation = null
        focused = false
        animatedScale = 1f
    }
}
