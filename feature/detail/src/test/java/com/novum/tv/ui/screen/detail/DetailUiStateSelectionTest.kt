package com.novum.tv.ui.screen.detail

import com.novum.tv.core.state.UiState
import com.novum.tv.data.repository.ItemPlaybackPrefsStore
import com.novum.tv.model.Episode
import com.novum.tv.model.MediaDetail
import com.novum.tv.model.MediaVersionOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class DetailUiStateSelectionTest {
    @Test
    fun repeatedSelectionAndVersionReadsDoNotRescanTheSeason() {
        val episodes = CountingEpisodes(List(1_000) { episode("e$it") })
        val selected = episodes.last()
        val state = state(episodes).copy(
            episodeContextId = selected.id,
            rememberedPrefs = ItemPlaybackPrefsStore.ItemPrefs(selected.id, mediaSourceId = selected.versions.single().sourceId),
        )
        assertSame(selected, state.currentEpisode)
        val initialReads = episodes.reads
        repeat(100) {
            assertSame(selected, state.currentEpisode)
            assertSame(selected.versions, state.currentVersions)
            assertSame(selected.versions.single(), state.currentVersion)
        }
        assertEquals(initialReads, episodes.reads)
    }

    @Test
    fun copiesResolveSelectionThenAnchorThenDefaultFromTheirOwnInputs() {
        val first = episode("first", played = true)
        val next = episode("next")
        val selected = episode("selected")
        val original = state(listOf(first, next, selected)).copy(
            episodeContextId = selected.id, currentEpisodeId = first.id,
        )
        assertSame(selected, original.currentEpisode)
        assertSame(first, original.copy(episodeContextId = null).currentEpisode)
        assertSame(first, original.copy(episodeContextId = "missing").currentEpisode)
        assertSame(next, original.copy(episodeContextId = null, currentEpisodeId = null).currentEpisode)
        assertSame(next, original.copy(episodeContextId = "missing", currentEpisodeId = "missing").currentEpisode)
        assertSame(selected, original.currentEpisode)
    }

    @Test
    fun replacingEpisodesRefreshesSelectedMetadataWithoutChangingTheOldSnapshot() {
        val episode = episode("selected")
        val original = state(listOf(episode)).copy(episodeContextId = episode.id)
        val updated = episode.copy(played = true, progressMs = 9_000L, versions = listOf(MediaVersionOption("updated")))
        val refreshed = original.copy(episodes = listOf(updated))
        assertSame(updated, refreshed.currentEpisode)
        assertEquals("updated", refreshed.currentVersion?.sourceId)
        assertSame(episode, original.currentEpisode)
        assertNull(original.copy(episodes = emptyList()).currentEpisode)
    }

    @Test
    fun defaultSelectionUsesFirstUnplayedThenFirstAndIgnoresMovieOrLoadingEpisodes() {
        val first = episode("first", played = true)
        val next = episode("next")
        val original = state(listOf(first, next))
        assertSame(next, original.currentEpisode)
        assertSame(first, original.copy(episodes = listOf(first, next.copy(played = true))).currentEpisode)
        assertNull(original.copy(episodes = emptyList()).currentEpisode)
        assertNull(original.copy(detail = UiState.Loading).currentEpisode)
        assertNull(original.copy(detail = UiState.Success(checkNotNull(original.data).copy(type = "Movie"))).currentEpisode)
    }

    private fun state(episodes: List<Episode>) = DetailUiState(
        detail = UiState.Success(MediaDetail(
            id = "series", title = "Series", type = "Series", year = null, rating = null,
            officialRating = null, runtimeMinutes = null, overview = null, genres = emptyList(),
            posterUrl = null, backdropUrl = null, isFavorite = false, played = false,
            resumePositionMs = 0L, childCount = null, premiereDate = null, status = null,
            cast = emptyList(), studios = emptyList(),
        )),
        episodes = episodes,
    )

    private fun episode(id: String, played: Boolean = false) = Episode(
        id = id, title = id, seasonIndex = 1, index = 1, played = played, progressMs = 0L,
        runtimeMinutes = 40, imageUrl = null, overview = null, versions = listOf(MediaVersionOption(id)),
    )

    private class CountingEpisodes(private val values: List<Episode>) : AbstractList<Episode>() {
        var reads = 0
            private set
        override val size get() = values.size
        override fun get(index: Int): Episode {
            reads++
            return values[index]
        }
    }
}
