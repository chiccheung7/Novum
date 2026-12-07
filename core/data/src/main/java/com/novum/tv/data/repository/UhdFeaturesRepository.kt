package com.novum.tv.data.repository

import com.novum.tv.core.error.NovumError
import com.novum.tv.core.network.toNovumError
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.remote.uhd.UhdHttpException
import com.novum.tv.data.remote.uhd.UhdMediaId
import com.novum.tv.data.remote.uhd.UhdNowClient
import com.novum.tv.data.session.ServiceKind
import com.novum.tv.model.MediaItem
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.*

data class UhdCalendarEntry(val media: MediaItem, val airDate: String?, val estimated: Boolean)
data class UhdCalendar(val counts: Map<Int, Long>, val entries: List<UhdCalendarEntry>)

/** Explicit native features share the sign-in identity, never the team administration key. */
class UhdFeaturesRepository @Inject constructor(
    private val client: UhdNowClient,
    private val sessions: SessionHolder,
    private val libraryModes: UhdLibraryModeStore,
) {
    val available: Boolean get() = sessions.capture().serviceKind == ServiceKind.UhdNow

    suspend fun calendar(weekday: Int): NovumResult<UhdCalendar> = result {
        require(weekday in 1..7)
        val identity = client.capture()
        val mode = libraryModes.mode(identity)
        coroutineScope {
            val days = async { client.calendarDays(mode, identity) }
            val rows = async { client.calendarItems(weekday, mode, identity) }
            val counts = days.await().mapNotNull { raw ->
                val row = raw as? JsonObject ?: return@mapNotNull null
                val day = row["weekday"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null
                (day to (row["total"]?.jsonPrimitive?.longOrNull ?: 0).coerceAtLeast(0)).takeIf { day in 1..7 }
            }.toMap()
            val entries = (rows.await()["items"] as? JsonArray).orEmpty().mapNotNull { raw ->
                val row = raw as? JsonObject ?: return@mapNotNull null
                val id = row.text("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                if (row.text("type") != "tv") return@mapNotNull null
                val schedule = row["schedule"] as? JsonObject
                val date = schedule?.text("air_date")
                val estimated = schedule?.get("estimated")?.jsonPrimitive?.booleanOrNull == true
                val title = row.text("title").orEmpty()
                UhdCalendarEntry(MediaItem(
                    id = UhdMediaId.encode("tv", id), title = title, type = "Series",
                    year = row["release_year"]?.jsonPrimitive?.intOrNull,
                    rating = row["rating"]?.jsonPrimitive?.floatOrNull?.div(10f),
                    imageUrl = row.text("poster_url")?.let { UhdNowClient.resolveResource(identity.server, it) },
                    subtitle = listOfNotNull(if (estimated) "预计" else null, date).joinToString(" · "),
                ), date, estimated)
            }
            UhdCalendar(counts, entries)
        }
    }

    suspend fun account(): NovumResult<Pair<JsonObject, JsonObject>> = result {
        val identity = client.capture()
        coroutineScope {
            val subscription = async { client.subscription(identity) }
            val traffic = async { client.traffic(identity) }
            subscription.await() to traffic.await()
        }
    }

    suspend fun librarySettings(): NovumResult<UhdLibrarySettings> = result {
        val identity = client.capture()
        val owner = requireNotNull(identity.owner)
        parseUhdLibrarySettings(client.get("me/library", identity = identity) as JsonObject, owner).also {
            libraryModes.remember(owner, it.legacyMode)
        }
    }

    suspend fun saveLibrarySettings(original: UhdLibrarySettings, visibleIds: List<String>): NovumResult<UhdLibrarySettings> = result {
        if (sessions.capture() !== original.owner) throw UhdHttpException(401)
        val body = original.saveBody(visibleIds)
        if (visibleIds == original.displayedIds) {
            libraryModes.remember(original.owner, original.legacyMode)
            return@result original
        }
        val identity = client.capture(original.owner)
        val preferences = client.put("me/library", body, identity) as JsonObject
        // The API returns the final preferences, including compatibility normalization.
        parseUhdLibraryPreferences(preferences, original.collections, original.owner).also {
            libraryModes.remember(original.owner, it.legacyMode)
        }
    }

    private suspend fun <T> result(block: suspend () -> T): NovumResult<T> {
        val owner = sessions.capture()
        if (owner.serviceKind != ServiceKind.UhdNow || owner.token.isBlank())
            return NovumResult.Failure(NovumError.Unauthorized())
        return try {
            val value = block()
            if (sessions.capture() !== owner) NovumResult.Failure(NovumError.Unauthorized())
            else NovumResult.Success(value)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: UhdHttpException) {
            val message = when (error.status) {
                401 -> "UHDNow 登录已失效，请重新登录"
                403 -> "当前订阅、剩余流量或线路权限不足，暂不可查询"
                429 -> "请求较多，请稍后重试"
                else -> "UHDNow 服务暂不可用，请重试"
            }
            NovumResult.Failure(NovumError.Server(error.status, message))
        } catch (error: Exception) { NovumResult.Failure(error.toNovumError()) }
    }
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
