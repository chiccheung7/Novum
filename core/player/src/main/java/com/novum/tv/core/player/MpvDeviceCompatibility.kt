package com.novum.tv.core.player

import com.novum.tv.data.settings.MpvDecodeMode

/**
 * Effective decode choices for device/renderer combinations verified on physical hardware.
 *
 * The exact TCL model and board below stall with MediaCodec zero-copy plus enhanced scaling
 * on a local 4K Main10 fixture; copy-back passes the same checks. This is a compatibility
 * workaround, not a zero-copy fix or a guarantee of smooth 4K playback. Other devices and
 * explicit user choices retain their existing paths, including standard-quality Auto.
 */
object MpvDeviceCompatibility {
    /**
     * Resolve the engine configuration without changing the user's persisted [requested] mode.
     * A caller switching this result must replace the decoder while preserving playback state;
     * changing only the scaling properties of the old zero-copy instance is insufficient.
     */
    fun effectiveDecodeMode(
        requested: MpvDecodeMode,
        highQuality: Boolean,
        model: String,
        board: String,
    ): MpvDecodeMode = if (
        requested == MpvDecodeMode.Auto && highQuality &&
        model == "tcl_mt5879_cn" && board == "tcl_mt5879_cn_db"
    ) MpvDecodeMode.Copy else requested
}
