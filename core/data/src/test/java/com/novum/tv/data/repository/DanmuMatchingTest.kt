package com.novum.tv.data.repository

import com.novum.tv.model.DanmuAnime
import com.novum.tv.model.DanmuEpisode
import com.novum.tv.model.DanmuMatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DanmuMatchingTest {
    private val target = DanmuTarget("星 海", 2, 68)

    @Test fun matchesBySeriesSeasonAndNumberInsteadOfTrustingTheFirstResult() {
        val correct = DanmuMatch("correct", "第 068 話", "星海 第二季")
        val other = listOf(
            DanmuMatch("different", "第68集", "星海物语"),
            DanmuMatch("season", "第68集", "星海 S01"),
            DanmuMatch("episode", "S02E67", "星海"),
            DanmuMatch("conflict", "S01E68", "星海 第二季"),
        )
        assertEquals(correct, target.fileMatch(other + correct))
        for (wrong in other) assertNull(target.fileMatch(listOf(wrong)))
        assertNull(target.fileMatch(listOf(correct, correct.copy(episodeId = "duplicate"))))
    }

    @Test fun searchRequiresAUniqueSameTitleAndPrefersExplicitSeason() {
        val exact = DanmuAnime("target", "星海 Season 2")
        val names = listOf(DanmuAnime("other", "星海传"), DanmuAnime("first", "星海 第一季"))
        assertNull(target.searchResult(names))
        assertEquals(exact, target.searchResult(names + DanmuAnime("all", "星海") + exact))
        assertNull(target.searchResult(names + exact + DanmuAnime("dup", "星海 第二季")))
    }

    @Test fun labelledEpisodesWorkInEitherOrderWithSpecialsAndMissingNumbers() {
        val rows = listOf(DanmuEpisode("SP", "番外 第68集"), DanmuEpisode("a", "第 70 集"),
            DanmuEpisode("b", "第六十八话"), DanmuEpisode("c", "第7集"))
        assertEquals(2, target.episodeIndex(rows))
        assertEquals(1, target.episodeIndex(rows.reversed()))
        assertNull(target.episodeIndex(rows, requireSeason = true))
        assertNull(target.episodeIndex(rows + DanmuEpisode("d", "68. 另一版")))
        assertNull(target.copy(season = 0).episodeIndex(rows))
    }

    @Test fun specialSeasonCannotBorrowRegularEpisodeAndUnnumberedLabelsRetainRawNumbers() {
        val special = target.copy(season = 0)
        assertNull(special.fileMatch(listOf(DanmuMatch("regular", "第68集", "星海"))))
        assertEquals("68 · 海边", DanmuEpisode("id", "海边", "68").displayTitle())
        assertEquals("第68集 海边", DanmuEpisode("id", "第68集 海边", "68").displayTitle())
        assertEquals(0, target.episodeIndex(listOf(DanmuEpisode("id", "第68期 2026-01-01"))))
    }

    @Test fun supportsStructuredValuesFullWidthAndCommonLabelsWithoutInferringFromIds() {
        for (name in listOf("EP068", "第６８集", "68. 开始", "68", "第68期", "S02E068", "Episode 68")) {
            assertEquals(name, 0, target.episodeIndex(listOf(DanmuEpisode("1", name))))
        }
        assertEquals(0, target.episodeIndex(listOf(DanmuEpisode("id", "开始", "068"))))
        assertEquals(0, target.episodeIndex(listOf(DanmuEpisode("id", "S02E68")), requireSeason = true))
        for (name in listOf("SP68", "第68.5集", "第68-69集", "S01E68", "第68集 预告", "2023年", "开始", "EP680")) {
            assertNull(name, target.episodeIndex(listOf(DanmuEpisode("68", name))))
        }
        assertNull(target.episodeIndex(listOf(DanmuEpisode("68", "第68话", "69"))))
        assertNull(target.episodeIndex(listOf(DanmuEpisode("68", "第68话", "68.5"))))
    }
}
