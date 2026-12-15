package com.novum.tv.cast

import androidx.lifecycle.ViewModel
import com.novum.tv.core.cast.CastSession
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@HiltViewModel
class CastViewModel @Inject constructor(
    private val controller: DlnaCastController,
) : ViewModel() {
    val session: StateFlow<CastSession?> = controller.session
    // Progress is for the sender. Only session changes and commands affect the TV UI.
    val activeSession = session.map { it?.takeIf(CastSession::started) }.distinctUntilChanged { old, new ->
        old?.id == new?.id && old?.commandRevision == new?.commandRevision && old?.transportState == new?.transportState
    }

    fun updatePlayer(source: CastSession, positionMs: Long, durationMs: Long?, playWhenReady: Boolean) =
        controller.updatePlayer(source, positionMs, durationMs, playWhenReady)

    fun stop(sessionId: String) = controller.stopPlayer(sessionId)

    fun playbackFailed(sessionId: String, positionMs: Long) = controller.playbackFailed(sessionId, positionMs)

    fun retry(sessionId: String) { controller.requestPlay(sessionId) }
}
