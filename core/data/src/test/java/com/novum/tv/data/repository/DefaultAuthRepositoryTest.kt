package com.novum.tv.data.repository

import com.novum.tv.core.dispatcher.DispatcherProvider
import com.novum.tv.core.error.NovumError
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.remote.emby.AuthRequestDto
import com.novum.tv.data.remote.emby.AuthResultDto
import com.novum.tv.data.remote.emby.EmbyApi
import com.novum.tv.data.remote.emby.UserDataDto
import com.novum.tv.data.remote.emby.EmbyApiProvider
import com.novum.tv.data.remote.emby.EmbyClientFactory
import com.novum.tv.data.remote.emby.ItemDto
import com.novum.tv.data.remote.emby.PublicInfoDto
import com.novum.tv.data.remote.emby.PersonDto
import com.novum.tv.data.remote.emby.QueryResultDto
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.remote.emby.UserDto
import com.novum.tv.data.session.Session
import com.novum.tv.data.session.SessionStore
import com.novum.tv.data.session.ServiceKind
import com.novum.tv.data.remote.uhd.UhdNowClient
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.json.Json
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response as OkHttpResponse
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import com.novum.tv.testing.FakeMediaStrings
import com.novum.tv.testing.EmbyApiStub

/**
 * 登录仓储测试：验证协议探测、成功路径与错误分类。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DefaultAuthRepositoryTest {

    private val dispatcher: CoroutineDispatcher = StandardTestDispatcher()

    private val dispatchers = object : DispatcherProvider {
        override val default = dispatcher
        override val io = dispatcher
        override val main = dispatcher
    }

    @Test
    fun passwordLoginKeepsEnteredNameAndSubsequentCodeLoginClearsIt() = runTest(dispatcher) {
        val holder = SessionHolder()
        val store = FakeSessionStore()
        val requests = CopyOnWriteArrayList<String>()
        val client = UhdNowClient(Json, holder, OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request.url.encodedPath
            val data = when {
                request.url.encodedPath.endsWith("/login") ->
                    """{"token":"password-session","expires_at":"2027-01-01T00:00:00Z"}"""
                request.url.encodedPath.endsWith("/login/code") ->
                    """{"token":"new-code-session","expires_at":"2027-01-01T00:00:00Z"}"""
                request.url.encodedPath.endsWith("/subscriptions/me") -> """{"user_id":"actual-account"}"""
                else -> error("Unexpected authentication request")
            }
            OkHttpResponse.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"ok":true,"data":$data}""".toResponseBody("application/json".toMediaType())).build()
        }.build())
        val repository = DefaultAuthRepository(FixedProvider(FakeEmbyApi()), store, holder, dispatchers, FakeMediaStrings, client)

        val passwordLogin = repository.loginUhd("https://media.example", "previous-user", "old-password", remember = true)
        assertTrue(passwordLogin is NovumResult.Success)
        assertEquals("previous-user", holder.userName)
        holder.update(null)
        assertEquals("previous-user", repository.restore()?.userName)
        requests.clear()

        val result = repository.loginUhd("https://media.example", "previous-user", "old-password", "04281753", remember = true)

        assertTrue(result is NovumResult.Success)
        assertEquals("actual-account", holder.userId)
        assertEquals("", holder.userName)
        assertEquals("", store.saved?.userName)
        assertEquals("", repository.lastUsername())
        assertEquals("", repository.restore()?.userName)
        assertEquals(null, store.rememberedPassword)
        assertEquals(listOf("/api/v1/stream/login/code", "/api/v1/stream/subscriptions/me"), requests.toList())
    }

    @Test
    fun rememberChoicePreservesOptOutAndUsesEnabledFallbackOnReadFailure() = runTest(dispatcher) {
        val optedOutStore = object : SessionStore by FakeSessionStore() {
            override suspend fun shouldRememberCredentials(): Boolean = false
        }
        val optedOut = DefaultAuthRepository(FixedProvider(FakeEmbyApi()), optedOutStore, SessionHolder(), dispatchers, FakeMediaStrings)
        assertFalse(optedOut.shouldRememberCredentials())
        val failingStore = object : SessionStore by FakeSessionStore() {
            override suspend fun shouldRememberCredentials(): Boolean = throw IOException("read failed")
        }
        val fallback = DefaultAuthRepository(FixedProvider(FakeEmbyApi()), failingStore, SessionHolder(), dispatchers, FakeMediaStrings)
        assertTrue(fallback.shouldRememberCredentials())
    }

    @Test
    fun logsInWithFirstReachableCandidate() = runTest(dispatcher) {
        val api = FakeEmbyApi()
        val store = FakeSessionStore()
        val repository = DefaultAuthRepository(
            clients = FixedProvider(api),
            sessionStore = store,
            sessionHolder = SessionHolder(),
            dispatchers = dispatchers,
            strings = FakeMediaStrings,
        )

        val result = repository.login("192.0.2.26", "kid", "pw", remember = true)

        assertTrue(result is NovumResult.Success)
        assertEquals("http://192.0.2.26:8096", (result as NovumResult.Success<Session>).value.server)
        assertEquals("token-1", store.saved?.token)
        assertEquals("我的影院", store.saved?.serverName)
        assertEquals("pw", store.rememberedPassword)
    }

    @Test
    fun authenticationAndSubsequentRequestsUseOneStableDeviceWithoutTheOldAccountsToken() = runTest(dispatcher) {
        val requests = CopyOnWriteArrayList<Triple<String, String?, String?>>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            requests += Triple(exchange.requestURI.path,
                exchange.requestHeaders.getFirst("X-Emby-Authorization"),
                exchange.requestHeaders.getFirst("X-Emby-Token"))
            exchange.requestBody.use { it.readBytes() }
            val body = if (exchange.requestURI.path.endsWith("AuthenticateByName")) {
                """{"AccessToken":"new-token","User":{"Id":"uid-new","Name":"new-user"}}"""
            } else """{"ServerName":"Fixture"}"""
            val bytes = body.toByteArray()
            exchange.responseHeaders.set("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val holder = SessionHolder().apply {
                update(Session(baseUrl, "old-token", "uid-old", "old-user", "Fixture", "old-device"))
            }
            val clients = EmbyClientFactory(Json { ignoreUnknownKeys = true }, holder)
            val store = FakeSessionStore()
            val repository = DefaultAuthRepository(clients, store, holder, dispatchers, FakeMediaStrings)

            assertTrue(repository.login(baseUrl, "new-user", "pw", remember = true) is NovumResult.Success)
            clients.api(baseUrl).publicInfo()

            assertEquals(listOf("/System/Info/Public", "/Users/AuthenticateByName", "/System/Info/Public"),
                requests.map { it.first })
            assertTrue("Login and authenticated calls must retain the persisted device ID",
                requests.all { it.second.orEmpty().contains("DeviceId=\"device-1\"") })
            assertEquals(listOf(null, null, "new-token"), requests.map { it.third })
            assertEquals("device-1", holder.deviceId)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun jellyfinLoginUsesModernAuthorizationHeaderAndPersistsTheSelectedProvider() = runTest(dispatcher) {
        val seen = CopyOnWriteArrayList<Pair<String, String?>>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            seen += exchange.requestURI.path to exchange.requestHeaders.getFirst("Authorization")
            exchange.requestBody.use { it.readBytes() }
            val body = if (exchange.requestURI.path.endsWith("AuthenticateByName"))
                """{"AccessToken":"jellyfin-token","User":{"Id":"jellyfin-user","Name":"viewer"}}"""
            else """{"ServerName":"Jellyfin fixture"}"""
            val bytes = body.toByteArray()
            exchange.responseHeaders.set("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val holder = SessionHolder()
            val clients = EmbyClientFactory(Json { ignoreUnknownKeys = true }, holder)
            val store = FakeSessionStore()
            val repository = DefaultAuthRepository(clients, store, holder, dispatchers, FakeMediaStrings)

            val result = repository.loginProviderForIntent(
                repository.beginLoginIntent(), baseUrl, "viewer", "secret", ServiceKind.Jellyfin, remember = true,
            )
            clients.api(baseUrl, holder.capture()).publicInfo()

            assertTrue(result is NovumResult.Success)
            assertEquals(ServiceKind.Jellyfin, holder.capture().serviceKind)
            assertEquals(ServiceKind.Jellyfin, store.saved?.serviceKind)
            assertEquals("secret", store.rememberedPassword)
            assertEquals(listOf("/System/Info/Public", "/Users/AuthenticateByName", "/System/Info/Public"), seen.map { it.first })
            assertTrue(seen.all { it.second.orEmpty().startsWith("MediaBrowser Client=\"Novum\"") })
            assertTrue(seen.all { it.second.orEmpty().contains("DeviceId=\"device-1\"") })
            assertFalse(seen.first().second.orEmpty().contains("Token="))
            assertFalse(seen[1].second.orEmpty().contains("Token="))
            assertTrue(seen.last().second.orEmpty().endsWith(", Token=\"jellyfin-token\""))
        } finally { server.stop(0) }
    }

    @Test
    fun missingBlankAndIdOnlyNamesFallBackToTheCurrentSignInName() = runTest(dispatcher) {
        val store = FakeSessionStore()
        val holder = SessionHolder()
        for (kind in listOf(ServiceKind.Emby, ServiceKind.Jellyfin)) {
            for ((index, name) in listOf(null, "  ", " UID-1 ").withIndex()) {
                val api = FakeEmbyApi(returnedName = { name })
                val repository = DefaultAuthRepository(FixedProvider(api), store, holder, dispatchers, FakeMediaStrings)
                val entered = "家庭影院-$kind-$index"
                val result = repository.loginProviderForIntent(
                    repository.beginLoginIntent(), "https://tv.local", entered, "pw", kind, remember = true,
                )
                assertTrue(result is NovumResult.Success)
                assertEquals(entered, holder.userName)
                assertEquals(entered, repository.lastUsername())
                holder.update(null)
                assertEquals(entered, repository.restore()?.userName)
                assertEquals("uid-1", holder.userId)
            }
        }
    }

    @Test
    fun rememberDisabledStoresIdentityOnly() = runTest(dispatcher) {
        val api = FakeEmbyApi(returnedName = { "" })
        val store = FakeSessionStore()
        val holder = SessionHolder()
        val repository = DefaultAuthRepository(
            clients = FixedProvider(api),
            sessionStore = store,
            sessionHolder = holder,
            dispatchers = dispatchers,
            strings = FakeMediaStrings,
        )

        val result = repository.login("192.0.2.26", "kid", "pw", remember = false)

        assertTrue(result is NovumResult.Success)
        // 不落盘会话：回到本机会被判为未登录
        assertEquals(null, store.saved)
        // 但仍记住服务器+用户名供预填
        assertEquals("http://192.0.2.26:8096", store.identityServer)
        assertEquals("kid", store.identityUsername)
        assertEquals("kid", holder.userName)
        assertEquals(null, store.rememberedPassword)
        // 本次内存会话照常建立，播放立即可用
        assertEquals("token-1", holder.token)
    }

    @Test
    fun fallsBackToHttpsWhenHttpFails() = runTest(dispatcher) {
        val api = FakeEmbyApi(failingBaseUrls = setOf("http://tv.local:8096"))
        val repository = DefaultAuthRepository(
            clients = FixedProvider(api),
            sessionStore = FakeSessionStore(),
            sessionHolder = SessionHolder(),
            dispatchers = dispatchers,
            strings = FakeMediaStrings,
        )

        val result = repository.login("tv.local", "kid", "pw")

        assertTrue(result is NovumResult.Success)
        assertEquals("https://tv.local:443", (result as NovumResult.Success<Session>).value.server)
    }

    @Test
    fun mapsUnauthorizedToUnauthorizedError() = runTest(dispatcher) {
        val api = FakeEmbyApi(unauthorized = true)
        val repository = DefaultAuthRepository(
            clients = FixedProvider(api),
            sessionStore = FakeSessionStore(),
            sessionHolder = SessionHolder(),
            dispatchers = dispatchers,
            strings = FakeMediaStrings,
        )

        val result = repository.login("192.0.2.26", "kid", "bad")

        assertTrue(result is NovumResult.Failure)
        assertTrue((result as NovumResult.Failure).error is NovumError.Unauthorized)
    }

    @Test
    fun rejectsInvalidAddress() = runTest(dispatcher) {
        val repository = DefaultAuthRepository(
            clients = FixedProvider(FakeEmbyApi()),
            sessionStore = FakeSessionStore(),
            sessionHolder = SessionHolder(),
            dispatchers = dispatchers,
            strings = FakeMediaStrings,
        )

        val result = repository.login("   ", "kid", "pw")

        assertTrue(result is NovumResult.Failure)
    }

    @Test
    fun pendingLoginCannotRestoreSessionAfterLogout() = runTest(dispatcher) {
        val authenticated = CompletableDeferred<Unit>()
        val store = FakeSessionStore()
        val holder = SessionHolder()
        val repository = DefaultAuthRepository(
            FixedProvider(FakeEmbyApi(beforeAuthenticate = { authenticated.await() })),
            store,
            holder,
            dispatchers,
            FakeMediaStrings,
        )
        val login = async { repository.login("https://tv.local", "kid", "pw", remember = true) }
        runCurrent()

        repository.logout()
        authenticated.complete(Unit)

        assertTrue(login.await() is NovumResult.Failure)
        assertEquals(null, store.saved)
        assertEquals("", holder.token)
    }

    @Test
    fun revokedOrForeignIntentDoesNotStartAuthentication() = runTest(dispatcher) {
        var requests = 0
        val store = FakeSessionStore()
        val repository = DefaultAuthRepository(
            FixedProvider(FakeEmbyApi(beforeAuthenticate = { requests++ })),
            store, SessionHolder(), dispatchers, FakeMediaStrings,
        )
        val revoked = repository.beginLoginIntent()
        repository.invalidateLoginIntent(revoked)
        assertTrue(repository.loginForIntent(revoked, "https://tv.local", "kid", "pw", true) is NovumResult.Failure)

        val otherRepository = DefaultAuthRepository(FixedProvider(FakeEmbyApi()), FakeSessionStore(),
            SessionHolder(), dispatchers, FakeMediaStrings)
        assertTrue(repository.loginForIntent(otherRepository.beginLoginIntent(), "https://tv.local", "kid", "pw", true)
            is NovumResult.Failure)
        assertEquals(0, requests)
        assertEquals(null, store.saved)
    }

    @Test
    fun returningDuringPublicProbeDoesNotSubmitTheOldPassword() = runTest(dispatcher) {
        val releaseProbe = CompletableDeferred<Unit>()
        var authenticationRequests = 0
        val api = FakeEmbyApi(beforePublicInfo = { releaseProbe.await() },
            beforeAuthenticate = { authenticationRequests++ })
        val store = FakeSessionStore()
        val holder = SessionHolder()
        val repository = DefaultAuthRepository(FixedProvider(api), store, holder, dispatchers, FakeMediaStrings)
        val intent = repository.beginLoginIntent()
        val login = async { repository.loginForIntent(intent, "https://tv.local", "kid", "pw", true) }
        runCurrent()

        repository.invalidateLoginIntent(intent)
        releaseProbe.complete(Unit)

        assertTrue(login.await() is NovumResult.Failure)
        assertEquals(0, authenticationRequests)
        assertEquals(null, store.saved)
        assertEquals("", holder.token)
    }

    @Test
    fun leavingWhileNonCancellableSaveFinishesScrubsDiskAndNeverPublishesTheOldSession() = runTest(dispatcher) {
        val saveCommitted = CompletableDeferred<Unit>()
        val releaseSave = CompletableDeferred<Unit>()
        val store = FakeSessionStore().apply {
            afterSave = { saveCommitted.complete(Unit); releaseSave.await() }
        }
        val holder = SessionHolder()
        val repository = DefaultAuthRepository(FixedProvider(FakeEmbyApi()), store, holder, dispatchers, FakeMediaStrings)
        val intent = repository.beginLoginIntent()
        val login = async { repository.loginForIntent(intent, "https://old.local", "kid", "private", true) }
        saveCommitted.await()

        // This is the UI transition ordering: revoke before cancelling its request job.
        val revoke = async(start = CoroutineStart.UNDISPATCHED) { repository.invalidateLoginIntent(intent) }
        revoke.cancel()
        login.cancel()
        releaseSave.complete(Unit)
        login.join()
        revoke.join()

        assertEquals(null, store.saved)
        assertEquals(null, store.rememberedPassword)
        assertEquals("", holder.token)
        assertEquals(null, repository.restore())
    }

    @Test
    fun changingIntentDuringSaveCannotOverwriteTheNextAccount() = runTest(dispatcher) {
        val saveCommitted = CompletableDeferred<Unit>()
        val releaseSave = CompletableDeferred<Unit>()
        val store = FakeSessionStore().apply {
            afterSave = {
                if (this.saved?.userName == "first") {
                    saveCommitted.complete(Unit)
                    releaseSave.await()
                }
            }
        }
        val holder = SessionHolder()
        val repository = DefaultAuthRepository(FixedProvider(FakeEmbyApi()), store, holder, dispatchers, FakeMediaStrings)
        val firstIntent = repository.beginLoginIntent()
        val first = async { repository.loginForIntent(firstIntent, "https://old.local", "first", "old", true) }
        saveCommitted.await()

        val revoke = async(start = CoroutineStart.UNDISPATCHED) { repository.invalidateLoginIntent(firstIntent) }
        val nextIntent = repository.beginLoginIntent()
        val next = async { repository.loginForIntent(nextIntent, "https://new.local", "second", "new", true) }
        runCurrent()
        releaseSave.complete(Unit)

        assertTrue(first.await() is NovumResult.Failure)
        revoke.await()
        assertTrue(next.await() is NovumResult.Success)
        repository.invalidateLoginIntent(firstIntent)
        assertEquals("second", store.saved?.userName)
        assertEquals("new", store.rememberedPassword)
        assertEquals("https://new.local:443", holder.server)
    }

    @Test
    fun revokingImmediatelyAfterCommitStillRemovesTheSession() = runTest(dispatcher) {
        val store = FakeSessionStore()
        val holder = SessionHolder()
        val repository = DefaultAuthRepository(FixedProvider(FakeEmbyApi()), store, holder, dispatchers, FakeMediaStrings)
        val intent = repository.beginLoginIntent()
        assertTrue(repository.loginForIntent(intent, "https://tv.local", "kid", "private", true) is NovumResult.Success)

        repository.invalidateLoginIntent(intent)

        assertEquals(null, store.saved)
        assertEquals(null, store.rememberedPassword)
        assertEquals("", holder.token)
    }

    @Test
    fun uhdCodeIntentIsSingleUseAndAnAbandonedCommitCannotPublish() = runTest(dispatcher) {
        val saveCommitted = CompletableDeferred<Unit>()
        val releaseSave = CompletableDeferred<Unit>()
        val store = FakeSessionStore().apply {
            afterSave = { saveCommitted.complete(Unit); releaseSave.await() }
        }
        val holder = SessionHolder()
        var exchanges = 0
        val client = UhdNowClient(Json, holder, OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val data = when {
                request.url.encodedPath.endsWith("/login/code") -> {
                    exchanges++
                    """{"token":"one-use-session","expires_at":"2027-01-01T00:00:00Z"}"""
                }
                request.url.encodedPath.endsWith("/subscriptions/me") -> """{"user_id":"actual-account"}"""
                else -> error("Unexpected authentication request")
            }
            OkHttpResponse.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"ok":true,"data":$data}""".toResponseBody("application/json".toMediaType())).build()
        }.build())
        val repository = DefaultAuthRepository(FixedProvider(FakeEmbyApi()), store, holder, dispatchers, FakeMediaStrings, client)
        val intent = repository.beginLoginIntent()
        val login = async { repository.loginUhdForIntent(intent, "https://media.example", code = "00123456", remember = true) }
        saveCommitted.await()

        assertTrue(repository.loginUhdForIntent(intent, "https://media.example", code = "00123456", remember = true)
            is NovumResult.Failure)
        val revoke = async(start = CoroutineStart.UNDISPATCHED) { repository.invalidateLoginIntent(intent) }
        releaseSave.complete(Unit)

        assertTrue(login.await() is NovumResult.Failure)
        revoke.await()
        assertEquals(1, exchanges)
        assertEquals(null, store.saved)
        assertEquals("", holder.token)
    }

    @Test
    fun disablingRememberDuringLoginDoesNotSaveCredentialsAgain() = runTest(dispatcher) {
        val authenticated = CompletableDeferred<Unit>()
        val store = FakeSessionStore()
        val holder = SessionHolder()
        val repository = DefaultAuthRepository(
            FixedProvider(FakeEmbyApi(beforeAuthenticate = { authenticated.await() })),
            store,
            holder,
            dispatchers,
            FakeMediaStrings,
        )
        val login = async { repository.login("https://tv.local", "kid", "pw", remember = true) }
        runCurrent()

        repository.setRememberCredentials(false)
        authenticated.complete(Unit)

        assertTrue(login.await() is NovumResult.Success)
        assertEquals(null, store.saved)
        assertEquals(null, store.rememberedPassword)
        assertEquals("https://tv.local:443", store.identityServer)
        assertEquals("token-1", holder.token)
    }

    @Test
    fun cancellingRememberOptOutWhileLoginCommitsStillRemovesCredentials() = runTest(dispatcher) {
        val saveCommitted = CompletableDeferred<Unit>()
        val releaseSave = CompletableDeferred<Unit>()
        val store = FakeSessionStore().apply {
            afterSave = {
                saveCommitted.complete(Unit)
                releaseSave.await()
            }
        }
        val holder = SessionHolder()
        val repository = DefaultAuthRepository(FixedProvider(FakeEmbyApi()), store, holder, dispatchers, FakeMediaStrings)
        val login = async { repository.login("https://tv.local", "kid", "pw", remember = true) }
        saveCommitted.await()

        val optOut = async { repository.setRememberCredentials(false) }
        runCurrent()
        optOut.cancel()
        releaseSave.complete(Unit)
        assertTrue(login.await() is NovumResult.Success)
        optOut.join()

        assertEquals(null, store.saved)
        assertEquals(null, store.rememberedPassword)
        assertEquals("token-1", holder.token)
    }

    @Test
    fun slowOlderLoginCannotReplaceNewerAccount() = runTest(dispatcher) {
        val firstAuthenticated = CompletableDeferred<Unit>()
        val store = FakeSessionStore()
        val holder = SessionHolder()
        val repository = DefaultAuthRepository(
            FixedProvider(FakeEmbyApi(beforeAuthenticate = { body ->
                if (body.Username == "first") firstAuthenticated.await()
            })),
            store,
            holder,
            dispatchers,
            FakeMediaStrings,
        )
        val first = async { repository.login("https://first.local", "first", "pw", remember = true) }
        runCurrent()

        val second = repository.login("https://second.local", "second", "pw", remember = true)
        assertTrue(second is NovumResult.Success)
        firstAuthenticated.complete(Unit)

        assertTrue(first.await() is NovumResult.Failure)
        assertEquals("second", store.saved?.userName)
        assertEquals("https://second.local:443", holder.server)
    }

    @Test
    fun delayedRestoreCannotResurrectLoggedOutSession() = runTest(dispatcher) {
        val loaded = CompletableDeferred<Unit>()
        val releaseLoad = CompletableDeferred<Unit>()
        val oldSession = Session("https://tv.local", "old-token", "uid", "kid", "TV", "device-1")
        val store = FakeSessionStore().apply {
            saved = oldSession
            afterLoad = {
                loaded.complete(Unit)
                releaseLoad.await()
            }
        }
        val holder = SessionHolder().apply { update(oldSession) }
        val repository = DefaultAuthRepository(FixedProvider(FakeEmbyApi()), store, holder, dispatchers, FakeMediaStrings)
        val restore = async { repository.restore() }
        loaded.await()

        val logout = async { repository.logout() }
        runCurrent()
        releaseLoad.complete(Unit)

        assertEquals(null, restore.await())
        logout.await()
        assertEquals(null, store.saved)
        assertEquals("", holder.token)
    }

    @Test
    fun cancellationAfterSavingStillKeepsMemoryAndDiskSessionTogether() = runTest(dispatcher) {
        val saveCommitted = CompletableDeferred<Unit>()
        val releaseSave = CompletableDeferred<Unit>()
        val store = FakeSessionStore().apply {
            afterSave = {
                saveCommitted.complete(Unit)
                releaseSave.await()
            }
        }
        val holder = SessionHolder()
        val repository = DefaultAuthRepository(FixedProvider(FakeEmbyApi()), store, holder, dispatchers, FakeMediaStrings)
        val login = async { repository.login("https://tv.local", "kid", "pw", remember = true) }
        saveCommitted.await()

        login.cancel()
        releaseSave.complete(Unit)
        login.join()

        assertEquals("token-1", store.saved?.token)
        assertEquals(store.saved?.token, holder.token)
    }

    @Test
    fun cancellationAfterClearingStillRemovesMemorySession() = runTest(dispatcher) {
        val cleared = CompletableDeferred<Unit>()
        val releaseClear = CompletableDeferred<Unit>()
        val oldSession = Session("https://tv.local", "old-token", "uid", "kid", "TV", "device-1")
        val store = FakeSessionStore().apply {
            saved = oldSession
            afterClear = {
                cleared.complete(Unit)
                releaseClear.await()
            }
        }
        val holder = SessionHolder().apply { update(oldSession) }
        val repository = DefaultAuthRepository(FixedProvider(FakeEmbyApi()), store, holder, dispatchers, FakeMediaStrings)
        val logout = async { repository.logout() }
        cleared.await()

        logout.cancel()
        releaseClear.complete(Unit)
        logout.join()

        assertEquals(null, store.saved)
        assertEquals("", holder.token)
    }
}

/** 固定返回同一个假 API，并把当前探测地址写回，便于模拟"某协议不可达"。 */
private class FixedProvider(private val api: FakeEmbyApi) : EmbyApiProvider {
    override fun api(baseUrl: String): EmbyApi {
        api.currentBaseUrl = baseUrl
        return api
    }
}

/**
 * 假 Emby API。
 *
 * @param failingBaseUrls 需要模拟连接失败的地址前缀（用于验证 HTTP → HTTPS 回退）。
 * @param unauthorized 是否模拟密码错误。
 */
private class FakeEmbyApi(
    private val failingBaseUrls: Set<String> = emptySet(),
    private val unauthorized: Boolean = false,
    private val beforeAuthenticate: suspend (AuthRequestDto) -> Unit = {},
    private val beforePublicInfo: suspend () -> Unit = {},
    private val returnedName: (AuthRequestDto) -> String? = { it.Username },
) : EmbyApiStub() {

    /** 当前被探测的地址，由 [FixedProvider] 写入。 */
    var currentBaseUrl: String = ""

    override suspend fun publicInfo(): PublicInfoDto {
        beforePublicInfo()
        if (failingBaseUrls.any { currentBaseUrl.startsWith(it) }) throw IOException("connect failed")
        return PublicInfoDto(ServerName = "我的影院", Version = "4.9.0")
    }

    override suspend fun authenticate(body: AuthRequestDto): AuthResultDto {
        beforeAuthenticate(body)
        if (unauthorized) {
            throw HttpException(
                Response.error<Any>(401, "{}".toResponseBody("application/json".toMediaType())),
            )
        }
        return AuthResultDto(AccessToken = "token-1", User = UserDto(Id = "uid-1", Name = returnedName(body)))
    }

    override suspend fun persons(
        userId: String?,
        searchTerm: String?,
        limit: Int,
        fields: String,
    ): QueryResultDto<PersonDto> = QueryResultDto()

    override suspend fun views(uid: String, fields: String): QueryResultDto<ItemDto> =
        QueryResultDto()

    override suspend fun items(
        uid: String,
        parentId: String?,
        ids: String?,
        personIds: String?,
        recursive: Boolean,
        includeItemTypes: String?,
        searchTerm: String?,
        sortBy: String,
        sortOrder: String,
        startIndex: Int,
        limit: Int,
        maxOfficialRating: String?,
        genres: String?,
        filters: String?,
        minPremiereDate: String?,
        minDateCreated: String?,
        fields: String,
    ): QueryResultDto<ItemDto> = QueryResultDto()

    override suspend fun markPlayed(uid: String, itemId: String): UserDataDto = UserDataDto()

    override suspend fun markUnplayed(uid: String, itemId: String): UserDataDto = UserDataDto()

    override suspend fun resume(uid: String, limit: Int, parentId: String?, mediaTypes: String, fields: String) =
        QueryResultDto<ItemDto>()

    override suspend fun nextUp(uid: String, limit: Int, fields: String, seriesId: String?) = QueryResultDto<ItemDto>()

    override suspend fun latest(uid: String, parentId: String, limit: Int, fields: String) =
        emptyList<ItemDto>()
}

/** 内存会话存储。 */
private class FakeSessionStore : SessionStore {

    var saved: Session? = null
    var rememberedPassword: String? = null
    var afterLoad: suspend () -> Unit = {}
    var afterSave: suspend () -> Unit = {}
    var afterClear: suspend () -> Unit = {}

    override val session: Flow<Session?> = flowOf(saved)

    override suspend fun load(): Session? {
        val snapshot = saved
        afterLoad()
        return snapshot
    }

    override suspend fun save(
        server: String,
        token: String,
        userId: String,
        userName: String,
        serverName: String,
        rememberedPassword: String?,
    ) {
        saved = Session(server, token, userId, userName, serverName, "device-1")
        this.rememberedPassword = rememberedPassword
        afterSave()
    }

    override suspend fun saveSession(value: Session, rememberedPassword: String?) {
        saved = value
        this.rememberedPassword = rememberedPassword
        afterSave()
    }

    var identityServer: String = ""
    var identityUsername: String = ""

    override suspend fun saveIdentity(server: String, username: String) {
        identityServer = server
        identityUsername = username
        saved = null
        rememberedPassword = null
    }

    override suspend fun clear() {
        saved = null
        afterClear()
    }

    override suspend fun setRememberCredentials(remember: Boolean) {
        if (!remember) {
            saved = null
            rememberedPassword = null
        }
    }

    override suspend fun lastServer(): String = saved?.server ?: identityServer

    override suspend fun lastUsername(): String = saved?.userName ?: identityUsername

    override suspend fun deviceId(): String = "device-1"
}
