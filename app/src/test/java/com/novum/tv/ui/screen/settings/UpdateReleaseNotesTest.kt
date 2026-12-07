package com.novum.tv.ui.screen.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateReleaseNotesTest {
    @Test
    fun commonMarkdownBecomesReadableParagraphsAndLists() {
        val markdown = """
            # 更新说明
            修复 **播放** 与 _字幕_，详见 [说明](https://example.com/notes)。

            ## 功能
            - 新增 `AV1` 支持
            - [x] 修复已完成项
            - [ ] 后续项目
            1) 保留升级步骤
            > 备份设置后再升级。<br>支持回退。
        """.trimIndent()

        assertEquals("""
            更新说明

            修复 播放 与 字幕，详见 说明。

            功能

            • 新增 AV1 支持
            ✓ 修复已完成项
            □ 后续项目
            1. 保留升级步骤
            备份设置后再升级。
            支持回退。
        """.trimIndent(), formatUpdateReleaseNotes(markdown))
    }

    @Test
    fun multipleSectionsAndImportantTailBeyond240CharactersRemainIntact() {
        val notes = "# 改进\n" + "- 常规修复与性能改进。\n".repeat(40) + "\n## 升级注意事项\n请先备份设置，首次启动会执行数据库迁移。"
        val formatted = formatUpdateReleaseNotes(notes)

        assertTrue(formatted.length > 240)
        assertTrue(formatted.endsWith("升级注意事项\n\n请先备份设置，首次启动会执行数据库迁移。"))
        assertFalse(formatted.endsWith("…"))
    }

    @Test
    fun excessiveBlankLinesAndWindowsNewlinesAreNormalized() {
        assertEquals("首段\n\n第二段\n第三段", formatUpdateReleaseNotes("\r\n 首段 \r\n\r\n\r\n\r\n第二段\r第三段 \r\n"))
    }

    @Test
    fun codeContentTablesAndHtmlDetailsKeepTheirText() {
        val notes = """
            <details><summary>兼容说明</summary>
            <!-- release-only comment -->
            ```text
            python tools/tcast/tcast_push.py TV_IP novum.apk
            ```
            | 系统 | 状态 |
            | --- | :---: |
            | Android TV | **支持** |
            </details>
        """.trimIndent()
        assertEquals("兼容说明\n\npython tools/tcast/tcast_push.py TV_IP novum.apk\n\n系统 · 状态\n\nAndroid TV · 支持", formatUpdateReleaseNotes(notes))
    }

    @Test
    fun totalLimitPrefersALineBoundaryAndExplicitlyMarksOmittedText() {
        val line = "更新说明".repeat(24)
        val notes = List(200) { line }.joinToString("\n")
        val formatted = formatUpdateReleaseNotes(notes)

        assertTrue(formatted.length <= MAX_UPDATE_RELEASE_NOTES_LENGTH)
        assertTrue(formatted.endsWith("\n\n…"))
        assertTrue(formatted.removeSuffix("\n\n…").lines().all { it == line })
    }

    @Test
    fun oversizedSingleParagraphDoesNotSplitASurrogatePair() {
        val formatted = formatUpdateReleaseNotes("😀".repeat(MAX_UPDATE_RELEASE_NOTES_LENGTH))

        assertTrue(formatted.length <= MAX_UPDATE_RELEASE_NOTES_LENGTH)
        val visibleText = formatted.removeSuffix("\n\n…")
        assertFalse(visibleText.last().isHighSurrogate())
        assertEquals(0, visibleText.length % 2)
    }

    @Test
    fun markdownWithoutVisibleNotesUsesTheCallersEmptyNotesFallback() {
        assertEquals("", formatUpdateReleaseNotes("<!-- pending -->\n---\n\n"))
    }

    @Test
    fun oversizedSeparatorDoesNotOverflowTheMarkdownParserStack() {
        assertEquals("正文", formatUpdateReleaseNotes("-".repeat(30_000) + "\n正文"))
    }
}
