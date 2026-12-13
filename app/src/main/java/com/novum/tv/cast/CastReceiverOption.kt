package com.novum.tv.cast

import androidx.compose.runtime.compositionLocalOf

internal data class CastReceiverOption(val enabled: Boolean, val onChange: (Boolean) -> Unit)
internal val LocalCastReceiver = compositionLocalOf<CastReceiverOption?> { null }
