package com.novum.tv.data.remote.emby

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EmbyImagesTest {
    @Test
    fun ordinaryImageUrlsKeepTheirExistingCacheKeys() {
        val server = "https://media.example/emby/"
        assertEquals("https://media.example/emby/Items/item/Images/Primary?maxWidth=540&tag=version",
            EmbyImages.primary(server, "item", "version"))
        assertEquals("https://media.example/emby/Items/item/Images/Thumb?maxWidth=240&tag=version",
            EmbyImages.thumb(server, "item", "version", maxWidth = 240))
        assertEquals("https://media.example/emby/Items/item/Images/Backdrop?maxWidth=1920&tag=version",
            EmbyImages.backdrop(server, "item", "version"))
        assertEquals("https://media.example/emby/Items/item/Images/Logo?maxHeight=240&tag=version",
            EmbyImages.logo(server, "item", "version"))
    }

    @Test
    fun imagePathsPrecedeRoutingQueriesAndFragmentsWhileIdsAndTagsAreEscaped() {
        val itemId = "item/id?#"
        val tag = "version+tag&next=?#"
        for (suffix in listOf("/proxy/emby", "/proxy/emby/")) {
            val server = "https://media.example$suffix?route=one%2Ftwo#section"
            val images = listOf(
                "Primary" to EmbyImages.primary(server, itemId, tag),
                "Thumb" to EmbyImages.thumb(server, itemId, tag),
                "Backdrop" to EmbyImages.backdrop(server, itemId, tag),
                "Logo" to EmbyImages.logo(server, itemId, tag),
            )
            images.forEach { (type, value) ->
                val url = value.toHttpUrl()
                assertEquals("/proxy/emby/Items/item%2Fid%3F%23/Images/$type", url.encodedPath)
                assertEquals("one/two", url.queryParameter("route"))
                assertEquals(tag, url.queryParameter("tag"))
                assertEquals(setOf("route", "tag", if (type == "Logo") "maxHeight" else "maxWidth"), url.queryParameterNames)
                assertNull(url.fragment)
            }
        }
    }
}
