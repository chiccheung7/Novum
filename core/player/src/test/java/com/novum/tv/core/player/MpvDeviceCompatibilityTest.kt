package com.novum.tv.core.player

import com.novum.tv.data.settings.MpvDecodeMode
import org.junit.Assert.assertEquals
import org.junit.Test

class MpvDeviceCompatibilityTest {
    @Test
    fun autoUsesCopyOnlyForTheVerifiedModelAndBoard() {
        assertEquals(MpvDecodeMode.Copy, resolve(MpvDecodeMode.Auto))
        assertEquals("mediacodec-copy", MpvPlaybackPolicy.hwdec(resolve(MpvDecodeMode.Auto), 30))
    }

    @Test
    fun verifiedAutoKeepsCopyAcrossAndroidApiLevels() {
        val effective = resolve(MpvDecodeMode.Auto)
        for (sdkInt in listOf(25, 26, 30, 35)) {
            assertEquals("mediacodec-copy", MpvPlaybackPolicy.hwdec(effective, sdkInt))
        }
    }

    @Test
    fun explicitCopyAndSoftwareChoicesRemainUnchanged() {
        for (requested in listOf(MpvDecodeMode.Copy, MpvDecodeMode.Software)) {
            assertEquals(requested, resolve(requested))
        }
    }

    @Test
    fun bothModelAndBoardMustMatchInsteadOfRecognizingOneField() {
        for ((model, board) in listOf(
            "tcl_mt5879_cn" to "",
            "" to "tcl_mt5879_cn_db",
            "tcl_mt5879_cn" to "other_board",
            "other_model" to "tcl_mt5879_cn_db",
        )) {
            assertEquals(MpvDecodeMode.Auto, resolve(MpvDecodeMode.Auto, model, board))
        }
    }

    @Test
    fun similarPrefixesSuffixesAndAlternateBoardRevisionsDoNotBroadenTheWorkaround() {
        for ((model, board) in listOf(
            "tcl_mt5879_cn_pro" to "tcl_mt5879_cn_db",
            "prefix_tcl_mt5879_cn" to "tcl_mt5879_cn_db",
            "tcl_mt5879_cn" to "tcl_mt5879_cn_db2",
            "tcl_mt5879_cn" to "tcl_mt5879_cn_db_extra",
            "tcl_mt5879_cn" to "tcl_mt5879_cn",
            "TCL_MT5879_CN" to "tcl_mt5879_cn_db",
            "tcl_mt5879_cn " to "tcl_mt5879_cn_db",
        )) {
            assertEquals(MpvDecodeMode.Auto, resolve(MpvDecodeMode.Auto, model, board))
        }
    }

    @Test
    fun sharedHardwareIdentifiersDoNotIdentifyTheVerifiedDevice() {
        for ((model, board) in listOf(
            "mt9952" to "mt9952",
            "other_mt9952_tv" to "tcl_mt5879_cn_db",
            "tcl_mt5879_cn" to "mt9952",
            "tcl_mt5879_cn" to "mt5879",
            "" to "",
        )) {
            for (requested in MpvDecodeMode.entries) {
                assertEquals(requested, resolve(requested, model, board))
            }
        }
    }

    @Test
    fun qualityToggleChangesScalingWithoutReturningToZeroCopy() {
        val requested = MpvDecodeMode.Auto
        val configurations = listOf(false, true, false, true).map {
            resolve(requested) to MpvPlaybackPolicy.scaling(it)
        }
        assertEquals(
            List(4) { MpvDecodeMode.Copy },
            configurations.map { it.first },
        )
        assertEquals(listOf("bilinear", "lanczos", "bilinear", "lanczos"), configurations.map { it.second.upscale })
        assertEquals(listOf("bilinear", "mitchell", "bilinear", "mitchell"), configurations.map { it.second.downscale })
        assertEquals(MpvDecodeMode.Auto, requested)
    }

    @Test
    fun unrecognizedDevicesRetainAllModesAndAutoZeroCopyPreference() {
        for (requested in MpvDecodeMode.entries) {
            assertEquals(requested, resolve(requested, "generic_tv", "generic_board"))
        }
        val effective = resolve(MpvDecodeMode.Auto, "generic_tv", "generic_board")
        assertEquals("mediacodec,mediacodec-copy", MpvPlaybackPolicy.hwdec(effective, 30))
    }

    private fun resolve(
        requested: MpvDecodeMode,
        model: String = "tcl_mt5879_cn",
        board: String = "tcl_mt5879_cn_db",
    ): MpvDecodeMode = MpvDeviceCompatibility.effectiveDecodeMode(requested, model, board)
}
