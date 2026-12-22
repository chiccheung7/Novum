package com.novum.tv.ui.theme

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import com.novum.tv.core.designsystem.R

/**
 * Inter 用于拉丁字与数字，中文回落系统黑体。字号统一按 960×540dp TV 画布标定。
 * 标题与正文保持清晰层级，系统 fontScale 继续由 Compose 处理。
 * 调用处引用本表，避免在页面里散落字号字面量。
 */
private val NovumFontFamily = FontFamily(
    Font(R.font.inter_regular, weight = FontWeight.Normal),
    Font(R.font.inter_medium, weight = FontWeight.Medium),
    Font(R.font.inter_semibold, weight = FontWeight.SemiBold),
)

object NovumType {

    val Display: TextStyle = TextStyle(
        fontFamily = NovumFontFamily,
        fontSize = 40.sp,
        lineHeight = 48.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.sp,
    )

    val Title: TextStyle = TextStyle(
        fontFamily = NovumFontFamily,
        fontSize = 32.sp,
        lineHeight = 40.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.sp,
    )

    val DialogTitle = Title.copy(fontSize = 28.sp, lineHeight = 36.sp)

    val Section: TextStyle = TextStyle(
        fontFamily = NovumFontFamily,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.sp,
    )

    val Body: TextStyle = TextStyle(
        fontFamily = NovumFontFamily,
        fontSize = 18.sp,
        lineHeight = 26.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = 0.2.sp,
    )

    val Synopsis: TextStyle = TextStyle(
        fontFamily = NovumFontFamily,
        fontSize = 16.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = 0.2.sp,
    )

    val BodyStrong: TextStyle = TextStyle(
        fontFamily = NovumFontFamily,
        fontSize = 18.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.sp,
    )

    val CardTitle: TextStyle = TextStyle(
        fontFamily = NovumFontFamily,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.sp,
    )

    val Button: TextStyle = TextStyle(
        fontFamily = NovumFontFamily,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.5.sp,
    )

    val ButtonLg: TextStyle = TextStyle(
        fontFamily = NovumFontFamily,
        fontSize = 18.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.5.sp,
    )

    val Caption: TextStyle = TextStyle(
        fontFamily = NovumFontFamily,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = 0.3.sp,
    )

    val Label: TextStyle = TextStyle(
        fontFamily = NovumFontFamily,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.4.sp,
    )

    /** 居中分步登录：标题、双选项、表单和辅助说明。 */
    val LoginTitle = Title.copy(fontWeight = FontWeight.Medium)
    val LoginChoice = TextStyle(fontFamily = NovumFontFamily, fontSize = 24.sp, lineHeight = 32.sp, fontWeight = FontWeight.Medium)
    val LoginBody = Body
    val LoginCaption = TextStyle(fontFamily = NovumFontFamily, fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.Normal)
    val LoginBrand = TextStyle(fontFamily = NovumFontFamily, fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 2.sp)

    /**
     * 播放页字幕档位：18 / 22 / 26 / 32 / 40sp。
     *
     * 档位值由本表提供；SubtitleLayer 按字号 × 1.35 计算行高。
     */
    val SubtitleSizes: List<TextUnit> = listOf(18.sp, 22.sp, 26.sp, 32.sp, 40.sp)

    /** 字幕档位取值：[sizeLevel] 0–4，越界钳到最近档（SubtitleLayer 唯一消费）。 */
    fun subtitleSize(sizeLevel: Int): TextUnit =
        SubtitleSizes[sizeLevel.coerceIn(0, SubtitleSizes.lastIndex)]
}
