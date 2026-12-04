package com.novum.tv.ui.screen.player

/** One skip per saved marker and playback session, so rewinding can replay an intro. */
internal class PlayerMarkerAutoSkip {
    private var consumedIntro: Long? = null
    private var consumedOutro: Long? = null

    fun nextAction(
        positionMs: Long,
        durationMs: Long,
        introEndMs: Long?,
        outroStartMs: Long?,
        autoSkipIntro: Boolean,
        autoSkipOutro: Boolean,
    ): MarkerSkipAction? {
        if (durationMs <= 0L || positionMs < 0L || positionMs >= durationMs) return null
        val intro = introEndMs?.takeIf { it > 0L && it < durationMs }
        val outro = validatedOutroStartMs(durationMs, introEndMs, outroStartMs)
        if (intro == null) consumedIntro = null
        if (outro == null) consumedOutro = null
        if (autoSkipIntro && intro != null && consumedIntro != intro) {
            // Resuming after the intro also consumes it: a later manual rewind is intentional.
            consumedIntro = intro
            if (positionMs < intro) return MarkerSkipAction.Intro(intro)
        }
        if (autoSkipOutro && outro != null && consumedOutro != outro && positionMs >= outro) {
            consumedOutro = outro
            return MarkerSkipAction.Outro(durationMs)
        }
        return null
    }
}

internal sealed interface MarkerSkipAction {
    val targetPositionMs: Long

    data class Intro(override val targetPositionMs: Long) : MarkerSkipAction
    data class Outro(override val targetPositionMs: Long) : MarkerSkipAction
}
