package com.novum.tv.data.repository

import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.session.Session
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.Path

/**
 * 条目级播放偏好测试。
 *
 * 重点锁住「null = 不改，清空必须显式置位」的语义：关闭字幕后如果旧轨还留在
 * 记忆里，下次开启字幕会莫名跳回上次那条轨。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ItemPlaybackPrefsStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun newStore() = ItemPlaybackPrefsStore(
        storeFile = File(folder.root, "item_prefs.json"),
        ioDispatcher = Dispatchers.Unconfined,
    )

    @Test
    fun danmuSourceIsScopedToTheCapturedAccountSeriesAndSeasonAndClearsWithTheItem() = runTest {
        var account = "a"
        val file = folder.newFile()
        fun store() = ItemPlaybackPrefsStore(file, Dispatchers.Unconfined, namespaceProvider = { account })
        val prefs = store()
        val owner = prefs.markerOwner()
        val season = requireNotNull(prefs.danmuSeason("tv:123", 2, owner))
        prefs.update("item", mediaSourceId = "4k", danmuOffsetMs = 500L)
        account = "b"
        prefs.saveDanmuSelection("item", "ep-68", season, "anime", owner)
        val restored = store()
        assertNull(restored.get("item"))
        assertNull(restored.danmuSource(restored.danmuSeason("tv:123", 2, restored.markerOwner())!!))
        account = "a"
        assertEquals("ep-68", restored.get("item")?.danmuEpisodeId)
        assertEquals("anime", restored.danmuSource(season))
        assertNull(restored.danmuSource(restored.danmuSeason("tv:123", 1, owner)!!))
        assertNull(restored.danmuSource(restored.danmuSeason("tv:12", 2, owner)!!))
        assertNull(restored.danmuSeason("tv:123", 0, owner))
        restored.saveDanmuSelection("item", null, season, null, owner)
        assertNull(store().danmuSource(season))
        assertEquals(ItemPlaybackPrefsStore.ItemPrefs("item", mediaSourceId = "4k", danmuOffsetMs = 500L), store().get("item"))
    }

    @Test
    fun trackSourceSurvivesVersionChangesAndOlderRecordsStayItemScoped() = runTest {
        val store = newStore()
        val scoped = ItemPlaybackPrefsStore.TrackRef("English", "eng", "", 6, sourceId = "4k")
        store.update("movie", mediaSourceId = "4k", audioTrack = scoped, subtitleTrack = ItemPlaybackPrefsStore.TrackRef("中文"))
        store.update("movie", mediaSourceId = "HD")
        val loaded = checkNotNull(newStore().get("movie"))
        assertEquals("HD", loaded.mediaSourceId)
        assertEquals(scoped, loaded.audioTrack)
        assertEquals(ItemPlaybackPrefsStore.TrackRef("中文"), loaded.subtitleTrack)
    }

    @Test
    fun seriesMarkersAreSharedAcrossEpisodesAndSurviveReopeningWithoutSharingTracks() = runTest {
        val store = newStore()
        store.update("episode-a", mediaSourceId = "version-a", audioTrack = ItemPlaybackPrefsStore.TrackRef("English"))
        store.update("episode-b", mediaSourceId = "version-b")
        val episodeA = checkNotNull(store.markerScope("episode-a", "series-1"))
        val episodeB = checkNotNull(store.markerScope("episode-b", "series-1"))
        store.updateMarker(episodeA, 82_500L, intro = true)
        store.updateMarker(episodeB, 1_230_000L, intro = false)

        val reopened = newStore()
        val markers = reopened.getMarkers(checkNotNull(reopened.markerScope("episode-c-season-2", "series-1")))
        assertEquals(ItemPlaybackPrefsStore.PlaybackMarkers(82_500L, 1_230_000L), markers)
        assertEquals("version-a", reopened.get("episode-a")?.mediaSourceId)
        assertEquals("English", reopened.get("episode-a")?.audioTrack?.label)
        assertEquals("version-b", reopened.get("episode-b")?.mediaSourceId)
        assertNull(reopened.get("episode-b")?.audioTrack)
        assertNull(reopened.getMarkers(checkNotNull(reopened.markerScope("episode-other", "series-2"))))
        assertNull(reopened.getMarkers(checkNotNull(reopened.markerScope("series-1", null))))
    }

    @Test
    fun legacyEpisodeMarkersMigrateOnceAndClearedSeriesMarkersCannotBeResurrected() = runTest {
        val store = newStore()
        store.update("episode-a", introEndMs = 80_000L, outroStartMs = 1_200_000L)
        store.update("episode-b", introEndMs = 90_000L, outroStartMs = 1_300_000L)
        val a = checkNotNull(store.markerScope("episode-a", "series"))
        val b = checkNotNull(store.markerScope("episode-b", "series"))
        assertEquals(ItemPlaybackPrefsStore.PlaybackMarkers(80_000L, 1_200_000L), store.getMarkers(a))
        assertEquals(store.getMarkers(a), store.getMarkers(b))
        store.updateMarker(a, null, intro = true)
        assertEquals(ItemPlaybackPrefsStore.PlaybackMarkers(null, 1_200_000L), store.getMarkers(b))
        store.updateMarker(a, null, intro = false)

        val reopened = newStore()
        assertEquals(ItemPlaybackPrefsStore.PlaybackMarkers(), reopened.getMarkers(checkNotNull(reopened.markerScope("episode-b", "series"))))
        assertEquals(90_000L, reopened.get("episode-b")?.introEndMs) // Legacy data is preserved, not adopted again.
    }

    @Test
    fun missingSeriesMetadataCanLaterPromoteTheItemMarkerWithoutLosingTheOtherBoundary() = runTest {
        val store = newStore()
        val item = checkNotNull(store.markerScope("episode", null))
        store.updateMarker(item, 75_000L, intro = true)
        val series = checkNotNull(store.markerScope("episode", "series"))
        store.updateMarker(series, 1_250_000L, intro = false)
        assertEquals(ItemPlaybackPrefsStore.PlaybackMarkers(75_000L, 1_250_000L), store.getMarkers(series))
        assertEquals(store.getMarkers(series), store.getMarkers(checkNotNull(store.markerScope("other-episode", "series"))))
    }

    @Test
    fun markerScopeCapturesTheAccountBeforeAnAsynchronousSaveAndNoSessionCannotMakeAScope() = runTest {
        val original = session("https://one.example", "fixture-user")
        val holder = SessionHolder().apply { update(original) }
        val store = scopedStore(holder)
        val owner = store.markerOwner()
        holder.update(session("https://two.example", "fixture-user"))
        val queuedOldScope = checkNotNull(store.markerScope("episode", "series", owner))
        store.updateMarker(queuedOldScope, 65_000L, intro = true)
        val newScope = checkNotNull(store.markerScope("episode", "series"))
        assertNull(store.getMarkers(newScope))
        holder.update(original)
        assertEquals(65_000L, store.getMarkers(checkNotNull(store.markerScope("other", "series")))?.introEndMs)
        holder.update(null)
        assertNull(store.markerOwner())
        assertNull(store.markerScope("episode", "series"))
        assertEquals(65_000L, store.getMarkers(queuedOldScope)?.introEndMs)
    }

    @Test
    fun openingAndEndingMarkersPersistPerItemWithoutOverwritingOtherPreferences() = runTest {
        val store = newStore()
        store.update("episode-a", mediaSourceId = "source-a", introEndMs = 82_500L, outroStartMs = 1_230_000L)
        store.update("episode-b", introEndMs = 91_000L)

        assertEquals(82_500L, store.get("episode-a")?.introEndMs)
        assertEquals(1_230_000L, store.get("episode-a")?.outroStartMs)
        assertEquals("source-a", store.get("episode-a")?.mediaSourceId)
        assertEquals(91_000L, store.get("episode-b")?.introEndMs)
        assertNull(store.get("episode-b")?.outroStartMs)

        store.update("episode-a", clearIntroEndMs = true)
        assertNull(store.get("episode-a")?.introEndMs)
        assertEquals(1_230_000L, store.get("episode-a")?.outroStartMs)
    }

    @Test
    fun interruptedWriteRestoresTheLastCompleteSnapshotBeforeTheNextUpdate() = runTest {
        val file = File(folder.root, "item_prefs.json")
        newStore().update("original", mediaSourceId = "saved-source")
        // Model process death after writing only part of the sibling, before atomic replacement.
        val staged = File(file.path + ".new").apply { writeText("{\"partial\":") }

        val restored = newStore()
        assertEquals("saved-source", restored.get("original")?.mediaSourceId)
        assertFalse(staged.exists())
        restored.update("next", mediaSourceId = "next-source")

        assertEquals("saved-source", newStore().get("original")?.mediaSourceId)
        assertEquals("next-source", newStore().get("next")?.mediaSourceId)
        assertFalse(File(file.path + ".corrupt").exists())
    }

    @Test
    fun interruptedFirstWriteDiscardsTheUncommittedSibling() = runTest {
        val file = File(folder.root, "item_prefs.json")
        val staged = File(file.path + ".new").apply {
            writeText("""{"item":{"itemId":"item","mediaSourceId":"uncommitted"}}""")
        }

        assertNull(newStore().get("item"))
        assertFalse(staged.exists())
        assertFalse(file.exists())
    }

    @Test
    fun failedReplacementPreservesTheCommittedSnapshotAndRetriesAnUnchangedUpdate() = runTest {
        val file = File(folder.root, "item_prefs.json")
        newStore().update("item", mediaSourceId = "original-source")
        val original = file.readText()
        var failReplacement = true
        var attempts = 0
        val fileSystem = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun atomicMove(source: Path, target: Path) {
                attempts++
                if (failReplacement) throw IOException("Fixture commit failure")
                super.atomicMove(source, target)
            }
        }
        val store = ItemPlaybackPrefsStore(file, Dispatchers.Unconfined, fileSystem = fileSystem)

        store.update("item", mediaSourceId = "updated-source")

        assertEquals(original, file.readText())
        assertEquals("original-source", newStore().get("item")?.mediaSourceId)
        assertFalse(File(file.path + ".new").exists())
        assertEquals(1, attempts)

        failReplacement = false
        store.update("item", mediaSourceId = "updated-source")

        assertEquals(2, attempts)
        assertEquals("updated-source", newStore().get("item")?.mediaSourceId)
    }

    @Test
    fun unchangedPreferencesDoNotRewriteTheWholeFile() = runTest {
        val store = newStore()
        val file = File(folder.root, "item_prefs.json")
        store.update("item", mediaSourceId = "saved-source")
        assertTrue(file.setLastModified(1_000L))
        val timestamp = file.lastModified()

        store.update("item", mediaSourceId = "saved-source")

        assertEquals(timestamp, file.lastModified())
        assertEquals("saved-source", newStore().get("item")?.mediaSourceId)
    }

    @Test
    fun unchangedUpdateRetriesAnEarlierFailedPersistence() = runTest {
        val parent = File(folder.root, "blocked-parent")
        val file = File(parent, "prefs.json")
        val store = ItemPlaybackPrefsStore(file, Dispatchers.Unconfined)
        assertNull(store.get("item"))
        parent.writeText("blocks directory creation")
        store.update("item", mediaSourceId = "saved-source")
        assertFalse(file.exists())

        assertTrue(parent.delete())
        assertTrue(parent.mkdir())
        store.update("item", mediaSourceId = "saved-source")

        assertEquals("saved-source", ItemPlaybackPrefsStore(file, Dispatchers.Unconfined).get("item")?.mediaSourceId)
    }

    @Test
    fun automaticSelectionDistinguishesAFreshStoreFromUnreadableOrRecoveredMemory() = runTest {
        val missing = ItemPlaybackPrefsStore(File(folder.newFolder(), "prefs.json"), Dispatchers.Unconfined)
        assertTrue(missing.getForAutomaticSelection("item").isSuccess)
        assertNull(missing.getForAutomaticSelection("item").getOrNull())

        val unreadableFile = folder.newFolder()
        val unreadable = ItemPlaybackPrefsStore(unreadableFile, Dispatchers.Unconfined)
        assertTrue(unreadable.getForAutomaticSelection("item").isFailure)
        assertTrue(unreadableFile.delete())
        unreadableFile.writeText("{}")
        assertTrue(unreadable.getForAutomaticSelection("item").isSuccess)

        for (contents in listOf("{broken", "")) {
            val file = File(folder.newFolder(), "prefs.json").apply { writeText(contents) }
            val recovered = ItemPlaybackPrefsStore(file, Dispatchers.Unconfined)
            assertNull(recovered.get("item"))
            assertTrue(recovered.getForAutomaticSelection("item").isFailure)
            recovered.update("item", subtitleDisabled = true)
            assertTrue(recovered.getForAutomaticSelection("item").isSuccess)
            assertEquals(true, recovered.getForAutomaticSelection("item").getOrNull()?.subtitleDisabled)
        }
    }

    @Test
    fun mergingKeepsUntouchedFields() = runTest {
        val store = newStore()
        val cn = ItemPlaybackPrefsStore.TrackRef("简体", "chi")
        val en = ItemPlaybackPrefsStore.TrackRef("English", "eng")

        store.update("item", subtitleTrack = cn)
        store.update("item", audioTrack = en)

        assertEquals(cn, store.get("item")?.subtitleTrack)
        assertEquals(en, store.get("item")?.audioTrack)
    }

    @Test
    fun persistsPreferencesAcrossStoreRecreation() = runTest {
        val expected = ItemPlaybackPrefsStore.ItemPrefs(
            itemId = "item",
            mediaSourceId = "fixture-source",
            subtitleTrack = ItemPlaybackPrefsStore.TrackRef("简体", "chi", "简体字幕"),
            audioTrack = ItemPlaybackPrefsStore.TrackRef("English · 5.1", "eng", "English", 6),
            danmuEpisodeId = "fixture-episode",
            danmuOffsetMs = 1_250L,
        )
        newStore().update(
            itemId = expected.itemId,
            mediaSourceId = expected.mediaSourceId,
            subtitleTrack = expected.subtitleTrack,
            audioTrack = expected.audioTrack,
            danmuEpisodeId = expected.danmuEpisodeId,
            danmuOffsetMs = expected.danmuOffsetMs,
        )

        assertEquals(expected, newStore().get("item"))
        assertTrue(File(folder.root, "item_prefs.json").exists())
        assertFalse(File(folder.root, "item_prefs.json.corrupt").exists())
    }

    @Test
    fun closingSubtitlesClearsRememberedTrack() = runTest {
        val store = newStore()
        store.update(
            "item",
            subtitleTrack = ItemPlaybackPrefsStore.TrackRef("简体", "chi"),
        )
        assertNull("前置条件：尚未关闭字幕", store.get("item")?.subtitleDisabled.takeIf { it == true })

        store.update(
            "item",
            subtitleDisabled = true,
            clearSubtitleTrack = true,
        )

        val prefs = store.get("item")
        assertNull("关闭字幕后不应残留旧字幕轨", prefs?.subtitleTrack)
        assertEquals(true, prefs?.subtitleDisabled)
    }

    @Test
    fun blankFileIsTreatedAsEmpty() = runTest {
        // 新建的临时文件是空内容（0 字节），这不是"读失败"：必须当空表处理，
        // 否则第一次写入就被放弃，用户的手动记忆永远存不下来
        val file = File(folder.root, "item_prefs.json")
        file.writeText("")
        val store = newStore()

        store.update("item", mediaSourceId = "src-1")

        assertEquals("src-1", store.get("item")?.mediaSourceId)
        assertFalse("空文件不应被当成损坏另存", File(folder.root, "item_prefs.json.corrupt").exists())
    }

    @Test
    fun corruptFileIsQuarantinedBeforeRewrite() = runTest {
        // 上次写到一半被截断、内容解不开：先另存一份 .corrupt 留现场，再按空表重建。
        // 既不丢原数据可追查，也不会让记忆永久失效（永远写不进去）。
        val corruption = """{"a": not-json}"""
        val file = File(folder.root, "item_prefs.json")
        file.writeText(corruption)
        val store = newStore()

        assertNull("损坏内容不应读出记忆", store.get("item"))
        store.update("item", mediaSourceId = "src-1")

        assertEquals("写入应恢复", "src-1", store.get("item")?.mediaSourceId)
        assertEquals(
            "损坏内容应另存留证",
            corruption,
            File(folder.root, "item_prefs.json.corrupt").readText(),
        )
    }

    @Test
    fun sameItemIdHasIndependentPreferencesPerServerAndUserAfterReload() = runTest {
        val holder = SessionHolder()
        val store = scopedStore(holder)
        val identities = listOf(
            session("https://one.example/emby", "fixture-user"),
            session("https://two.example/emby", "fixture-user"),
            session("https://two.example/emby", "other-user"),
        )
        identities.forEachIndexed { index, identity ->
            holder.update(identity)
            assertNull(store.get("100"))
            store.update("100", mediaSourceId = "source-$index", danmuOffsetMs = index * 1_000L)
        }

        val reloaded = scopedStore(holder)
        identities.forEachIndexed { index, identity ->
            holder.update(identity.copy(token = "rotated-fixture-token"))
            assertEquals("source-$index", store.get("100")?.mediaSourceId)
            assertEquals("source-$index", reloaded.get("100")?.mediaSourceId)
            assertEquals(index * 1_000L, reloaded.get("100")?.danmuOffsetMs)
            assertEquals("100", reloaded.get("100")?.itemId)
        }
        val persisted = File(folder.root, "item_prefs.json").readText()
        assertFalse(persisted.contains("fixture-token"))
        assertFalse(persisted.contains("fixture-user"))
        assertFalse(persisted.contains("one.example"))
    }

    @Test
    fun scopedStoreDoesNotReadOrWriteWithoutAnActiveSession() = runTest {
        val holder = SessionHolder()
        val store = scopedStore(holder)
        val file = File(folder.root, "item_prefs.json")
        assertNull(store.get("100"))
        store.update("100", mediaSourceId = "anonymous")
        assertFalse(file.exists())

        val identity = session("https://one.example", "fixture-user")
        holder.update(identity)
        store.update("100", mediaSourceId = "remembered")
        val beforeLogout = file.readText()
        holder.update(null)
        assertNull(store.get("100"))
        store.update("100", mediaSourceId = "logged-out")
        assertEquals(beforeLogout, file.readText())
        holder.update(identity)
        assertEquals("remembered", store.get("100")?.mediaSourceId)
    }

    @Test
    fun legacyUnscopedEntriesArePreservedButNeverAdoptedByAnAccount() = runTest {
        val file = File(folder.root, "item_prefs.json")
        file.writeText("""{"100":{"itemId":"100","mediaSourceId":"legacy-source"}}""")
        val holder = SessionHolder().apply { update(session("https://one.example", "fixture-user")) }
        val store = scopedStore(holder)

        assertNull(store.get("100"))
        store.update("100", mediaSourceId = "scoped-source")
        assertEquals("scoped-source", store.get("100")?.mediaSourceId)
        assertEquals("legacy-source", newStore().get("100")?.mediaSourceId)
        assertTrue(file.readText().contains("v2:"))
        holder.update(session("https://two.example", "fixture-user"))
        assertNull(store.get("100"))
    }

    @Test
    fun queuedWriteKeepsTheNamespaceFromBeforeWaitingForTheMutex() = runTest {
        val original = session("https://one.example", "fixture-user")
        val holder = SessionHolder().apply { update(original) }
        val store = scopedStore(holder, StandardTestDispatcher(testScheduler))
        // 首次读取挂起在 IO 上并持有锁；第二次写入必须在等锁前固定原账号。
        val blocking = launch(start = CoroutineStart.UNDISPATCHED) {
            store.update("other-item", mediaSourceId = "other-source")
        }
        val queued = launch(start = CoroutineStart.UNDISPATCHED) {
            store.update("100", mediaSourceId = "original-source")
        }
        holder.update(session("https://two.example", "fixture-user"))
        advanceUntilIdle()
        blocking.join()
        queued.join()

        assertNull(store.get("100"))
        holder.update(original)
        assertEquals("original-source", store.get("100")?.mediaSourceId)
    }

    @Test
    fun queuedReadKeepsTheNamespaceFromBeforeWaitingForTheMutex() = runTest {
        val original = session("https://one.example", "fixture-user")
        val holder = SessionHolder().apply { update(original) }
        val store = scopedStore(holder, StandardTestDispatcher(testScheduler))
        val blocking = launch(start = CoroutineStart.UNDISPATCHED) {
            store.update("100", mediaSourceId = "original-source")
        }
        val queued = async(start = CoroutineStart.UNDISPATCHED) { store.get("100") }
        holder.update(session("https://two.example", "fixture-user"))
        advanceUntilIdle()
        blocking.join()

        assertEquals("original-source", queued.await()?.mediaSourceId)
        assertNull(store.get("100"))
    }

    private fun scopedStore(
        holder: SessionHolder,
        dispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
    ) = ItemPlaybackPrefsStore(
        storeFile = File(folder.root, "item_prefs.json"),
        ioDispatcher = dispatcher,
        namespaceProvider = holder::playbackPrefsNamespace,
    )

    private fun session(server: String, userId: String) = Session(
        server = server,
        token = "fixture-token",
        userId = userId,
        userName = "Fixture",
        serverName = "Fixture server",
        deviceId = "fixture-device",
    )
}
