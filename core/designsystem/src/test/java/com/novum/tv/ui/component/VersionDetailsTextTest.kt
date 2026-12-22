package com.novum.tv.ui.component

import org.junit.Assert.assertEquals
import org.junit.Test

class VersionDetailsTextTest {
    @Test
    fun multilineAudioAndSubtitleValuesStayAlignedUnderTheirFirstValue() {
        assertEquals("English\n　　　中文", formatVersionDetailValue("音轨", "English\n中文"))
        assertEquals("简体中文\n　　　English\n　　　日本語", formatVersionDetailValue("字幕", "简体中文\nEnglish\n日本語"))
    }

    @Test
    fun singleLineValuesRemainUnchanged() {
        assertEquals("4K HDR", formatVersionDetailValue("视频", "4K HDR"))
    }
}
