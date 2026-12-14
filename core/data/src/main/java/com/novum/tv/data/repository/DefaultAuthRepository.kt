package com.novum.tv.data.repository

import com.novum.tv.core.dispatcher.DispatcherProvider
import com.novum.tv.core.error.NovumError
import com.novum.tv.core.network.ServerAddress
import com.novum.tv.core.network.toNovumError
import com.novum.tv.core.result.NovumResult
import com.novum.tv.core.result.failureOf
import com.novum.tv.core.result.runCatchingSuspend
import com.novum.tv.core.result.successOf
import com.novum.tv.data.remote.emby.AuthRequestDto
import com.novum.tv.data.remote.emby.UserDto
import com.novum.tv.data.remote.emby.EmbyApiProvider
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.remote.emby.SessionSnapshot
import com.novum.tv.data.session.Session
import com.novum.tv.data.text.MediaStrings
import com.novum.tv.data.session.SessionStore
import com.novum.tv.data.session.ServiceKind
import com.novum.tv.data.remote.uhd.UhdNowClient
import com.novum.tv.data.remote.uhd.UhdHttpException
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 登录仓储默认实现。
 *
 * 登录流程：
 * 1. 规范化地址，得到 HTTP / HTTPS 候选；
 * 2. 依次探测 `System/Info/Public`，第一个可达的地址作为正式服务器；
 * 3. 用 `Users/AuthenticateByName` 换取 Token；
 * 4. 持久化会话并更新内存中的请求头字段。
 *
 * @param clients 按地址提供 API 的抽象（生产环境为 Retrofit 工厂）。
 * @param sessionStore 会话持久化。
 * @param sessionHolder 内存会话（供拦截器读取）。
 * @param dispatchers 调度器，网络调用统一切到 IO。
 */
class DefaultAuthRepository @Inject constructor(
    private val clients: EmbyApiProvider,
    private val sessionStore: SessionStore,
    private val sessionHolder: SessionHolder,
    private val dispatchers: DispatcherProvider,
    private val strings: MediaStrings,
    private val uhdClient: UhdNowClient? = null,
) : AuthRepository {

    // Network calls may finish out of order. Only the latest login intent can publish a session;
    // persistence and the in-memory header snapshot must then advance as one short commit.
    private data class SessionIntent(
        val revision: Long = 0,
        val rememberRevision: Long = 0,
        val remember: Boolean = false,
        val login: LoginIntent? = null,
        val claimed: Boolean = false,
    )

    private val sessionIntent = AtomicReference(SessionIntent())
    private val sessionCommit = Mutex()
    // The ownership check and header publication are indivisible with a UI invalidation.
    private val publicationLock = Any()
    @Volatile private var committedRevision = 0L // Mutations are protected by sessionCommit.

    override fun beginLoginIntent(): LoginIntent = synchronized(publicationLock) {
        LoginIntent().also { login ->
            sessionIntent.updateAndGet { it.copy(revision = it.revision + 1, login = login, claimed = false) }
        }
    }

    private fun claimLogin(intent: LoginIntent, remember: Boolean): Long? = synchronized(publicationLock) {
        val current = sessionIntent.get()
        if (current.login !== intent || current.claimed) return@synchronized null
        sessionIntent.updateAndGet {
            it.copy(rememberRevision = it.rememberRevision + 1, remember = remember, claimed = true)
        }.revision
    }

    override suspend fun invalidateLoginIntent(intent: LoginIntent) {
        val revoked = synchronized(publicationLock) {
            val current = sessionIntent.get()
            if (current.login !== intent) return@synchronized null
            sessionIntent.updateAndGet { it.copy(revision = it.revision + 1, login = null, claimed = false) }
            if (committedRevision == current.revision) sessionHolder.update(null)
            current.revision
        } ?: return
        withContext(NonCancellable + dispatchers.io) {
            sessionCommit.withLock {
                if (committedRevision == revoked) {
                    discardCommittedSecrets()
                }
            }
        }
    }

    /** Called with sessionCommit held, so it cannot erase a newer account's successful commit. */
    private suspend fun discardCommittedSecrets() {
        // clear() deliberately retains remembered passwords; an abandoned attempt must not.
        sessionStore.setRememberCredentials(false)
        sessionStore.clear()
        sessionStore.setRememberCredentials(sessionIntent.get().remember)
        synchronized(publicationLock) { sessionHolder.update(null) }
        committedRevision = 0
    }

    override suspend fun lastServiceKind(): ServiceKind = sessionStore.lastServiceKind()

    override suspend fun loginUhd(
        rawServer: String, username: String, password: String, code: String?, remember: Boolean,
    ): NovumResult<Session> = loginUhdForIntent(beginLoginIntent(), rawServer, username, password, code, remember)

    override suspend fun loginUhdForIntent(
        intent: LoginIntent, rawServer: String, username: String, password: String, code: String?, remember: Boolean,
    ): NovumResult<Session> {
        val revision = claimLogin(intent, remember) ?: return failureOf(NovumError.Unknown())
        val server = rawServer.toHttpUrlOrNull()?.takeIf {
            it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null
        } ?: return failureOf(NovumError.Server(400, strings.uhdInvalidServer()))
        if (code != null && !code.matches(Regex("[0-9]{8}"))) {
            return failureOf(NovumError.Server(400, strings.uhdInvalidLoginCode()))
        }
        val client = uhdClient ?: return failureOf(NovumError.Unknown())
        return withContext(dispatchers.io) {
            if (sessionIntent.get().revision != revision) return@withContext failureOf(NovumError.Unknown())
            sessionHolder.allowLoginCleartextOrigin(server.toString())
            try {
                // A consumed code must not be retried against alternate hosts or protocols.
                val auth = if (code == null) client.login(server.toString(), username, password)
                    else client.loginWithCode(server.toString(), code)
                currentCoroutineContext().ensureActive()
                if (sessionIntent.get().revision != revision) return@withContext failureOf(NovumError.Unknown())
                val identity = client.identity(server.toString(), auth.token)
                val userId = runCatchingSuspend { client.subscription(identity)["user_id"]?.jsonPrimitive?.contentOrNull }
                    .getOrNull().orEmpty()
                val value = Session(
                    server = server.toString().trimEnd('/'), token = auth.token,
                    userId = userId, userName = if (code == null) username else "", serverName = "UHDNow",
                    deviceId = sessionStore.deviceId(), serviceKind = ServiceKind.UhdNow,
                    expiresAt = auth.expiresAt,
                )
                val committed = sessionCommit.withLock {
                    currentCoroutineContext().ensureActive()
                    val intent = sessionIntent.get()
                    if (intent.revision != revision) return@withLock false
                    withContext(NonCancellable) {
                        if (intent.remember) sessionStore.saveSession(value, if (code == null) password else null)
                        else sessionStore.saveIdentity(value.server, value.userName, ServiceKind.UhdNow)
                        val published = synchronized(publicationLock) {
                            if (sessionIntent.get().revision != revision) false
                            else {
                                sessionHolder.update(value)
                                committedRevision = revision
                                true
                            }
                        }
                        if (!published) discardCommittedSecrets()
                        published
                    }
                }
                if (committed) successOf(value) else failureOf(NovumError.Unknown())
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: UhdHttpException) {
                val message = strings.uhdLoginError(error.status, useCode = code != null)
                failureOf(NovumError.Server(error.status, message))
            } catch (error: Exception) { failureOf(error.toNovumError()) }
            finally { sessionHolder.clearLoginCleartextOrigin(server.toString()) }
        }
    }

    override suspend fun login(
        rawServer: String,
        username: String,
        password: String,
        remember: Boolean,
    ): NovumResult<Session> = loginForIntent(beginLoginIntent(), rawServer, username, password, remember)

    override suspend fun loginForIntent(
        intent: LoginIntent,
        rawServer: String,
        username: String,
        password: String,
        remember: Boolean,
    ): NovumResult<Session> = loginProviderForIntent(intent, rawServer, username, password, ServiceKind.Emby, remember)

    override suspend fun loginProviderForIntent(
        intent: LoginIntent, rawServer: String, username: String, password: String,
        serviceKind: ServiceKind, remember: Boolean,
    ): NovumResult<Session> {
        require(serviceKind == ServiceKind.Emby || serviceKind == ServiceKind.Jellyfin)
        val revision = claimLogin(intent, remember) ?: return failureOf(NovumError.Unknown())
        return withContext(dispatchers.io) {
            if (sessionIntent.get().revision != revision) return@withContext failureOf(NovumError.Unknown())
            val candidates = ServerAddress.candidates(rawServer)
            if (candidates.isEmpty()) {
                return@withContext failureOf(NovumError.Unknown())
            }

            var lastError: NovumError = NovumError.Unknown()
            // 多候选地址时，网络错误常常只是「另一个候选不可达」，而鉴权错误才是用户真正要修的。
            // 不能让最后一条候选的网络错误覆盖前面更准确的 401。
            var sawUnauthorized = false
            for (baseUrl in candidates) {
                currentCoroutineContext().ensureActive()
                if (sessionIntent.get().revision != revision) return@withContext failureOf(NovumError.Unknown())
                sessionHolder.allowLoginCleartextOrigin(baseUrl)
                try {
                    // Authentication creates the server's device session. Bind the stable ID
                    // before that call, without borrowing any previously logged-in token.
                    val deviceId = sessionStore.deviceId()
                    val api = clients.api(baseUrl, SessionSnapshot(deviceId = deviceId, server = baseUrl, serviceKind = serviceKind))
                    val info = api.publicInfo()
                    currentCoroutineContext().ensureActive()
                    if (sessionIntent.get().revision != revision) return@withContext failureOf(NovumError.Unknown())
                    val auth = api.authenticate(AuthRequestDto(Username = username, Pw = password))
                    val token = auth.AccessToken
                    val user = auth.User ?: UserDto()
                    val userId = user.Id
                    if (token.isNullOrBlank() || userId.isNullOrBlank()) {
                        lastError = NovumError.Unauthorized()
                        sawUnauthorized = true
                        continue
                    }

                    val serverName = info.ServerName.orEmpty()
                    // Some servers leave Name blank or repeat Id. Keep the sign-in name for display and prefill.
                    val userName = user.Name?.takeUnless { it.isBlank() || it.trim().equals(userId, ignoreCase = true) }
                        ?: username
                    val session = Session(
                        server = baseUrl,
                        token = token,
                        userId = userId,
                        userName = userName,
                        serverName = serverName,
                        deviceId = deviceId,
                        serviceKind = serviceKind,
                    )
                    val committed = sessionCommit.withLock {
                        currentCoroutineContext().ensureActive()
                        val currentIntent = sessionIntent.get()
                        if (revision != currentIntent.revision) return@withLock false
                        // DataStore may commit just before cancellation is delivered. Finish the
                        // matching holder update so a cancelled caller cannot leave disk/memory split.
                        withContext(NonCancellable) {
                            if (currentIntent.remember) {
                                sessionStore.saveSession(session, password)
                            } else {
                                // 不记住登录：只存服务器+用户名供预填，绝不落盘 token/身份
                                sessionStore.saveIdentity(server = baseUrl, username = userName, serviceKind = serviceKind)
                            }
                            val published = synchronized(publicationLock) {
                                if (sessionIntent.get().revision != revision) false
                                else {
                                    sessionHolder.update(session)
                                    committedRevision = revision
                                    true
                                }
                            }
                            if (!published) discardCommittedSecrets()
                            published
                        }
                    }
                    if (!committed) return@withContext failureOf(NovumError.Unknown())
                    return@withContext successOf(session)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (throwable: Throwable) {
                    val error = throwable.toNovumError()
                    if (error is NovumError.Unauthorized) sawUnauthorized = true
                    lastError = error
                } finally {
                    sessionHolder.clearLoginCleartextOrigin(baseUrl)
                }
            }
            failureOf(if (sawUnauthorized) NovumError.Unauthorized() else lastError)
        }
    }

    override suspend fun restore(): Session? {
        val revision = sessionIntent.get().revision
        return withContext(dispatchers.io) {
            sessionCommit.withLock {
                val session = sessionStore.load()
                synchronized(publicationLock) {
                    if (revision != sessionIntent.get().revision) null
                    else {
                        sessionHolder.update(session)
                        session
                    }
                }
            }
        }
    }

    override suspend fun lastServer(): String = withContext(dispatchers.io) {
        runCatchingSuspend { sessionStore.lastServer() }.getOrDefault("")
    }

    override suspend fun lastUsername(): String = withContext(dispatchers.io) {
        runCatchingSuspend { sessionStore.lastUsername() }.getOrDefault("")
    }

    override suspend fun lastPassword(): String? = withContext(dispatchers.io) {
        runCatchingSuspend { sessionStore.rememberedPassword() }.getOrNull()
    }

    override suspend fun shouldRememberCredentials(): Boolean = withContext(dispatchers.io) {
        runCatchingSuspend { sessionStore.shouldRememberCredentials() }.getOrDefault(true)
    }

    override suspend fun setRememberCredentials(remember: Boolean) {
        val choice = sessionIntent.updateAndGet {
            it.copy(rememberRevision = it.rememberRevision + 1, remember = remember)
        }
        // A successful login can navigate away and cancel the form while this choice waits
        // behind its disk commit. An explicit opt-out must still remove the saved secrets.
        withContext(NonCancellable + dispatchers.io) {
            sessionCommit.withLock {
                if (choice.rememberRevision != sessionIntent.get().rememberRevision) return@withLock
                sessionStore.setRememberCredentials(remember)
            }
        }
    }

    override suspend fun logout() {
        val revision = synchronized(publicationLock) {
            sessionIntent.updateAndGet {
                it.copy(revision = it.revision + 1, login = null, claimed = false)
            }.revision
        }
        withContext(dispatchers.io) {
            sessionCommit.withLock {
                // A newer login may already have committed before this IO task was scheduled.
                if (committedRevision > revision) return@withLock
                currentCoroutineContext().ensureActive()
                withContext(NonCancellable) {
                    sessionStore.clear()
                    sessionHolder.update(null)
                    committedRevision = revision
                }
            }
        }
    }
}
