package com.novum.tv.data.remote.emby

import com.novum.tv.core.network.di.NetworkModule
import com.novum.tv.data.session.ServiceKind
import com.novum.tv.data.session.Session
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JellyfinApiUrlTest {
    @Test fun preservesProxyPathAndTranslatesOnlyUserResourceCalls() {
        val base = "https://tv.example/library/jellyfin/".toHttpUrl()
        val routes = mapOf(
            "Views" to "UserViews", "Items" to "Items", "Items/Resume" to "UserItems/Resume",
            "Items/Latest" to "Items/Latest", "Items/film" to "Items/film",
            "FavoriteItems/film" to "UserFavoriteItems/film", "PlayedItems/film" to "UserPlayedItems/film",
            "Items/film/UserData" to "UserItems/film/UserData",
        )
        routes.forEach { (resource, target) ->
            val url = requireNotNull(base.resolve("Users/viewer/$resource?Limit=12")).jellyfinApiUrl(base)
            assertEquals("/library/jellyfin/$target", url.encodedPath)
            assertEquals("viewer", url.queryParameter("userId"))
            assertEquals("12", url.queryParameter("Limit"))
        }
        listOf("Users/AuthenticateByName", "Sessions/Playing", "Items/film/PlaybackInfo?UserId=viewer").forEach {
            val url = requireNotNull(base.resolve(it))
            assertEquals(url, url.jellyfinApiUrl(base))
        }
    }

    @Test fun directPlayAndResumeAreExplicitInTheProductionJson() {
        val json = NetworkModule.provideJson()
        for (paused in listOf(true, false)) {
            val report = PlaybackProgressDto("movie", 50_000_000L, paused, true, "DirectPlay", "playing")
            val data = json.encodeToJsonElement(PlaybackProgressDto.serializer(), report).jsonObject
            assertEquals(paused.toString(), data.getValue("IsPaused").jsonPrimitive.content)
            assertEquals("true", data.getValue("CanSeek").jsonPrimitive.content)
            assertEquals("DirectPlay", data.getValue("PlayMethod").jsonPrimitive.content)
            assertEquals("50000000", data.getValue("PositionTicks").jsonPrimitive.content)
        }
    }

    @Test fun actualRetrofitCallsSwitchRoutesAndQueryFieldsWithTheAccount() = runBlocking {
        val requests = CopyOnWriteArrayList<Pair<String, String>>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            requests += exchange.requestMethod to exchange.requestURI.toASCIIString()
            val body = when {
                exchange.requestURI.path.endsWith("/film") -> """{"Id":"film","IsFavorite":true}"""
                else -> """{"Items":[{"Name":"Cinema"}],"TotalRecordCount":1}"""
            }.toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val root = "http://127.0.0.1:" + server.address.port
            val account = Session("$root/proxy", "fixture", "viewer", "Name", "Server", "id", ServiceKind.Jellyfin)
            val holder = SessionHolder().apply { update(account) }
            val factory = EmbyClientFactory(Json { ignoreUnknownKeys = true }, holder)
            val api = factory.api(account.server, holder.capture())
            assertEquals("Cinema", api.views("viewer").Items.single().Name)
            api.items("viewer", searchTerm = "A & B")
            api.resume("viewer")
            assertEquals(true, api.addFavorite("viewer", "film").IsFavorite)
            api.removeFavorite("viewer", "film")
            holder.update(account.copy(serviceKind = ServiceKind.Emby))
            factory.api(account.server).views("viewer")
            val urls = requests.map { (root + it.second).toHttpUrl() }
            assertEquals(listOf("/proxy/UserViews", "/proxy/Items", "/proxy/UserItems/Resume",
                "/proxy/UserFavoriteItems/film", "/proxy/UserFavoriteItems/film", "/proxy/Users/viewer/Views"),
                urls.map { it.encodedPath })
            assertNull(urls.first().queryParameter("Fields"))
            assertEquals("A & B", urls[1].queryParameter("SearchTerm"))
            assertTrue("Overview" in urls[1].queryParameter("Fields").orEmpty())
            assertTrue("ImageTags" !in urls[1].queryParameter("Fields").orEmpty())
            assertTrue("ImageTags" in urls.last().queryParameter("Fields").orEmpty())
            assertEquals(listOf("GET", "GET", "GET", "POST", "DELETE", "GET"), requests.map { it.first })
        } finally { server.stop(0) }
    }
}
