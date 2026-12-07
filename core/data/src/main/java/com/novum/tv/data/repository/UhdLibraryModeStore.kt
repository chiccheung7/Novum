package com.novum.tv.data.repository

import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.remote.emby.SessionSnapshot
import com.novum.tv.data.remote.uhd.UhdHttpException
import com.novum.tv.data.remote.uhd.UhdIdentity
import com.novum.tv.data.remote.uhd.UhdNowClient
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/** Caches the account's server-selected library mode without allowing it to cross sessions. */
@Singleton
class UhdLibraryModeStore @Inject constructor(
    private val client: UhdNowClient,
    private val sessions: SessionHolder,
) {
    private val mutex = Mutex()
    private var cachedOwner: SessionSnapshot? = null
    private var cachedMode: String? = null

    suspend fun mode(identity: UhdIdentity): String = mutex.withLock {
        val owner = identity.owner ?: throw UhdHttpException(401)
        if (sessions.capture() !== owner) throw UhdHttpException(401)
        if (cachedOwner === owner) cachedMode?.let { return@withLock it }

        val root = client.get("me/library", identity = identity) as? JsonObject
            ?: throw SerializationException("UHD library settings missing")
        val preferences = root["preferences"] as? JsonObject
            ?: throw SerializationException("UHD library preferences missing")
        val mode = preferences["mode"]?.jsonPrimitive?.contentOrNull
            ?.takeIf { it == NORMAL || it == ANIME }
            ?: throw SerializationException("UHD library mode invalid")
        if (sessions.capture() !== owner) throw UhdHttpException(401)
        cachedOwner = owner
        cachedMode = mode
        mode
    }

    suspend fun remember(owner: SessionSnapshot, mode: String) = mutex.withLock {
        require(mode == NORMAL || mode == ANIME) { "UHD library mode invalid" }
        if (sessions.capture() !== owner) throw UhdHttpException(401)
        cachedOwner = owner
        cachedMode = mode
    }

    private companion object {
        const val NORMAL = "normal"
        const val ANIME = "anime"
    }
}
