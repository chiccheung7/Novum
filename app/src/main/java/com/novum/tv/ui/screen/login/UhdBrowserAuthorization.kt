package com.novum.tv.ui.screen.login

import android.annotation.SuppressLint
import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import java.net.URI
import java.net.URLDecoder
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Only a pending nonce and destination are persisted. Callback codes never reach disk or logs. */
@Singleton
class UhdBrowserAuthorization @Inject constructor(@ApplicationContext context: Context) {
    private val preferences = context.getSharedPreferences("uhd_browser_authorization", Context.MODE_PRIVATE)
    private val _result = MutableStateFlow<Result?>(null)
    val result = _result.asStateFlow()

    sealed interface Result {
        data object Cancelled : Result
        class Code(val apiBase: String, val code: String, val remember: Boolean) : Result {
            override fun toString() = "BrowserAuthorizationResult(redacted)"
        }
    }

    val rememberedWebBase: String get() = preferences.getString("web_base", "").orEmpty()
    val waiting: Boolean get() = preferences.contains("state")

    @Synchronized
    @SuppressLint("UseKtx") // KTX edit returns Unit; begin must check durable storage before opening the browser.
    fun begin(apiBase: String, webBase: String, remember: Boolean): String {
        val api = checkedBase(apiBase)
        val web = checkedBase(webBase)
        // Browser authorization carries a single-use credential. Use a TLS authorization page.
        require(web.scheme == "https")
        val state = ByteArray(32).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        check(preferences.edit().putString("state", state).putString("api", api.toString())
            .putBoolean("remember", remember).putLong("started", System.currentTimeMillis())
            .apply { if (remember) putString("web_base", web.toString()) else remove("web_base") }.commit())
        _result.value = null
        return web.newBuilder().encodedPath("/authorize").query(null)
            .addQueryParameter("callback", CALLBACK).addQueryParameter("state", state)
            .addQueryParameter("client", "Novum").build().toString()
    }

    @Synchronized
    fun receive(raw: String?) {
        val state = preferences.getString("state", null) ?: return
        val age = System.currentTimeMillis() - preferences.getLong("started", 0)
        if (age !in 0..PENDING_LIFETIME_MS) { cancel(); return }
        val callback = parseCallback(raw, state) ?: return
        val api = preferences.getString("api", null) ?: return
        val remember = preferences.getBoolean("remember", true)
        // Consume before emitting or starting a network request, including duplicate intents.
        clearPending()
        _result.value = if (callback == "access_denied") Result.Cancelled else Result.Code(api, callback, remember)
    }

    @Synchronized
    fun takeResult(): Result? = _result.value.also { _result.value = null }

    @Synchronized
    fun cancel() { clearPending(); _result.value = null }

    fun forgetWebBase() { preferences.edit { remove("web_base") } }

    private fun clearPending() {
        // Persist consumption before emitting the single-use code or accepting another callback.
        preferences.edit(commit = true) {
            remove("state")
            remove("api")
            remove("remember")
            remove("started")
        }
    }

    companion object {
        const val CALLBACK = "uhdnow://novum/auth"
        private const val PENDING_LIFETIME_MS = 10 * 60 * 1000L

        private fun checkedBase(value: String) = requireNotNull(value.trim().toHttpUrlOrNull()).also {
            require(it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null)
        }

        internal fun parseCallback(raw: String?, expectedState: String): String? = runCatching {
            val uri = URI(raw ?: return null)
            if (uri.scheme != "uhdnow" || uri.rawAuthority != "novum" || uri.rawPath != "/auth" || uri.rawFragment != null) return null
            val parameters = uri.rawQuery.orEmpty().split('&').map { entry ->
                URLDecoder.decode(entry.substringBefore('='), "UTF-8") to
                    URLDecoder.decode(entry.substringAfter('=', ""), "UTF-8")
            }.groupBy({ it.first }, { it.second })
            if (parameters["state"] != listOf(expectedState)) return null
            val errors = parameters["error"]
            val codes = parameters["code"]
            when {
                errors == listOf("access_denied") && codes == null -> "access_denied"
                errors == null && codes?.size == 1 && codes.single().matches(Regex("[0-9]{8}")) -> codes.single()
                else -> null
            }
        }.getOrNull()
    }
}
