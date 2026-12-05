package com.novum.tv.core.player

import com.novum.tv.data.settings.MpvDecodeMode

/**
 * Effective decode choices for device/renderer combinations verified on physical hardware.
 *
 * The exact TCL model and board below stall with MediaCodec zero-copy plus enhanced scaling
 * on a local 4K Main10 fixture. Returning to standard zero-copy after an enhancement change
 * also timed out during real playback after a transport reset. Keep Auto on copy-back for
 * this device, independent of scaling, so a quality toggle never re-enters that path.
 * This is a compatibility workaround, not a zero-copy or network fix, or a guarantee of
 * smooth 4K playback. Other devices and explicit user choices retain their existing paths.
 */
object MpvDeviceCompatibility {
    /**
     * Resolve the engine configuration without changing the user's persisted [requested] mode.
     * Decode-mode changes still replace the decoder through playback continuity; quality
     * changes update scaling on the same compatible instance.
     */
    fun effectiveDecodeMode(
        requested: MpvDecodeMode,
        model: String,
        board: String,
    ): MpvDecodeMode = if (
        requested == MpvDecodeMode.Auto &&
        model == "tcl_mt5879_cn" && board == "tcl_mt5879_cn_db"
    ) MpvDecodeMode.Copy else requested
}
