package com.novum.tv.ui.screen.player

/**
 * Retains a probe's interrupted playback until the same media item and session are foregrounded.
 * Call from the player's application thread. Tokens are reference identities: a late completion
 * from an older probe must never clear or restore a newer interruption.
 */
internal class MediaProbePlaybackRecovery(
    private val currentItem: () -> Any?,
    private val currentOwner: () -> Any,
    private val isForeground: () -> Boolean,
    private val restore: (Long, Boolean) -> Unit,
) {
    internal class Token internal constructor(
        internal val item: Any,
        internal val owner: Any,
        internal val positionMs: Long,
        internal val playWhenReady: Boolean,
    )

    private var pending: Token? = null

    fun begin(item: Any, owner: Any, positionMs: Long, playWhenReady: Boolean): Token =
        Token(item, owner, positionMs, playWhenReady).also { pending = it }

    fun complete(token: Token) {
        if (pending !== token) return
        restorePending()
    }

    fun onForeground() {
        restorePending()
    }

    fun invalidate() {
        pending = null
    }

    private fun restorePending() {
        val token = pending ?: return
        if (currentItem() !== token.item || currentOwner() !== token.owner) {
            pending = null
            return
        }
        if (!isForeground()) return
        // Clear before calling out, so a synchronous media callback or a new begin cannot replay it.
        pending = null
        restore(token.positionMs, token.playWhenReady)
    }
}
