package com.novum.tv.cast

import android.content.Context
import com.novum.tv.core.designsystem.R as DesignR
import com.novum.tv.core.cast.CastSession
import com.novum.tv.core.cast.CastTransportState
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

@Singleton
class DlnaCastController @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val _session = MutableStateFlow<CastSession?>(null)
    val session = _session.asStateFlow()

    fun setMedia(rawUrl: String, title: String, mimeType: String) {
        val url = requireNotNull(DlnaSoapCodec.mediaUrl(rawUrl)) { "Unsupported media URL" }
        val pathTitle = runCatching { java.net.URI(url).path.substringAfterLast('/').substringBeforeLast('.') }.getOrNull()
        _session.value = CastSession(java.util.UUID.randomUUID().toString(), url,
            title.ifBlank { pathTitle?.takeIf(String::isNotBlank) ?: context.getString(DesignR.string.cast_receiving_media) }.take(256),
            mimeType.takeIf { it.contains('/') } ?: "video/*")
    }
    fun play() = requestPlay(null)

    fun requestPlay(sessionId: String?): Boolean {
        _session.update { current ->
            if (current == null || sessionId != null && current.id != sessionId) return false
            current.copy(
                started = true,
                transportState = CastTransportState.PLAYING,
                commandRevision = current.commandRevision + 1,
                retryRevision = current.retryRevision + if (current.transportState == CastTransportState.ERROR) 1 else 0,
            )
        }
        return true
    }

    fun pause(sessionId: String? = null): Boolean {
        _session.update { current ->
            if (current == null || !current.started || current.transportState == CastTransportState.ERROR ||
                sessionId != null && current.id != sessionId
            ) return false
            current.copy(transportState = CastTransportState.PAUSED, commandRevision = current.commandRevision + 1)
        }
        return true
    }

    fun stop() { _session.value = null }

    fun stopPlayer(sessionId: String) {
        _session.update { current -> current?.takeUnless { it.id == sessionId } }
    }

    fun seek(positionMs: Long, sessionId: String? = null): Boolean {
        _session.update { current ->
            if (current == null || current.transportState == CastTransportState.ERROR ||
                sessionId != null && current.id != sessionId
            ) return false
            current.copy(
                positionMs = positionMs.coerceIn(0L, current.durationMs ?: Long.MAX_VALUE),
                seekRevision = current.seekRevision + 1,
                commandRevision = current.commandRevision + 1,
            )
        }
        return true
    }

    fun updatePlayer(source: CastSession, positionMs: Long, durationMs: Long?, playWhenReady: Boolean) {
        _session.update { current ->
            if (current == null || !current.started || current.id != source.id ||
                current.commandRevision != source.commandRevision || current.transportState == CastTransportState.ERROR
            ) return@update current
            current.copy(
                positionMs = positionMs.coerceAtLeast(0L),
                durationMs = durationMs?.takeIf { it > 0L } ?: current.durationMs,
                transportState = if (playWhenReady) CastTransportState.PLAYING else CastTransportState.PAUSED,
            )
        }
    }

    fun playbackFailed(sessionId: String, positionMs: Long) {
        _session.update { current ->
            if (current?.id != sessionId) current else current.copy(
                transportState = CastTransportState.ERROR,
                positionMs = positionMs.coerceAtLeast(0),
                commandRevision = current.commandRevision + 1,
            )
        }
    }
}
