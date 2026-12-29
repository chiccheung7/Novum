package com.novum.tv.data.repository

import com.novum.tv.core.error.NovumError
import com.novum.tv.core.result.NovumResult
import com.novum.tv.model.DanmuAnime
import com.novum.tv.model.DanmuEpisode
import com.novum.tv.model.DanmuMatch
import com.novum.tv.testing.NoopDanmuRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DanmuResolverSessionTest {
    private val target = DanmuTarget("星海", 2, 68)

    @Test fun obsoleteSessionNeverRequestsTheRememberedSource() = runTest {
        val service = Fixture("none")
        service.current = false
        assertNull(service.resolveDanmu("asset.mkv", target, "saved", true) { service.current }.valueOrNull())
        assertEquals(emptyList<String>(), service.calls)
    }

    @Test fun accountSwitchDuringRememberedSourceStopsAllFallbackRequests() = runTest {
        val service = Fixture("saved")
        assertNull(service.resolveDanmu("asset.mkv", target, "saved", true) { service.current }.valueOrNull())
        assertEquals(listOf("saved"), service.calls)
    }

    @Test fun accountSwitchDuringFilenameMatchDiscardsEvenAMatchingEpisode() = runTest {
        val service = Fixture("match")
        assertNull(service.resolveDanmu("asset.mkv", target, null, true) { service.current }.valueOrNull())
        assertEquals(listOf("match"), service.calls)
    }

    @Test fun accountSwitchDuringSearchDoesNotRequestEpisodes() = runTest {
        val service = Fixture("search")
        assertNull(service.resolveDanmu(null, target, null, true) { service.current }.valueOrNull())
        assertEquals(listOf("search"), service.calls)
    }

    @Test fun accountSwitchDuringEpisodesDiscardsBothSuccessAndFailure() = runTest {
        for (failure in listOf(false, true)) {
            val service = Fixture("series", failure)
            assertEquals(NovumResult.Success<DanmuEpisode?>(null),
                service.resolveDanmu(null, target, null, true) { service.current })
            assertEquals(listOf("search", "series"), service.calls)
        }
    }

    private class Fixture(val switchAt: String, val failure: Boolean = false) : DanmuRepository by NoopDanmuRepository {
        var current = true
        val calls = mutableListOf<String>()
        private fun called(step: String) { calls += step; if (step == switchAt) current = false }
        override suspend fun match(fileName: String): NovumResult<List<DanmuMatch>> {
            called("match")
            return NovumResult.Success(listOf(DanmuMatch("68", "第68集", "星海 第二季")))
        }
        override suspend fun searchAnime(keyword: String): NovumResult<List<DanmuAnime>> {
            called("search")
            return NovumResult.Success(listOf(DanmuAnime("series", "星海 第二季")))
        }
        override suspend fun episodes(bangumiId: String): NovumResult<List<DanmuEpisode>> {
            called(bangumiId)
            return if (failure) NovumResult.Failure(NovumError.Network())
            else NovumResult.Success(listOf(DanmuEpisode("68", "第68集")))
        }
    }
}
