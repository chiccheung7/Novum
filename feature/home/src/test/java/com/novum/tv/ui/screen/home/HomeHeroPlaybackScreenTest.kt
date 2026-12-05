package com.novum.tv.ui.screen.home

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.repository.MediaRepository
import com.novum.tv.model.Episode
import com.novum.tv.model.HomeEntry
import com.novum.tv.model.HomeFeed
import com.novum.tv.testing.NoopAuthRepository
import com.novum.tv.testing.NoopMediaRepository
import com.novum.tv.ui.component.LocalNovumToast
import com.novum.tv.ui.component.NovumToastController
import com.novum.tv.ui.component.NovumToastHost
import com.novum.tv.ui.theme.NovumTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
class HomeHeroPlaybackScreenTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun seriesPlayResolvesAnEpisodeAndDetailStillOpensTheSeries() {
        val repository = ScreenPlaybackRepository().apply { nextUp = screenEpisode("episode-9") }
        var playedId: String? = null
        var detailId: String? = null
        mount(repository, onPlay = { playedId = it }, onDetail = { detailId = it })

        composeRule.onNodeWithText("立即播放").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle {
            assertEquals("episode-9", playedId)
            assertNull(detailId)
        }
        composeRule.onNodeWithText("详情").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle { assertEquals("series", detailId) }
    }

    @Test
    fun aMissingEpisodeShowsAVisibleErrorAndPlayCanBeRetriedInPlace() {
        val repository = ScreenPlaybackRepository()
        val toast = NovumToastController()
        var playedId: String? = null
        mount(repository, toast = toast, onPlay = { playedId = it })

        composeRule.onNodeWithText("立即播放").performSemanticsAction(SemanticsActions.OnClick)
        lateinit var errorText: String
        composeRule.runOnIdle {
            errorText = checkNotNull(toast.current.value).text
            assertNull(playedId)
        }
        composeRule.onNodeWithText(errorText).assertIsDisplayed()
        composeRule.onNodeWithText("立即播放").assertIsDisplayed()
        composeRule.runOnIdle { repository.nextUp = screenEpisode("retry-target") }
        composeRule.onNodeWithText("立即播放").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle { assertEquals("retry-target", playedId) }
    }

    @Test
    fun pausingHomeCancelsPendingEpisodeResolutionBeforeItsLateResponseArrives() {
        val pending = CompletableDeferred<NovumResult<Episode?>>()
        var requests = 0
        val repository = object : ScreenPlaybackRepository() {
            override suspend fun seriesNextUp(seriesId: String): NovumResult<Episode?> {
                requests++
                return withContext(NonCancellable) { pending.await() }
            }
        }
        val owner = ScreenLifecycleOwner()
        var playedId: String? = null
        mount(repository, owner = owner, onPlay = { playedId = it })
        composeRule.onNodeWithText("立即播放").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle {
            assertEquals(1, requests)
            owner.registry.currentState = Lifecycle.State.STARTED
            pending.complete(NovumResult.Success(screenEpisode("stale")))
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertNull(playedId) }
    }

    private fun mount(
        repository: MediaRepository,
        toast: NovumToastController = NovumToastController(),
        owner: LifecycleOwner? = null,
        onPlay: (String) -> Unit = {},
        onDetail: (String) -> Unit = {},
    ) {
        val viewModel = HomeViewModel(repository, NoopAuthRepository)
        composeRule.setContent {
            CompositionLocalProvider(
                LocalLifecycleOwner provides (owner ?: LocalLifecycleOwner.current),
                LocalNovumToast provides toast,
            ) {
                NovumTheme {
                    HomeScreen(onDetail, onPlay, {}, { _, _ -> }, viewModel = viewModel)
                    NovumToastHost(toast)
                }
            }
        }
    }
}

private open class ScreenPlaybackRepository : MediaRepository by NoopMediaRepository {
    var nextUp: Episode? = null

    override suspend fun feed(): NovumResult<HomeFeed> = NovumResult.Success(
        HomeFeed(
            hero = listOf(HomeEntry("series", "剧集推荐", type = "Series")),
            resume = null,
            nextUp = null,
            latest = emptyList(),
        ),
    )

    override suspend fun seriesNextUp(seriesId: String): NovumResult<Episode?> = NovumResult.Success(nextUp)
}

private class ScreenLifecycleOwner : LifecycleOwner {
    val registry = LifecycleRegistry(this).apply { currentState = Lifecycle.State.RESUMED }
    override val lifecycle: Lifecycle get() = registry
}

private fun screenEpisode(id: String) = Episode(
    id = id,
    title = "当前集",
    seasonIndex = 1,
    index = 9,
    played = false,
    progressMs = 42_000L,
    runtimeMinutes = 45,
    imageUrl = null,
    overview = null,
)
