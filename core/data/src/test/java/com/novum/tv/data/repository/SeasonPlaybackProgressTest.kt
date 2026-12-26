package com.novum.tv.data.repository

import com.novum.tv.core.dispatcher.DispatcherProvider
import com.novum.tv.core.error.NovumError
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.remote.emby.EmbyApi
import com.novum.tv.data.remote.emby.EmbyApiProvider
import com.novum.tv.data.remote.emby.ItemDto
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.remote.emby.UserDataDto
import com.novum.tv.data.remote.emby.UserDataUpdateDto
import com.novum.tv.data.session.Session
import com.novum.tv.model.defaultPlaybackEpisode
import com.novum.tv.testing.EmbyApiStub
import com.novum.tv.testing.FakeMediaStrings
import com.novum.tv.testing.NoopNovumLogger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SeasonPlaybackProgressTest {
    private val dispatcher = StandardTestDispatcher()
    private val dispatchers = object : DispatcherProvider {
        override val default = dispatcher
        override val io = dispatcher
        override val main = dispatcher
    }

    @Test
    fun resettingPlayedStatePersistsZeroPositionAndPreservesOtherUserData() = runTest(dispatcher) {
        for (played in listOf(true, false)) {
            val original = UserDataDto(
                PlaybackPositionTicks = 2_700_000_000L,
                Played = played,
                IsFavorite = true,
                PlayCount = 4,
                PlayedPercentage = 35.0,
                Rating = 8.5,
                LastPlayedDate = "2026-11-26T12:00:00Z",
            )
            var posted: UserDataUpdateDto? = null
            val calls = mutableListOf<String>()
            val api = object : EmbyApiStub() {
                override suspend fun markPlayed(uid: String, itemId: String): UserDataDto {
                    calls += "played:$uid:$itemId"
                    return original
                }
                override suspend fun markUnplayed(uid: String, itemId: String): UserDataDto {
                    calls += "unplayed:$uid:$itemId"
                    return original
                }
                override suspend fun updateUserData(uid: String, itemId: String, body: UserDataUpdateDto) {
                    calls += "reset:$uid:$itemId"
                    posted = body
                }
            }

            val result = repository(api).setPlayedAndResetProgress("episode", played)

            assertEquals(played, (result as NovumResult.Success).value)
            assertEquals(UserDataUpdateDto(
                PlaybackPositionTicks = 0L,
                Played = played,
                PlayedPercentage = if (played) 100.0 else 0.0,
                IsFavorite = true,
                PlayCount = 4,
                Rating = 8.5,
                LastPlayedDate = original.LastPlayedDate,
            ), posted)
            assertEquals(listOf("${if (played) "played" else "unplayed"}:user:episode", "reset:user:episode"), calls)
        }
    }

    @Test
    fun progressResetFailureIsReportedInsteadOfPretendingTheBatchSucceeded() = runTest(dispatcher) {
        val writes = mutableListOf<String>()
        val api = object : EmbyApiStub() {
            override suspend fun markPlayed(uid: String, itemId: String) =
                UserDataDto(Played = true, IsFavorite = if (itemId == "episode") false else null)
            override suspend fun detail(uid: String, itemId: String, fields: String) =
                ItemDto(Id = itemId, UserData = UserDataDto(Played = true))
            override suspend fun updateUserData(uid: String, itemId: String, body: UserDataUpdateDto) {
                writes += itemId
                error("server rejected reset")
            }
        }

        val repository = repository(api)
        assertTrue(repository.setPlayedAndResetProgress("episode", true) is NovumResult.Failure)
        assertTrue(repository.setPlayedAndResetProgress("missing-flag", true) is NovumResult.Failure)
        assertEquals("补查仍缺少收藏状态时不能覆盖用户数据", listOf("episode"), writes)
    }

    @Test
    fun concurrentFavoriteChangeCannotBeUndoneByAnOlderProgressResetSnapshot() = runTest(dispatcher) {
        for (favorite in listOf(true, false)) {
            var stored = UserDataDto(IsFavorite = !favorite)
            val marked = CompletableDeferred<Unit>()
            val returnMarkResponse = CompletableDeferred<Unit>()
            val api = object : EmbyApiStub() {
                override suspend fun markPlayed(uid: String, itemId: String): UserDataDto {
                    stored = stored.copy(Played = true)
                    val response = stored
                    marked.complete(Unit)
                    returnMarkResponse.await()
                    return response
                }

                override suspend fun addFavorite(uid: String, itemId: String): UserDataDto =
                    stored.copy(IsFavorite = true).also { stored = it }

                override suspend fun removeFavorite(uid: String, itemId: String): UserDataDto =
                    stored.copy(IsFavorite = false).also { stored = it }

                override suspend fun updateUserData(uid: String, itemId: String, body: UserDataUpdateDto) {
                    stored = stored.copy(
                        Played = body.Played,
                        PlaybackPositionTicks = body.PlaybackPositionTicks,
                        IsFavorite = body.IsFavorite,
                    )
                }
            }
            val repository = repository(api)
            val reset = async { repository.setPlayedAndResetProgress("movie", true) }
            marked.await()
            val change = async { repository.setFavorite("movie", favorite) }
            runCurrent()

            returnMarkResponse.complete(Unit)
            assertEquals(NovumResult.Success(true), reset.await())
            assertEquals(NovumResult.Success(favorite), change.await())
            assertEquals("收藏操作不能被标记响应中的旧快照撤销", favorite, stored.IsFavorite)
            assertTrue(stored.Played)
            assertEquals(0L, stored.PlaybackPositionTicks)
        }
    }

    @Test
    fun resettingDifferentEpisodesStillRunsInParallel() = runTest(dispatcher) {
        val firstEntered = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val postedFavorites = mutableMapOf<String, Boolean>()
        val api = object : EmbyApiStub() {
            override suspend fun markPlayed(uid: String, itemId: String): UserDataDto {
                if (itemId == "first") {
                    firstEntered.complete(Unit)
                    releaseFirst.await()
                }
                return UserDataDto(Played = true)
            }

            override suspend fun detail(uid: String, itemId: String, fields: String) =
                ItemDto(Id = itemId, UserData = UserDataDto(IsFavorite = itemId == "first"))

            override suspend fun updateUserData(uid: String, itemId: String, body: UserDataUpdateDto) {
                postedFavorites[itemId] = body.IsFavorite
            }
        }
        val repository = repository(api)
        val first = async { repository.setPlayedAndResetProgress("first", true) }
        firstEntered.await()
        val second = async { repository.setPlayedAndResetProgress("second", true) }
        runCurrent()
        val secondFinishedBeforeFirst = second.isCompleted

        releaseFirst.complete(Unit)
        assertEquals(NovumResult.Success(true), first.await())
        assertEquals(NovumResult.Success(true), second.await())
        assertEquals(mapOf("first" to true, "second" to false), postedFavorites)
        assertTrue("整季批量标记中，不同分集不能被同一把锁串行化", secondFinishedBeforeFirst)
    }

    @Test
    fun queuedMutationFromAnOldSessionDoesNotRunOrBlockTheNewAccountsSameItem() = runTest(dispatcher) {
        val holder = activeHolder()
        val firstEntered = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val favorites = mutableListOf<String>()
        var resetWrites = 0
        val api = object : EmbyApiStub() {
            override suspend fun markPlayed(uid: String, itemId: String) = UserDataDto(Played = true)

            override suspend fun detail(uid: String, itemId: String, fields: String): ItemDto {
                firstEntered.complete(Unit)
                releaseFirst.await()
                return ItemDto(Id = itemId, UserData = UserDataDto(IsFavorite = false))
            }

            override suspend fun addFavorite(uid: String, itemId: String): UserDataDto {
                favorites += uid
                return UserDataDto(IsFavorite = true)
            }

            override suspend fun updateUserData(uid: String, itemId: String, body: UserDataUpdateDto) {
                resetWrites++
            }
        }
        val repository = repository(api, holder)
        val reset = async { repository.setPlayedAndResetProgress("same-item", true) }
        firstEntered.await()
        val staleFavorite = async { repository.setFavorite("same-item", true) }
        runCurrent()
        holder.update(Session("https://fixture.example", "second-token", "second-user", "Second", "Fixture", "device"))
        val newFavorite = async { repository.setFavorite("same-item", true) }
        runCurrent()
        val newFavoriteFinishedBeforeOldReset = newFavorite.isCompleted

        releaseFirst.complete(Unit)
        val resetResult = reset.await()
        val staleResult = staleFavorite.await()
        assertEquals(NovumResult.Success(true), newFavorite.await())
        assertTrue(resetResult is NovumResult.Failure && resetResult.error is NovumError.Unauthorized)
        assertTrue(staleResult is NovumResult.Failure && staleResult.error is NovumError.Unauthorized)
        assertEquals("补查期间切换账号不能继续写入", 0, resetWrites)
        assertTrue("新账号的相同 itemId 不能等待旧账号的在途操作", newFavoriteFinishedBeforeOldReset)
        assertEquals("等待锁期间已失效的收藏操作不能再请求服务器", listOf("second-user"), favorites)
    }

    @Test
    fun staleServerProgressIsIgnoredForWatchedEpisodesButKeptForUnfinishedOnes() {
        val server = "https://fixture.example"
        val data = UserDataDto(PlaybackPositionTicks = 5_400_000_000L, PlayedPercentage = 99.9)
        val dto = ItemDto(Id = "episode", Type = "Episode", RunTimeTicks = 6_000_000_000L, UserData = data)
        val next = requireNotNull(dto.copy(Id = "next").toEpisode(server, 1, FakeMediaStrings))
        assertEquals(540_000L, next.progressMs)
        for (completed in listOf(data.copy(Played = true), data.copy(PlayedPercentage = 100.0))) {
            val watched = dto.copy(UserData = completed)
            val first = requireNotNull(watched.toEpisode(server, 0, FakeMediaStrings))
            assertTrue(first.played)
            assertEquals(0L, first.progressMs)
            assertEquals("next", listOf(first, next).defaultPlaybackEpisode()?.id)
            assertEquals(0L, watched.toDetail(server, "episode", FakeMediaStrings).resumePositionMs)
            val home = requireNotNull(watched.toHomeEntry(server, FakeMediaStrings))
            assertTrue(home.isPlayed)
            assertEquals(null, home.progress)
        }
    }

    private fun repository(api: EmbyApi, holder: SessionHolder = activeHolder()): DefaultMediaRepository = DefaultMediaRepository(
        clients = object : EmbyApiProvider {
            override fun api(baseUrl: String): EmbyApi = api
        },
        sessionHolder = holder,
        dispatchers = dispatchers,
        strings = FakeMediaStrings,
        logger = NoopNovumLogger,
    )

    private fun activeHolder() = SessionHolder().apply {
        update(Session("https://fixture.example", "fixture-token", "user", "Fixture", "Fixture", "device"))
    }
}
