package com.novum.tv.ui.screen.login

import android.annotation.SuppressLint
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.novum.tv.core.error.NovumError
import com.novum.tv.core.result.NovumResult
import com.novum.tv.core.result.runCatchingSuspend
import com.novum.tv.data.repository.AuthRepository
import com.novum.tv.data.repository.LoginIntent
import com.novum.tv.data.session.LoginMethod
import com.novum.tv.data.session.ServerProfile
import com.novum.tv.data.session.ServerProfileStore
import com.novum.tv.data.session.ServiceKind
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 登录页状态。
 *
 * @param serverInput 服务器协议、地址与端口输入。
 * @param username 用户名输入。
 * @param password 密码输入。
 * @param loading 是否正在登录。
 * @param networkError 服务端/网络错误，来自仓储层的领域错误。
 * @param missingField 本地校验失败的字段。
 * @param success 是否登录成功（用于触发导航）。
 */
data class LoginUiState(
    val step: LoginStep = LoginStep.ChooseProvider,
    val loginMethod: LoginMethod = LoginMethod.Password,
    val configuredServer: String? = null,
    val serverDraft: String = "",
    val editingServer: Boolean = false,
    val reauthentication: Boolean = false,
    val serviceKind: ServiceKind = ServiceKind.Emby,
    val uhdUseCode: Boolean = true,
    val loginCode: String = "",
    val serverInput: LoginServerInput = LoginServerInput(),
    val username: String = "",
    val password: String = "",
    /** 是否记住凭证（安全保存 token 与密码）；未保存选择时默认开启。 */
    val remember: Boolean = true,
    val loading: Boolean = false,
    val networkError: NovumError? = null,
    val missingField: LoginField? = null,
    val success: Boolean = false,
    val webBase: String = "",
    val browserWaiting: Boolean = false,
    val browserUnavailable: Boolean = false,
    val prefillComplete: Boolean = false,
) {
    val server: String get() = configuredServer ?: serverInput.withAddress(serverInput.address).url

    /** 本地必填校验字段。 */
    enum class LoginField { Server, Port, Username, Password, Code, WebAddress }
}

/**
 * 登录页 ViewModel。
 *
 * 职责：表单状态持有、必填校验、调用 [AuthRepository] 并把结果映射为 UI 状态。
 * 三段服务器输入在本地组合和校验；实际连接与错误分类在仓储层完成。
 *
 * @param authRepository 登录仓储。
 */
@HiltViewModel
class LoginViewModel @Inject constructor(
    private val authRepository: AuthRepository,
    private val browserAuthorization: UhdBrowserAuthorization? = null,
    private val profiles: ServerProfileStore? = null,
    @SuppressLint("VisibleForTests")
    private val savedStateHandle: SavedStateHandle = SavedStateHandle(),
) : ViewModel() {

    private val _state = MutableStateFlow(LoginUiState(
        serviceKind = savedStateHandle.get<String>("login.provider")?.let { value -> ServiceKind.entries.find { it.name == value } } ?: ServiceKind.Emby,
        step = savedStateHandle.get<String>("login.step")?.let { value -> LoginStep.entries.find { it.name == value } } ?: LoginStep.ChooseProvider,
        loginMethod = savedStateHandle.get<String>("login.method")?.let { value -> LoginMethod.entries.find { it.name == value } } ?: LoginMethod.Password,
        editingServer = savedStateHandle["login.editing"] ?: false,
    ))
    val state: StateFlow<LoginUiState> = _state.asStateFlow()

    private val profileCache = mutableMapOf<ServiceKind, ServerProfile>()
    private var flowRevision = 0L
    private var flowTouched = savedStateHandle.contains("login.step")
    private var requestJob: Job? = null
    private var loginIntent: LoginIntent? = null

    private fun rememberRoute() {
        val current = _state.value
        savedStateHandle["login.provider"] = current.serviceKind.name
        savedStateHandle["login.step"] = current.step.name
        savedStateHandle["login.method"] = current.loginMethod.name
        savedStateHandle["login.editing"] = current.editingServer
    }

    /** Invalidates request ownership before cancelling work, including an in-progress disk commit. */
    private fun abandonRequest() {
        flowRevision++
        loginIntent?.let { intent ->
            viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) { authRepository.invalidateLoginIntent(intent) }
        }
        loginIntent = null
        requestJob?.cancel()
        requestJob = null
        cancelBrowserLogin()
        _state.update { it.copy(loading = false, success = false, networkError = null, missingField = null) }
    }

    fun selectProvider(kind: ServiceKind) {
        if (!_state.value.prefillComplete) return
        abandonRequest()
        flowTouched = true
        serviceEdited = true
        serverEdited = true
        usernameEdited = true
        passwordEdited = true
        prefilledPasswordIdentity = null
        val profile = profileCache[kind]
        val method = profile?.lastLoginMethod?.takeIf { it in loginProviders.first { p -> p.kind == kind }.methods }
            ?: if (kind == ServiceKind.UhdNow) LoginMethod.Code else LoginMethod.Password
        val credentials = rememberedCredentials?.takeIf {
            it.identity.serviceKind == kind && profile?.apiBaseUrl?.let(::canonicalCredentialServer) == it.identity.server
        }
        val password = credentials?.password.orEmpty().takeIf { _state.value.remember && method == LoginMethod.Password }.orEmpty()
        prefilledPasswordIdentity = credentials?.identity?.takeIf { password.isNotEmpty() }
        _state.update { it.copy(
            serviceKind = kind, loginMethod = method, uhdUseCode = method == LoginMethod.Code,
            configuredServer = profile?.apiBaseUrl, serverDraft = profile?.apiBaseUrl.orEmpty(),
            webBase = if (kind == ServiceKind.UhdNow) profile?.webBaseUrl ?: it.webBase else it.webBase,
            serverInput = LoginServerInput().withAddress(profile?.apiBaseUrl.orEmpty()),
            username = credentials?.identity?.username.orEmpty(), password = password, loginCode = "", editingServer = false,
            step = if (kind == ServiceKind.UhdNow) LoginStep.ChooseMethod
                else if (profile == null) LoginStep.ConfigureServer else LoginStep.Authenticate,
        ) }
        rememberRoute()
    }

    fun selectMethod(method: LoginMethod) {
        val current = _state.value
        if (method !in loginProviders.first { it.kind == current.serviceKind }.methods) return
        abandonRequest()
        val credentials = rememberedCredentials?.takeIf {
            it.identity.serviceKind == current.serviceKind && it.identity.username == current.username &&
                it.identity.server == current.configuredServer?.let(::canonicalCredentialServer)
        }
        val password = credentials?.password.orEmpty().takeIf { current.remember && method == LoginMethod.Password }.orEmpty()
        prefilledPasswordIdentity = credentials?.identity?.takeIf { password.isNotEmpty() }
        _state.update { it.copy(loginMethod = method, uhdUseCode = method == LoginMethod.Code,
            loginCode = "", password = password, editingServer = false,
            step = if (it.configuredServer.isNullOrBlank()) LoginStep.ConfigureServer else LoginStep.Authenticate) }
        rememberRoute()
    }

    fun editServer() {
        savedStateHandle["login.editOrigin"] = _state.value.step.name
        abandonRequest()
        _state.update { it.copy(step = LoginStep.ConfigureServer, editingServer = true,
            serverInput = LoginServerInput().withAddress(it.configuredServer.orEmpty()),
            serverDraft = it.configuredServer.orEmpty()) }
        rememberRoute()
    }

    /** Compatibility entry point for full-address callers; the native page edits the split fields. */
    fun onServerDraftChange(value: String) {
        updateServerInput { LoginServerInput().withAddress(value) }
    }

    fun saveServer() {
        if (_state.value.loading) return
        commitServerInput()
        val current = _state.value
        val inputError = serverInputError(current.serverInput)
        if (inputError != null) {
            _state.update { it.copy(missingField = inputError) }
            return
        }
        val normalized = normalizeLoginServer(current.serverInput.url, current.serviceKind)
        if (normalized == null) {
            _state.update { it.copy(missingField = LoginUiState.LoginField.Server) }
            return
        }
        val revision = flowRevision
        _state.update { it.copy(loading = true) }
        requestJob = viewModelScope.launch {
            // A DataStore edit may have committed before the UI cancellation arrives. Keep the
            // returned profile/cache update in the non-cancellable section so a later provider
            // selection observes the committed address instead of the stale in-memory copy.
            val result = withContext(NonCancellable) {
                runCatchingSuspend {
                    profiles?.save(current.serviceKind, normalized)
                        ?: ServerProfile(current.serviceKind.name, current.serviceKind, normalized)
                }.also { saved -> saved.getOrNull()?.let { profileCache[current.serviceKind] = it } }
            }
            if (revision != flowRevision) return@launch
            result.fold(onSuccess = { profile ->
                val changed = canonicalCredentialServer(current.configuredServer.orEmpty()) != canonicalCredentialServer(profile.apiBaseUrl)
                if (changed) prefilledPasswordIdentity = null
                if (changed) rememberedCredentials = rememberedCredentials?.takeUnless {
                    it.identity.serviceKind == current.serviceKind
                }
                _state.update { it.copy(configuredServer = profile.apiBaseUrl,
                    serverInput = LoginServerInput().withAddress(profile.apiBaseUrl), serverDraft = profile.apiBaseUrl,
                    password = if (changed) "" else it.password, username = if (changed) "" else it.username,
                    loginCode = if (changed) "" else it.loginCode, loading = false,
                    webBase = if (current.serviceKind == ServiceKind.UhdNow) profile.webBaseUrl.orEmpty() else it.webBase,
                    step = if (current.editingServer && savedStateHandle.get<String>("login.editOrigin") == LoginStep.ChooseMethod.name)
                        LoginStep.ChooseMethod else LoginStep.Authenticate,
                    editingServer = false, missingField = null) }
                rememberRoute()
            }, onFailure = { error -> _state.update { it.copy(loading = false, networkError = NovumError.Unknown(error)) } })
        }
    }

    fun back() {
        val current = _state.value
        abandonRequest()
        val next = when (current.step) {
            LoginStep.ChooseProvider -> LoginStep.ChooseProvider
            LoginStep.ChooseMethod -> LoginStep.ChooseProvider
            LoginStep.ConfigureServer -> if (current.editingServer)
                savedStateHandle.get<String>("login.editOrigin")?.let { value -> LoginStep.entries.find { it.name == value } }
                    ?.takeIf { it == LoginStep.Authenticate || it == LoginStep.ChooseMethod } ?: LoginStep.Authenticate
                else if (current.serviceKind == ServiceKind.UhdNow) LoginStep.ChooseMethod else LoginStep.ChooseProvider
            LoginStep.Authenticate -> if (current.serviceKind == ServiceKind.UhdNow) LoginStep.ChooseMethod else LoginStep.ChooseProvider
        }
        val cancelledEdit = current.step == LoginStep.ConfigureServer && current.editingServer
        if (!cancelledEdit) prefilledPasswordIdentity = null
        _state.update { it.copy(step = next, serverDraft = it.configuredServer.orEmpty(),
            serverInput = LoginServerInput().withAddress(it.configuredServer.orEmpty()), editingServer = false,
            password = if (cancelledEdit) it.password else "", loginCode = if (cancelledEdit) it.loginCode else "") }
        rememberRoute()
    }

    fun enterReauthentication() {
        if (!_state.value.prefillComplete) {
            savedStateHandle["login.reauthenticate"] = true
            return
        }
        selectProvider(_state.value.serviceKind)
        _state.update { it.copy(reauthentication = true) }
    }

    /** Stop abandoned work when the login destination leaves composition. */
    fun leave() { if (!_state.value.success) abandonRequest() }

    private var serverEdited = false
    private var usernameEdited = false
    private var passwordEdited = false
    private var rememberEdited = false
    private var serviceEdited = false

    // Saved credentials must stay with their original server and account until explicitly edited.
    private data class CredentialIdentity(val serviceKind: ServiceKind, val server: String, val username: String)
    private data class RememberedCredentials(val identity: CredentialIdentity, val password: String)
    private var prefilledPasswordIdentity: CredentialIdentity? = null
    private var rememberedCredentials: RememberedCredentials? = null

    private fun canonicalCredentialServer(server: String): String? = server.toHttpUrlOrNull()?.toString()?.trimEnd('/')

    init {
        browserAuthorization?.let { authorization ->
            _state.update { it.copy(webBase = authorization.rememberedWebBase, browserWaiting = authorization.waiting) }
            viewModelScope.launch {
                authorization.result.collect { result ->
                    if (result == null) return@collect
                    when (val received = authorization.takeResult()) {
                        is UhdBrowserAuthorization.Result.Code -> {
                            // A cold callback may arrive before the saved Emby form finishes loading.
                            // Bind the form to this authorization's identity before any suspension.
                            abandonRequest()
                            flowTouched = true
                            serviceEdited = true
                            serverEdited = true
                            usernameEdited = true
                            passwordEdited = true
                            rememberEdited = true
                            prefilledPasswordIdentity = null
                            _state.update { it.copy(
                                serviceKind = ServiceKind.UhdNow,
                                step = LoginStep.Authenticate,
                                loginMethod = LoginMethod.Code,
                                configuredServer = received.apiBase,
                                serverDraft = received.apiBase,
                                editingServer = false,
                                serverInput = LoginServerInput().withAddress(received.apiBase),
                                remember = received.remember,
                                username = "", password = "", loginCode = "", uhdUseCode = true,
                                loading = true, browserWaiting = false, missingField = null, networkError = null,
                            ) }
                            rememberRoute()
                            val revision = flowRevision
                            val intent = authRepository.beginLoginIntent()
                            loginIntent = intent
                            // Legacy callbacks retain the same request ownership as the native flow.
                            // Keep the collector free so returning/switching can cancel this exchange.
                            requestJob = viewModelScope.launch callbackExchange@{
                                val exchanged = authRepository.loginUhdForIntent(
                                    intent, received.apiBase, "", "", received.code, received.remember,
                                )
                                if (revision != flowRevision) return@callbackExchange
                                when (exchanged) {
                                    is NovumResult.Success -> {
                                        runCatchingSuspend {
                                            profiles?.markLoginSuccess(ServiceKind.UhdNow, LoginMethod.Code, received.apiBase)
                                        }
                                        if (revision != flowRevision) return@callbackExchange
                                        _state.update { it.copy(loading = false, success = true, loginCode = "", password = "") }
                                    }
                                    is NovumResult.Failure -> _state.update { it.copy(loading = false, networkError = exchanged.error) }
                                }
                            }
                        }
                        UhdBrowserAuthorization.Result.Cancelled -> _state.update { it.copy(browserWaiting = false) }
                        null -> Unit
                    }
                }
            }
        }
        // 预填上次登录的服务器地址：电视上用遥控器重输域名成本很高
        viewModelScope.launch {
            val lastService = runCatchingSuspend { authRepository.lastServiceKind() }.getOrDefault(ServiceKind.Emby)
            val lastServer = runCatchingSuspend { authRepository.lastServer() }.getOrDefault("")
            val lastUser = runCatchingSuspend { authRepository.lastUsername() }.getOrDefault("")
            val lastPassword = runCatchingSuspend { authRepository.lastPassword() }.getOrNull()
            val rememberCredentials = runCatchingSuspend {
                authRepository.shouldRememberCredentials()
            }.getOrDefault(true)
            for (kind in ServiceKind.entries) {
                runCatchingSuspend { profiles?.read(kind) }.getOrNull()?.let { profileCache[kind] = it }
            }
            if (profiles == null && lastServer.isNotBlank()) {
                profileCache[lastService] = ServerProfile(lastService.name, lastService, lastServer)
            }
            val webBase = profileCache[ServiceKind.UhdNow]?.webBaseUrl
                ?: browserAuthorization?.rememberedWebBase.orEmpty().ifBlank { null }
            val preferred = runCatchingSuspend { profiles?.lastProvider() }.getOrNull() ?: lastService
            val savedServerInput = LoginServerInput().withAddress(lastServer)
            val savedCredentialServer = canonicalCredentialServer(lastServer)
            rememberedCredentials = savedCredentialServer?.let {
                RememberedCredentials(CredentialIdentity(lastService, it, lastUser), if (rememberCredentials) lastPassword.orEmpty() else "")
            }
            var prefilledPassword = false
            _state.update { current ->
                // Prefill only untouched fields. An explicitly cleared field is still edited;
                // credentials saved for the old identity must not follow a newly entered server.
                val remember = if (rememberEdited) current.remember else rememberCredentials
                val kind = if (serviceEdited || flowTouched) current.serviceKind else preferred
                val profile = profileCache[kind]
                val legacyForm = profiles == null && !flowTouched
                val sameIdentity = kind == lastService && (legacyForm ||
                    (savedCredentialServer != null && savedCredentialServer == profile?.apiBaseUrl?.let(::canonicalCredentialServer)))
                val configuredServer = if (serverEdited) current.configuredServer else if (legacyForm) null else profile?.apiBaseUrl
                val method = if (flowTouched) current.loginMethod else profile?.lastLoginMethod
                    ?.takeIf { it in loginProviders.first { provider -> provider.kind == kind }.methods }
                    ?: if (kind == ServiceKind.UhdNow) LoginMethod.Code else LoginMethod.Password
                prefilledPassword = !serverEdited && !usernameEdited && !passwordEdited && sameIdentity && remember && !lastPassword.isNullOrEmpty()
                current.copy(
                    serviceKind = kind,
                    configuredServer = configuredServer,
                    serverDraft = if (serverEdited) current.serverDraft else configuredServer.orEmpty(),
                    serverInput = if (serverEdited) current.serverInput else if (legacyForm) savedServerInput
                        else LoginServerInput().withAddress(configuredServer.orEmpty()),
                    username = if (serverEdited || usernameEdited) current.username else if (sameIdentity) lastUser else "",
                    password = if (serverEdited || usernameEdited || passwordEdited) current.password
                        else if (prefilledPassword) lastPassword.orEmpty() else "",
                    loginMethod = method,
                    uhdUseCode = if (legacyForm) current.uhdUseCode else method == LoginMethod.Code,
                    step = if (!legacyForm && current.step == LoginStep.Authenticate && configuredServer == null)
                        LoginStep.ConfigureServer else current.step,
                    remember = remember,
                    webBase = webBase ?: current.webBase,
                    prefillComplete = true,
                )
            }
            if (savedStateHandle.get<Boolean>("login.reauthenticate") == true) {
                savedStateHandle["login.reauthenticate"] = false
                enterReauthentication()
            }
            if (prefilledPassword && _state.value.password.isNotEmpty()) {
                prefilledPasswordIdentity = CredentialIdentity(_state.value.serviceKind,
                    canonicalCredentialServer(_state.value.server).orEmpty(), _state.value.username)
            }
        }
    }

    fun onServiceKindChange(value: ServiceKind) {
        if (_state.value.loading || _state.value.serviceKind == value) return
        abandonRequest()
        serviceEdited = true
        serverEdited = true
        usernameEdited = true
        passwordEdited = true
        prefilledPasswordIdentity = null
        _state.update { current -> current.copy(
            configuredServer = null, serviceKind = value, username = "", password = "", loginCode = "",
            serverInput = if (value == ServiceKind.UhdNow && current.serverInput.address.isBlank())
                current.serverInput.copy(protocol = "https", port = "443") else current.serverInput,
            missingField = null, networkError = null,
        ) }
    }

    fun onUhdMethodChange(useCode: Boolean) {
        if (_state.value.loading || _state.value.uhdUseCode == useCode) return
        cancelBrowserLogin()
        _state.update { it.copy(uhdUseCode = useCode, loginCode = "", password = "", missingField = null, networkError = null) }
        prefilledPasswordIdentity = null
    }

    fun onLoginCodeChange(value: String) {
        if (_state.value.loading) return
        _state.update { it.copy(loginCode = value, missingField = null, networkError = null) }
    }

    /** 切换「记住登录」。 */
    fun onRememberChange(value: Boolean) {
        if (_state.value.loading) return
        if (_state.value.remember != value) cancelBrowserLogin()
        rememberEdited = true
        _state.update { it.copy(remember = value) }
        if (!value) rememberedCredentials = rememberedCredentials?.copy(password = "")
        if (!value) browserAuthorization?.forgetWebBase()
        // Unchecking is immediate: stored token/password are deleted while form values stay filled.
        viewModelScope.launch { runCatchingSuspend { authRepository.setRememberCredentials(value) } }
    }

    /** 服务器地址变化。 */
    fun onServerChange(value: String) {
        val previous = _state.value.serverInput.address
        val prefix = previous.commonPrefixWith(value).length
        val suffix = previous.drop(prefix).commonSuffixWith(value.drop(prefix)).length
        val insertedLength = value.length - prefix - suffix
        // A paste can be split immediately. Keep individual keystrokes intact until commit,
        // otherwise typing ':' would remove it before the rest of a URL/port can be entered.
        updateServerInput { if (insertedLength > 1) it.withAddress(value) else it.copy(address = value) }
    }

    /** Split a typed URL when leaving the address field or before submitting the form. */
    fun commitServerInput() {
        updateServerInput { it.withAddress(it.address) }
    }

    /** 切换协议时跟随标准端口，手动填写的非标准端口保留。 */
    fun onProtocolChange(value: String) {
        updateServerInput { it.withProtocol(value) }
    }

    /** 端口单独编辑，空值与非法范围在提交时提示。 */
    fun onPortChange(value: String) {
        updateServerInput { it.withAddress(it.address).copy(port = value.trim()) }
    }

    private fun updateServerInput(transform: (LoginServerInput) -> LoginServerInput) {
        if (_state.value.loading) return
        serverEdited = true
        val serverInput = transform(_state.value.serverInput)
        val server = serverInput.url
        if (server != _state.value.server) cancelBrowserLogin()
        // Server configuration is a draft until saved. Cancelling must restore both the
        // original address and its credentials, even after changing protocol or port.
        val editingDraft = _state.value.step == LoginStep.ConfigureServer
        val clearPrefilledPassword = !editingDraft && prefilledPasswordIdentity?.let {
            it.serviceKind != _state.value.serviceKind || it.server != canonicalCredentialServer(server)
        } == true
        if (clearPrefilledPassword) prefilledPasswordIdentity = null
        _state.update {
            it.copy(
                configuredServer = if (editingDraft) it.configuredServer else null,
                serverInput = serverInput, serverDraft = server,
                password = if (clearPrefilledPassword) "" else it.password,
                missingField = null,
                networkError = null,
            )
        }
    }

    private fun serverInputError(input: LoginServerInput): LoginUiState.LoginField? {
        val port = input.port.toIntOrNull()
        return when {
            input.address.isBlank() -> LoginUiState.LoginField.Server
            input.port.isEmpty() || !input.port.all { it in '0'..'9' } ||
                port == null || port !in 1..65535 -> LoginUiState.LoginField.Port
            input.protocol != "https" && input.protocol != "http" -> LoginUiState.LoginField.Server
            input.url.toHttpUrlOrNull()?.let {
                it.username.isEmpty() && it.password.isEmpty()
            } != true -> LoginUiState.LoginField.Server
            else -> null
        }
    }

    /** 用户名变化。 */
    fun onUsernameChange(value: String) {
        if (_state.value.loading) return
        usernameEdited = true
        val clearPrefilledPassword = prefilledPasswordIdentity?.let { it.username != value } == true
        if (clearPrefilledPassword) prefilledPasswordIdentity = null
        _state.update {
            it.copy(
                username = value,
                password = if (clearPrefilledPassword) "" else it.password,
                missingField = null,
                networkError = null,
            )
        }
    }

    /** 密码变化。 */
    fun onPasswordChange(value: String) {
        if (_state.value.loading) return
        passwordEdited = true
        // Once edited explicitly, the password belongs to the user's current form input.
        prefilledPasswordIdentity = null
        _state.update { it.copy(password = value, missingField = null, networkError = null) }
    }

    /** 提交登录。 */
    fun submit() {
        if (_state.value.loading) return
        cancelBrowserLogin()
        if (_state.value.configuredServer == null) commitServerInput()
        val current = _state.value
        val codeLogin = current.serviceKind == ServiceKind.UhdNow && current.uhdUseCode
        val port = current.serverInput.port.toIntOrNull()
        val missing = when {
            current.serverInput.address.isBlank() -> LoginUiState.LoginField.Server
            !current.serverInput.port.all { it in '0'..'9' } ||
                port == null || port !in 1..65535 -> LoginUiState.LoginField.Port
            current.server.toHttpUrlOrNull()?.let {
                it.username.isEmpty() && it.password.isEmpty()
            } != true -> LoginUiState.LoginField.Server
            codeLogin && !current.loginCode.matches(Regex("[0-9]{8}")) -> LoginUiState.LoginField.Code
            !codeLogin && current.username.isBlank() -> LoginUiState.LoginField.Username
            !codeLogin && current.password.isBlank() -> LoginUiState.LoginField.Password
            else -> null
        }
        if (missing != null) {
            _state.update { it.copy(missingField = missing) }
            return
        }

        val revision = flowRevision
        val intent = authRepository.beginLoginIntent()
        loginIntent = intent
        _state.update { it.copy(loading = true, networkError = null) }
        requestJob = viewModelScope.launch {
            val result = if (current.serviceKind == ServiceKind.UhdNow) authRepository.loginUhdForIntent(
                intent = intent, rawServer = current.server, username = current.username, password = current.password,
                code = current.loginCode.takeIf { codeLogin }, remember = current.remember,
            ) else authRepository.loginForIntent(
                intent = intent, rawServer = current.server,
                username = current.username,
                password = current.password,
                remember = current.remember,
            )
            if (revision != flowRevision) return@launch
            when (result) {
                is NovumResult.Success -> {
                    runCatchingSuspend { profiles?.markLoginSuccess(current.serviceKind,
                        if (codeLogin) LoginMethod.Code else LoginMethod.Password, current.server) }
                    runCatchingSuspend { profiles?.read(current.serviceKind) }
                        .getOrNull()?.let { profileCache[current.serviceKind] = it }
                    if (revision != flowRevision) return@launch
                    _state.update { it.copy(loading = false, success = true, loginCode = "", password = "") }
                }
                is NovumResult.Failure -> _state.update {
                    it.copy(loading = false, networkError = result.error,
                        loginCode = if (codeLogin) "" else it.loginCode)
                }
            }
        }
    }

    fun onWebBaseChange(value: String) {
        if (_state.value.loading) return
        cancelBrowserLogin()
        _state.update { it.copy(webBase = value, missingField = null, browserUnavailable = false) }
    }

    /** Save a user-provided UHDNow web address alongside its API profile, without authentication. */
    fun saveWebBase(value: String): Boolean {
        val current = _state.value
        if (current.loading || current.serviceKind != ServiceKind.UhdNow || current.step != LoginStep.Authenticate ||
            current.loginMethod != LoginMethod.Code) return false
        val normalized = normalizeLoginWebBase(value) ?: run {
            _state.update { it.copy(missingField = LoginUiState.LoginField.WebAddress) }
            return false
        }
        _state.update { it.copy(webBase = normalized, missingField = null, browserUnavailable = false) }
        val apiBase = _state.value.configuredServer
        val revision = flowRevision
        viewModelScope.launch {
            runCatchingSuspend {
                profiles?.let { store ->
                    val profile = store.read(ServiceKind.UhdNow)
                    if (revision == flowRevision && profile != null && profile.apiBaseUrl == apiBase) {
                        store.save(ServiceKind.UhdNow, profile.apiBaseUrl, normalized).also {
                            profileCache[ServiceKind.UhdNow] = it
                        }
                    }
                }
            }
        }
        return true
    }

    fun beginBrowserLogin(): String? {
        if (_state.value.loading) return null
        commitServerInput()
        val current = _state.value
        val api = current.server.toHttpUrlOrNull()
        if (current.serverInput.port.toIntOrNull() !in 1..65535 || api == null ||
            api.username.isNotEmpty() || api.password.isNotEmpty() || api.query != null || api.fragment != null) {
            _state.update { it.copy(missingField = LoginUiState.LoginField.Server) }
            return null
        }
        val web = current.webBase.trim().toHttpUrlOrNull()
        if (web == null || web.scheme != "https" || web.username.isNotEmpty() || web.password.isNotEmpty() ||
            web.query != null || web.fragment != null) {
            _state.update { it.copy(missingField = LoginUiState.LoginField.WebAddress) }
            return null
        }
        val url = runCatching { browserAuthorization?.begin(current.server, web.toString(), current.remember) }.getOrNull()
        _state.update { it.copy(browserWaiting = url != null, browserUnavailable = url == null, missingField = null) }
        return url
    }

    fun browserUnavailable() {
        cancelBrowserLogin()
        _state.update { it.copy(browserUnavailable = true) }
    }

    fun cancelBrowserLogin() {
        browserAuthorization?.cancel()
        _state.update { it.copy(browserWaiting = false) }
    }
}
