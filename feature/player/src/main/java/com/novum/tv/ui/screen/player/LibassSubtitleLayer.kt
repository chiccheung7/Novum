package com.novum.tv.ui.screen.player

import android.view.View
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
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
import com.novum.tv.model.PlaybackPlan
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumType
import io.github.peerless2012.ass.media.widget.AssSubtitleView

/** A missing native session keeps Media3's existing text fallback, including ASS. */
internal fun usesLibassSubtitles(sessionAvailable: Boolean, assSelected: Boolean, plan: PlaybackPlan): Boolean =
    sessionAvailable && assSelected && !plan.serverSubtitleSelection && plan.burnedInSubtitleLabel == null

/** Native font scaling retains the author's relative font sizes and bilingual line order. */
internal fun libassFontScale(sizeLevel: Int): Float = when (sizeLevel.coerceIn(1, 4)) {
    1 -> 0.8f
    3 -> 1.25f
    4 -> 1.5f
    else -> 1f
}

/** Manual subtitle height plus the automatic lift used while playback controls are visible. */
internal fun libassSubtitleLift(offsetLevel: Int, controlsShown: Boolean): Dp {
    val manualLift = when (offsetLevel.coerceIn(0, 4)) {
        1 -> 40.dp
        2 -> 80.dp
        3 -> (-40).dp
        4 -> (-80).dp
        else -> 0.dp
    }
    return manualLift + if (controlsShown) 112.dp else 0.dp
}

/**
 * Transparent ASS-only GL overlay. The video continues on its original hardware SurfaceView.
 * No Media3 cue normalization, font replacement, black-bar relocation or wall-clock delay applies.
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
    modifier: Modifier = Modifier,
) {
    val failed by session.renderingFailed.collectAsStateWithLifecycle()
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
    }
}

/** Keep the native failure visible while its track is selected; never alter burn-in preferences. */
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
