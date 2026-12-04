package com.novum.tv.data.repository

import com.novum.tv.data.remote.emby.EmbyImages
import com.novum.tv.data.remote.emby.ItemDto
import com.novum.tv.testing.FakeMediaStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MediaMappersClearLogoTest {
    @Test
    fun itemLogoTakesPrecedenceOverTheInheritedLogoInBothModels() {
        val item = ItemDto(Id = "episode", Type = "Episode", SeriesId = "show",
            ImageTags = mapOf("Logo" to "own-version"),
            ParentLogoItemId = "parent", ParentLogoImageTag = "parent-version")

        assertLogo(item, EmbyImages.logo(SERVER, "episode", "own-version"))
    }

    @Test
    fun inheritedLogoUsesTheServerProvidedAncestorAndCacheTagInBothModels() {
        val item = ItemDto(Id = "episode", Type = "Episode", SeriesId = "show",
            ParentLogoItemId = "artwork-owner", ParentLogoImageTag = "parent-version")

        assertLogo(item, EmbyImages.logo(SERVER, "artwork-owner", "parent-version"))
    }

    @Test
    fun episodeDetailKeepsTheSeriesLogoWhenTheParentMetadataIsOmitted() {
        val item = ItemDto(Id = "episode", Type = "Episode", SeriesId = "show")

        assertLogo(item, EmbyImages.logo(SERVER, "show", null))
    }

    @Test
    fun blankOwnLogoDoesNotHideAUsableInheritedLogo() {
        val item = ItemDto(Id = "episode", Type = "Episode", ImageTags = mapOf("Logo" to " "),
            ParentLogoItemId = "show", ParentLogoImageTag = "parent-version")

        assertLogo(item, EmbyImages.logo(SERVER, "show", "parent-version"))
    }

    @Test
    fun parentLogoWithoutACacheTagStillUsesItsActualOwner() {
        assertLogo(ItemDto(Id = "episode", Type = "Episode", SeriesId = "show",
            ParentLogoItemId = "season"), EmbyImages.logo(SERVER, "season", null))
    }

    @Test
    fun missingOrBlankLogoMetadataKeepsTheTextFallbackAvailable() {
        val item = ItemDto(Id = "movie", Type = "Movie", ImageTags = mapOf("Logo" to " "),
            ParentLogoItemId = " ", ParentLogoImageTag = "orphan-tag")

        assertNull(item.toDetail(SERVER, "movie", FakeMediaStrings).logoUrl)
        assertNull(item.toHomeEntry(SERVER, FakeMediaStrings)!!.logoUrl)
        assertLogo(ItemDto(Id = "episode", Type = "Episode", SeriesId = "show",
            ParentLogoItemId = " ", ParentLogoImageTag = "orphan-tag"),
            EmbyImages.logo(SERVER, "show", null))
    }

    private fun assertLogo(item: ItemDto, expected: String) {
        assertEquals(expected, item.toDetail(SERVER, requireNotNull(item.Id), FakeMediaStrings).logoUrl)
        assertEquals(expected, item.toHomeEntry(SERVER, FakeMediaStrings)!!.logoUrl)
    }

    private companion object {
        const val SERVER = "https://media.example/emby"
    }
}
