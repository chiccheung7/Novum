package com.novum.tv.data.repository

import com.novum.tv.core.error.NovumError
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.repository.uhd.UhdMediaRepository
import com.novum.tv.data.repository.uhd.UhdPlaybackRepository
import com.novum.tv.data.session.ServiceKind
import com.novum.tv.model.HomeEntry
import com.novum.tv.model.HomeFeed
import com.novum.tv.model.PlayMethod
import javax.inject.Inject

/** Protocol routing happens before any request; native IDs never enter an Emby endpoint. */
class ProviderMediaRepository @Inject constructor(
    private val emby: DefaultMediaRepository,
    private val uhd: UhdMediaRepository,
    private val sessions: SessionHolder,
) : ProgressiveHomeFeed {
    private val target: ProgressiveHomeFeed get() = if (sessions.capture().serviceKind == ServiceKind.UhdNow) uhd else emby
    private suspend fun <T> item(vararg ids: String?, action: suspend (MediaRepository) -> NovumResult<T>): NovumResult<T> {
        if (!providerMatches(sessions.capture().serviceKind, *ids)) return NovumResult.Failure(NovumError.Unauthorized())
        return action(target)
    }
    override fun supportsNativeFeatures(): Boolean = sessions.capture().serviceKind == ServiceKind.UhdNow
    override fun supportsFavoriteSorting(): Boolean = target.supportsFavoriteSorting()
    override suspend fun libraries() = target.libraries()
    override suspend fun items(parentId: String?, startIndex: Int, limit: Int, sortBy: String,
        ascending: Boolean, filters: String?, searchTerm: String?, includeItemTypes: String?) =
        item(parentId) { it.items(parentId, startIndex, limit, sortBy, ascending, filters, searchTerm, includeItemTypes) }
    override suspend fun detail(itemId: String) = item(itemId) { it.detail(itemId) }
    override suspend fun watchState(itemId: String) = item(itemId) { it.watchState(itemId) }
    override suspend fun personWorks(personId: String) = item(personId) { it.personWorks(personId) }
    override suspend fun resumeLogo(item: HomeEntry) = target.resumeLogo(item)
    override suspend fun searchPersons(query: String, limit: Int) = target.searchPersons(query, limit)
    override suspend fun seasons(seriesId: String) = item(seriesId) { it.seasons(seriesId) }
    override suspend fun episodes(seriesId: String, seasonId: String?) = item(seriesId, seasonId) { it.episodes(seriesId, seasonId) }
    override suspend fun episodeVersions(episodeId: String) = item(episodeId) { it.episodeVersions(episodeId) }
    override suspend fun seriesNextUp(seriesId: String) = item(seriesId) { it.seriesNextUp(seriesId) }
    override suspend fun seasonCast(seriesId: String, seasonId: String) = item(seriesId, seasonId) { it.seasonCast(seriesId, seasonId) }
    override suspend fun setFavorite(itemId: String, favorite: Boolean) = item(itemId) { it.setFavorite(itemId, favorite) }
    override suspend fun setPlayed(itemId: String, played: Boolean) = item(itemId) { it.setPlayed(itemId, played) }
    override suspend fun setPlayedAndResetProgress(itemId: String, played: Boolean) = item(itemId) { it.setPlayedAndResetProgress(itemId, played) }
    override suspend fun feed() = target.feed()
    override suspend fun feedWithPreview(onPreview: suspend (HomeFeed) -> Unit) = target.feedWithPreview(onPreview)
    override suspend fun refreshHero() = target.refreshHero()
}

class ProviderPlaybackRepository @Inject constructor(
    private val emby: DefaultPlaybackRepository,
    private val uhd: UhdPlaybackRepository,
    private val sessions: SessionHolder,
) : PlaybackRepository {
    private val target: PlaybackRepository get() = if (sessions.capture().serviceKind == ServiceKind.UhdNow) uhd else emby
    override suspend fun plan(itemId: String, startPositionMs: Long,
        excludeLine: String?, mediaSourceId: String?) =
        if (!providerMatches(sessions.capture().serviceKind, itemId)) NovumResult.Failure(NovumError.Unauthorized())
        else target.plan(itemId, startPositionMs, excludeLine, mediaSourceId)
    // Capture the concrete reporter now; a queued stop must never switch protocols/accounts.
    override fun sessionReporter(): PlaybackReporter = target.sessionReporter()
    override suspend fun reportStarted(itemId: String, positionMs: Long, method: PlayMethod, playSessionId: String?) =
        target.reportStarted(itemId, positionMs, method, playSessionId)
    override suspend fun reportProgress(itemId: String, positionMs: Long, method: PlayMethod, playSessionId: String?) =
        target.reportProgress(itemId, positionMs, method, playSessionId)
    override suspend fun reportState(itemId: String, positionMs: Long, method: PlayMethod, playSessionId: String?, isPaused: Boolean) =
        target.reportState(itemId, positionMs, method, playSessionId, isPaused)
    override suspend fun reportStopped(itemId: String, positionMs: Long, method: PlayMethod, playSessionId: String?) =
        target.reportStopped(itemId, positionMs, method, playSessionId)
    override suspend fun reportFinished(itemId: String, positionMs: Long, method: PlayMethod, playSessionId: String?) =
        target.reportFinished(itemId, positionMs, method, playSessionId)
}

/** A restored detail route from another provider must not send its opaque ID to this account. */
private fun providerMatches(kind: ServiceKind, vararg ids: String?): Boolean =
    ids.filterNotNull().all { it.startsWith("uhd.") == (kind == ServiceKind.UhdNow) }
