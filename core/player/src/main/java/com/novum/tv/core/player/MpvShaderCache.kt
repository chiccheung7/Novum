package com.novum.tv.core.player

import java.io.File

/** Disk shader caching is optional: storage or option failures must not prevent playback. */
internal fun configureMpvShaderCache(
    cacheRoot: () -> File,
    setOption: (String, String) -> Int,
): Boolean = try {
    val directory = File(cacheRoot(), "mpv-shaders")
    if ((!directory.isDirectory && !directory.mkdirs()) || !directory.canWrite()) false
    else setOption("gpu-shader-cache-dir", directory.absolutePath) >= 0
} catch (_: Exception) {
    false
}
