package com.novum.tv.ui.screen.player

import android.view.View
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Text
import com.novum.tv.core.designsystem.R
import com.novum.tv.core.player.LibassSession
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumType
import io.github.peerless2012.ass.media.widget.AssSubtitleView

/** A missing native session keeps Media3's existing text fallback, including ASS. */
internal fun usesLibassSubtitles(sessionAvailable: Boolean, assSelected: Boolean): Boolean =
    sessionAvailable && assSelected

/** Native font scaling retains the author's relative font sizes and bilingual line order. */
internal fun libassFontScale(sizeLevel: Int): Float = when (sizeLevel.coerceIn(0, 4)) {
    0 -> 0.7f
    1 -> 0.85f
    3 -> 1.23f
    4 -> 1.54f
    else -> 1f
}

/** Manual subtitle height plus the automatic lift used while playback controls are visible. */
internal fun libassSubtitleLift(offsetLevel: Int, controlsShown: Boolean): Dp {
    val manualLift = subtitleManualLift(offsetLevel)
    if (!controlsShown) return manualLift
    return SUBTITLE_BOTTOM_WITH_CONTROLS - SUBTITLE_BOTTOM_IDLE + manualLift.coerceAtLeast(0.dp)
}

/**
 * Transparent ASS-only GL overlay. The video continues on its original hardware SurfaceView.
 * Keep the script's own margins and positioned signs inside its original video rectangle.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun LibassSubtitleLayer(
    session: LibassSession,
    sizeLevel: Int,
    offsetLevel: Int,
    controlsShown: Boolean,
    subtitleDelayMs: Long,
    videoAspectRatio: Float?,
    scaleMode: VideoScaleMode,
    weightLevel: Int = 1,
    primaryLanguage: String = "",
    modifier: Modifier = Modifier,
) {
    val failed by session.renderingFailed.collectAsStateWithLifecycle()
    val dialogueCues by session.dialogueCues.collectAsStateWithLifecycle()
    LaunchedEffect(session, sizeLevel) { session.setFontScale(libassFontScale(sizeLevel)) }
    LaunchedEffect(session, subtitleDelayMs) { session.setSubtitleDelayMs(subtitleDelayMs) }
    val lift = animateDpAsState(
        targetValue = libassSubtitleLift(offsetLevel, controlsShown),
        animationSpec = tween(200),
        label = "libassSubtitleLift",
    )
    BoxWithConstraints(modifier = modifier.clipToBounds(), contentAlignment = Alignment.Center) {
        if (!failed) {
            val viewport = videoViewport(maxWidth.value, maxHeight.value, videoAspectRatio, scaleMode)
            key(session) {
                AndroidView(
                    factory = { context ->
                        AssSubtitleView(context, session.handler).apply {
                            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                        }
                    },
                    modifier = Modifier.requiredSize(viewport.width.dp, viewport.height.dp)
                        .graphicsLayer { translationY = -lift.value.toPx() },
                )
            }
        } else {
            LibassRenderFailureHint(Modifier.align(Alignment.TopCenter).padding(horizontal = 32.dp, vertical = 96.dp))
        }
        // Ordinary bottom dialogue is extracted before it reaches libass and shares Media3's
        // measured black-bar placement, bilingual styling, font controls and user offsets.
        SubtitleLayer(
            cues = dialogueCues,
            sizeLevel = sizeLevel,
            offsetLevel = offsetLevel,
            controlsShown = controlsShown,
            videoAspectRatio = videoAspectRatio,
            scaleMode = scaleMode,
            modifier = Modifier.fillMaxSize(),
            weightLevel = weightLevel,
            primaryLanguage = primaryLanguage,
        )
    }
}

/** Keep the native failure visible while its local subtitle track remains selected. */
@Composable
internal fun LibassRenderFailureHint(modifier: Modifier = Modifier) {
    Text(
        text = stringResource(R.string.player_subtitle_libass_failed),
        style = NovumType.Caption,
        color = NovumPalette.Paper,
        modifier = modifier
            .background(NovumPalette.PanelOverlay, RoundedCornerShape(10.dp))
            .padding(horizontal = 20.dp, vertical = 10.dp),
    )
}
