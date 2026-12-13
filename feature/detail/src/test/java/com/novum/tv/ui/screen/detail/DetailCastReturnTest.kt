package com.novum.tv.ui.screen.detail

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.repository.ItemPlaybackPrefsStore
import com.novum.tv.data.repository.MediaRepository
import com.novum.tv.model.CastMember
import com.novum.tv.model.MediaDetail
import com.novum.tv.testing.FakeSettingsRepository
import com.novum.tv.testing.NoopMediaRepository
import com.novum.tv.testing.NoopNovumLogger
import com.novum.tv.testing.RecordingToastSink
import com.novum.tv.testing.RepoPaths
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h720dp-xhdpi")
class DetailCastReturnTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val temporaryFolder = TemporaryFolder()
    private lateinit var navController: NavHostController
    private lateinit var viewModel: DetailViewModel
    private var cast = fixtureCast()
    private var openedPerson: String? = null
    private lateinit var repository: MediaRepository
    private var nextDetail: CompletableDeferred<NovumResult<MediaDetail>>? = null

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun personNavigationRestoresTheExactCreditAndBothViewportPositions() {
        mount()
        val before = openDirector()
        compose.runOnIdle { assertEquals("shared-person", openedPerson); navController.popBackStack() }
        assertReturnedDirector(before)
        val preview = RepoPaths.root.resolve("feature/detail/build/reports/ui-preview/detail-cast-restored.png")
        preview.parentFile!!.mkdirs()
        preview.outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test
    fun savedNavigationStateRestoresTheCreditAfterActivityStateRecreation() {
        val restoration = StateRestorationTester(compose)
        mount(restoration)
        val before = openDirector()
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        compose.onNodeWithText("人物作品").assertIsDisplayed()
        compose.runOnIdle { navController.popBackStack() }
        assertReturnedDirector(before)
    }

    @Test
    fun savedTargetSurvivesARecreatedViewModelAndDelayedDetailLoad() {
        val restoration = StateRestorationTester(compose)
        mount(restoration)
        val before = openDirector()
        compose.runOnIdle {
            nextDetail = CompletableDeferred()
            viewModel = newViewModel()
        }
        restoration.emulateSavedInstanceStateRestore()
        compose.runOnIdle { navController.popBackStack() }
        compose.waitForIdle()
        compose.runOnIdle { nextDetail!!.complete(NovumResult.Success(movie(cast))) }
        assertReturnedDirector(before)
    }

    @Test
    fun removedCreditFallsBackToTheSamePersonDespiteUnrelatedInsertions() {
        mount()
        openDirector()
        reloadWhileOnPerson(listOf(CastMember("新增演员", "客串", null, "new-person")) +
            fixtureCast().filterNot { it.id == "shared-person" && it.role == "导演" })
        compose.runOnIdle { navController.popBackStack() }
        compose.onNodeWithTag("detail-cast:9").assertIsFocused().assertIsDisplayed()
        compose.onNodeWithText("主演", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun removedPersonFallsBackToTheNearestLinkedCredit() {
        mount()
        openDirector()
        reloadWhileOnPerson(fixtureCast().filterNot { it.id == "shared-person" })
        compose.runOnIdle { navController.popBackStack() }
        compose.onNodeWithTag("detail-cast:9").assertIsFocused().assertIsDisplayed()
        compose.onNodeWithText("演员11", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun noRemainingLinkedPeopleFallsBackToThePlayAction() {
        mount()
        openDirector()
        reloadWhileOnPerson(listOf(CastMember("未关联人物", "群众演员", null)))
        compose.runOnIdle { navController.popBackStack() }
        compose.onNodeWithText("立即播放").assertIsFocused().assertIsDisplayed()
    }

    @Test
    fun completedPersonReturnCannotReplayItsOldTargetAfterBackgrounding() {
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry.createUnsafe(this)
            override val lifecycle: Lifecycle get() = registry
        }
        owner.registry.currentState = Lifecycle.State.RESUMED
        mount(detailLifecycleOwner = owner)
        val beforeReturn = openDirector()
        compose.runOnIdle { navController.popBackStack() }
        assertReturnedDirector(beforeReturn)
        compose.onNodeWithTag("detail-cast:9").performKeyInput { pressKey(Key.DirectionRight) }
        val nextCredit = compose.onNodeWithTag("detail-cast:10").assertIsFocused().assertIsDisplayed()
        compose.mainClock.advanceTimeBy(600)
        val beforePause = nextCredit.fetchSemanticsNode().boundsInRoot

        compose.runOnIdle { owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE) }
        compose.waitForIdle()
        compose.runOnIdle { owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME) }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(600)

        val afterResume = compose.onNodeWithTag("detail-cast:10").assertIsFocused().assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot
        assertEquals(beforePause.left, afterResume.left, 1f)
        assertEquals(beforePause.top, afterResume.top, 1f)
    }

    private fun reloadWhileOnPerson(replacement: List<CastMember>) {
        compose.runOnIdle { cast = replacement; viewModel.load() }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(replacement, viewModel.state.value.data?.cast) }
    }

    private fun openDirector(): Rect {
        compose.onNodeWithText("立即播放").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithTag("detail-cast:0").assertIsFocused()
        repeat(9) { index ->
            compose.onNodeWithTag("detail-cast:$index").performKeyInput { pressKey(Key.DirectionRight) }
        }
        val director = compose.onNodeWithTag("detail-cast:9").assertIsFocused().assertIsDisplayed()
        compose.mainClock.advanceTimeBy(600)
        val before = director.fetchSemanticsNode().boundsInRoot
        director.performKeyInput { pressKey(Key.DirectionCenter) }
        compose.onNodeWithText("人物作品").assertIsDisplayed()
        return before
    }

    private fun assertReturnedDirector(before: Rect) {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(600)
        val after = compose.onNodeWithTag("detail-cast:9").assertIsFocused().assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot
        assertEquals("Horizontal cast viewport is preserved", before.left, after.left, 1f)
        assertEquals("Vertical detail viewport is preserved", before.top, after.top, 1f)
        // There are two credits for this same person; restoring the first one is wrong.
        compose.onNodeWithText("导演", useUnmergedTree = true).assertIsDisplayed()
        assertTrue("The restored card remains fully visible", after.top >= 0 && after.bottom <= 540f)
    }

    private fun mount(restoration: StateRestorationTester? = null, detailLifecycleOwner: LifecycleOwner? = null) {
        repository = object : MediaRepository by NoopMediaRepository {
            override suspend fun detail(itemId: String): NovumResult<MediaDetail> =
                nextDetail?.await() ?: NovumResult.Success(movie(cast))
        }
        viewModel = newViewModel()
        val content: @androidx.compose.runtime.Composable () -> Unit = {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                NovumTheme {
                    Box(Modifier.requiredSize(960.dp, 540.dp).background(NovumPalette.Ink)) {
                        navController = rememberNavController()
                        NavHost(navController, startDestination = "detail") {
                            composable("detail") {
                                CompositionLocalProvider(LocalLifecycleOwner provides (detailLifecycleOwner ?: LocalLifecycleOwner.current)) {
                                    DetailScreen(
                                        onBack = { navController.popBackStack() }, onPlay = { _, _, _ -> },
                                        onOpenPerson = { id, _ -> openedPerson = id; navController.navigate("person") },
                                        viewModel = viewModel,
                                    )
                                }
                            }
                            composable("person") {
                                Button(onClick = { navController.popBackStack() }) { Text("人物作品") }
                            }
                        }
                    }
                }
            }
        }
        if (restoration != null) restoration.setContent(content) else compose.setContent(content)
        compose.waitForIdle()
    }

    private fun newViewModel() = DetailViewModel(
            repository = repository, toast = RecordingToastSink(), settings = FakeSettingsRepository(),
            playbackPrefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined),
            logger = NoopNovumLogger, appContext = ApplicationProvider.getApplicationContext<Context>(),
            savedStateHandle = SavedStateHandle(mapOf("itemId" to "movie")),
        )

    companion object {
        private fun fixtureCast() = List(16) { index ->
            when (index) {
                8 -> CastMember("共同演员", "主演", null, "shared-person")
                9 -> CastMember("共同演员", "导演", null, "shared-person")
                else -> CastMember("演员$index", "配角$index", null, "person-$index")
            }
        }

        private fun movie(cast: List<CastMember>) = MediaDetail(
            id = "movie", title = "返回焦点测试", type = "Movie", year = null, rating = null,
            officialRating = null, runtimeMinutes = 100, overview = "从人物作品返回演职员原位置。",
            genres = emptyList(), posterUrl = null, backdropUrl = null, isFavorite = false,
            played = false, resumePositionMs = 0L, childCount = null, premiereDate = null,
            status = null, cast = cast, studios = emptyList(),
        )
    }
}
