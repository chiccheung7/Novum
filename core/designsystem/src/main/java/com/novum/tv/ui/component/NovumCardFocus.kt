package com.novum.tv.ui.component

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.tv.material3.Border
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Glow
import com.novum.tv.ui.theme.NovumFocusTokens
import com.novum.tv.ui.theme.NovumPalette

// Android 11 及以下的电视首次绘制原生模糊阴影时，渲染线程可能同步编译多组着色器。
private val useLayerGlow = Build.VERSION.SDK_INT <= Build.VERSION_CODES.R

val novumCardGlow = if (useLayerGlow) CardDefaults.glow() else CardDefaults.glow(
    focusedGlow = Glow(NovumPalette.CardGlow, NovumFocusTokens.GlowElevation),
    pressedGlow = Glow(NovumPalette.CardGlowPressed, NovumFocusTokens.GlowElevation / 2),
)

@Composable
fun novumCardBorder() = CardDefaults.border(
    border = Border.None,
    focusedBorder = Border(BorderStroke(NovumFocusTokens.OutlineWidth, NovumPalette.Paper),
        inset = NovumFocusTokens.OutlineInset),
    pressedBorder = Border(BorderStroke(NovumFocusTokens.OutlineWidth, NovumPalette.PaperPressed),
        inset = NovumFocusTokens.OutlineInset),
)

/** 只在当前焦点卡上绘制同形柔光，与 TV Material 共用按压状态。 */
@Composable
fun Modifier.legacyCardGlow(shape: Shape, interactions: InteractionSource): Modifier {
    if (!useLayerGlow) return this
    var focused by remember { mutableStateOf(false) }
    val observed = onFocusChanged { focused = it.isFocused }
    if (!focused) return observed
    val pressed by interactions.collectIsPressedAsState()
    val shadow = if (pressed) {
        Shadow(radius = NovumFocusTokens.GlowElevation / 2, color = NovumPalette.CardGlowPressed)
    } else {
        Shadow(radius = NovumFocusTokens.GlowElevation, color = NovumPalette.CardGlow)
    }
    return observed.dropShadow(shape, shadow)
}
