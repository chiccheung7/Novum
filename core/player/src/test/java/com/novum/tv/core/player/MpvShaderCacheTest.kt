package com.novum.tv.core.player

import java.io.IOException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MpvShaderCacheTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun createsPrivateSubdirectoryAndReusesItWithoutRemovingCompiledShaders() {
        val calls = mutableListOf<Pair<String, String>>()
        val root = temporary.newFolder("app-cache")
        val setOption: (String, String) -> Int = { name, value -> calls += name to value; 0 }
        assertTrue(configureMpvShaderCache({ root }, setOption))
        val directory = root.resolve("mpv-shaders")
        assertTrue(directory.isDirectory)
        directory.resolve("compiled-shader.bin").writeText("cached")
        assertTrue(configureMpvShaderCache({ root }, setOption))
        assertEquals(listOf("gpu-shader-cache-dir" to directory.absolutePath,
            "gpu-shader-cache-dir" to directory.absolutePath), calls)
        assertEquals("cached", directory.resolve("compiled-shader.bin").readText())
    }

    @Test fun anUnavailableCacheRootDoesNotSubmitAnOptionOrAbortPlayback() {
        assertFalse(configureMpvShaderCache({ throw IOException("cache unavailable") }) { _, _ ->
            fail("No usable cache directory"); 0
        })
    }

    @Test fun aFileAtTheCacheDirectoryDoesNotSubmitAnOptionOrReplaceTheFile() {
        val root = temporary.newFolder("app-cache")
        root.resolve("mpv-shaders").writeText("preserve")
        assertFalse(configureMpvShaderCache({ root }) { _, _ -> fail("Not a directory"); 0 })
        assertEquals("preserve", root.resolve("mpv-shaders").readText())
    }

    @Test fun storageSecurityFailureIsOptional() {
        assertFalse(configureMpvShaderCache({ throw SecurityException("unwritable") }) { _, _ ->
            fail("No usable cache directory"); 0
        })
    }

    @Test fun anUnsupportedOptionDoesNotAbortPlayback() {
        assertFalse(configureMpvShaderCache({ temporary.root }) { _, _ -> -5 })
    }

    @Test fun anOptionExceptionDoesNotAbortPlayback() {
        assertFalse(configureMpvShaderCache({ temporary.root }) { _, _ ->
            throw IllegalArgumentException("option rejected")
        })
    }
}
