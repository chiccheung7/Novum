package com.novum.tv.core.player

/** Narrow, measured workaround for the TCL 32-bit Android 11 decoder path. */
internal object MdkVideoCompatibility {
    fun profile(device: String, model: String, board: String, sdk: Int, abis: List<String>): String {
        val testedDevices = setOf("tcl_mt5879_cn", "tcl_mt5879_cn_db")
        val testedDevice = listOf(device, model, board).any { it.lowercase() in testedDevices }
        return if (sdk == 30 && testedDevice && "armeabi-v7a" in abis && "arm64-v8a" !in abis) {
            // Hardware decode remains enabled. Only its broken zero-copy image
            // interop is bypassed; this is not a blanket software fallback.
            "copied-mediacodec"
        } else "default"
    }
}
