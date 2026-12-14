package com.novum.tv.ui.component

import android.os.Build
import androidx.compose.foundation.BorderStroke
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

/** 图片、演职员和登录选项使用同一组状态，静止时不发光。 */
val novumCardGlow = CardDefaults.glow(
    focusedGlow = Glow(NovumPalette.CardGlow, NovumFocusTokens.GlowElevation),
    pressedGlow = Glow(NovumPalette.CardGlowPressed, NovumFocusTokens.GlowElevation / 2),
)

@Composable
fun novumCardBorder(idle: Border = Border.None) = CardDefaults.border(
    border = idle,
    focusedBorder = Border(BorderStroke(NovumFocusTokens.OutlineWidth, NovumPalette.Paper),
        inset = NovumFocusTokens.OutlineInset),
    pressedBorder = Border(BorderStroke(NovumFocusTokens.OutlineWidth, NovumPalette.PaperPressed),
        inset = NovumFocusTokens.OutlineInset),
)

/** TV Material 仅在 API 28+ 绘制 Glow。旧电视只对当前焦点卡片绘制一次同形柔光。 */
@Composable
fun Modifier.legacyCardGlow(shape: Shape): Modifier {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) return this
    var focused by remember { mutableStateOf(false) }
    val observed = onFocusChanged { focused = it.isFocused }
    if (!focused) return observed
    return observed.dropShadow(shape, Shadow(radius = NovumFocusTokens.GlowElevation, color = NovumPalette.CardGlow))
}
