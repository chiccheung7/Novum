package com.novum.tv.cast

import android.content.Context
import androidx.compose.runtime.compositionLocalOf
import androidx.core.content.edit

internal data class CastReceiverOption(val enabled: Boolean, val onChange: (Boolean) -> Unit)
internal val LocalCastReceiver = compositionLocalOf<CastReceiverOption?> { null }

/** Only the user's choice persists. Permission or network failures can disable this session. */
internal var Context.dlnaReceivingEnabled: Boolean
    get() = getSharedPreferences("dlna", Context.MODE_PRIVATE).getBoolean("enabled", true)
    set(value) = getSharedPreferences("dlna", Context.MODE_PRIVATE).edit { putBoolean("enabled", value) }
