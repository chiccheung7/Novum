package com.novum.tv.ui.screen.detail

import com.novum.tv.model.CastMember
import com.novum.tv.model.Episode
import com.novum.tv.model.MediaDetail
import org.junit.Assert.assertEquals
import org.junit.Test

class DetailBackdropTest {
    @Test
    fun episodeImageWinsOverSeriesAndDetailImages() {
        val detail = detail(backdrop = "detail", poster = "poster")
        val episode = episode(image = "episode", seriesWide = "series")

        assertEquals("episode", detailBackdropUrl(detail, episode))
    }

    @Test
    fun missingEpisodeImageFallsBackToSeriesWideThenDetailBackdrop() {
        val detail = detail(backdrop = "detail", poster = "poster")

        assertEquals("series", detailBackdropUrl(detail, episode(image = null, seriesWide = "series")))
        assertEquals("detail", detailBackdropUrl(detail, episode(image = null, seriesWide = null)))
        assertEquals("poster", detailBackdropUrl(detail(backdrop = null, poster = "poster"), null))
        assertEquals("detail", detailBackdropUrl(detail, episode(image = " ", seriesWide = "")))
        assertEquals("series", detailBackdropUrl(detail, episode(image = "failed", seriesWide = "series"), setOf("failed")))
    }

    private fun detail(backdrop: String?, poster: String?) = MediaDetail(
        id = "series",
        title = "测试剧集",
        type = "Series",
        year = null,
        rating = null,
        officialRating = null,
        runtimeMinutes = null,
        overview = null,
        genres = emptyList(),
        posterUrl = poster,
        backdropUrl = backdrop,
        isFavorite = false,
        played = false,
        resumePositionMs = 0L,
        childCount = null,
        premiereDate = null,
        status = null,
        cast = emptyList<CastMember>(),
        studios = emptyList(),
    )

    private fun episode(image: String?, seriesWide: String?) = Episode(
        id = "episode",
        title = "第一集",
        seasonIndex = 1,
        index = 1,
        played = false,
        progressMs = 0L,
        runtimeMinutes = 45,
        imageUrl = image,
        seriesWideUrl = seriesWide,
        overview = null,
    )
}
