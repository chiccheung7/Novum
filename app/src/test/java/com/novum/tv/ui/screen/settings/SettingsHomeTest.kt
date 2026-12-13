package com.novum.tv.ui.screen.settings

import android.app.Application
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.remote.uhd.UhdMediaId
import com.novum.tv.data.repository.MediaRepository
import com.novum.tv.data.session.Session
import com.novum.tv.data.session.ServiceKind
import com.novum.tv.data.settings.AppSettings
import com.novum.tv.model.MediaLibrary
import com.novum.tv.testing.FakeSettingsRepository
import com.novum.tv.testing.NoopAuthRepository
import com.novum.tv.testing.NoopMediaRepository
import com.novum.tv.testing.NoopNovumLogger
import com.novum.tv.testing.RecordingToastSink
import com.novum.tv.ui.theme.NovumTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
class SettingsHomeTest {
    @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()
    private var homeVisible by mutableStateOf(true)
    private var libraryRequests = 0

    @Test
    fun openingThePickerAndReenteringTheSectionReuseTheLoadedLibraryList() {
        showHomeSettings()
        composeRule.runOnIdle { assertEquals(1, libraryRequests) }
        openSourcePicker()
        composeRule.runOnIdle { assertEquals(1, libraryRequests) }
        composeRule.onNode(hasText("默认（首个库：电影）") and hasClickAction() and hasAnyAncestor(isDialog()))
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.runOnIdle { homeVisible = false }
        composeRule.runOnIdle { homeVisible = true }
        composeRule.onNodeWithText("默认（首个库：电影）").assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(1, libraryRequests) }
    }

    @Test
    fun automaticChoiceNamesTheFirstLibraryAndKeepsBothLibrariesExplicitlySelectable() {
        val settings = showHomeSettings()

        composeRule.onNodeWithText("默认（首个库：电影）").assertIsDisplayed()
        openSourcePicker()
        composeRule.onNode(hasText("默认（首个库：电影）") and hasClickAction() and hasAnyAncestor(isDialog())).assertIsSelected()
        composeRule.onNodeWithText("电影").assertIsDisplayed()
        composeRule.onNodeWithText("全库追新").assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionCenter) }

        composeRule.runOnIdle {
            assertEquals("recent", runBlocking { settings.settings.first() }.homeHeroSourceId)
        }
        composeRule.onNodeWithText("全库追新").assertIsDisplayed()
    }

    @Test
    fun resettingToAutomaticRetainsBlankPreferenceInsteadOfPinningTheFirstId() {
        val settings = showHomeSettings(sourceId = "recent")

        openSourcePicker()
        composeRule.onNode(hasText("默认（首个库：电影）") and hasClickAction() and hasAnyAncestor(isDialog()))
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionCenter) }

        composeRule.runOnIdle {
            val saved = runBlocking { settings.settings.first() }
            assertEquals("", saved.homeHeroSourceId)
            assertEquals("", saved.homeHeroSourceAccountKey)
        }
        composeRule.onNodeWithText("默认（首个库：电影）").assertIsDisplayed()
    }

    @Test
    fun anUnavailableExplicitLibraryDoesNotSilentlyDisplayTheDefault() {
        val settings = showHomeSettings(sourceId = "hidden-library")

        composeRule.onNodeWithText("当前媒体库不可用").assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals("hidden-library", runBlocking { settings.settings.first() }.homeHeroSourceId)
        }
    }

    @Test
    fun nativeAccountLibraryChoicePersistsItsNamespacedCollectionId() {
        val settings = showHomeSettings(serviceKind = ServiceKind.UhdNow)

        composeRule.onNodeWithText("默认（首个库：电影）").assertIsDisplayed()
        openSourcePicker()
        composeRule.onNodeWithText("全库追新")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionCenter) }

        composeRule.runOnIdle {
            val saved = runBlocking { settings.settings.first() }
            assertEquals(UhdMediaId.encode("collection", "recent"), saved.homeHeroSourceId)
            org.junit.Assert.assertTrue(saved.homeHeroSourceAccountKey.isNotBlank())
        }
    }

    private fun openSourcePicker() {
        // TV Material ListItem activates from D-pad Enter, rather than a touch tap.
        composeRule.onNode(hasText("推荐来源") and hasClickAction())
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionCenter) }
    }

    private fun showHomeSettings(sourceId: String = "", serviceKind: ServiceKind = ServiceKind.Emby): FakeSettingsRepository {
        val holder = SessionHolder().apply {
            update(Session("https://media.example", "test-token", "user-1", "Test user", "", "device-1", serviceKind))
        }
        val initial = AppSettings(
            homeHeroSourceId = sourceId,
            homeHeroSourceAccountKey = if (sourceId.isEmpty()) "" else holder.playbackPrefsNamespace().orEmpty(),
        )
        val settings = FakeSettingsRepository(initial)
        fun libraryId(id: String): String = if (serviceKind == ServiceKind.UhdNow) UhdMediaId.encode("collection", id) else id
        val media = object : MediaRepository by NoopMediaRepository {
            override suspend fun libraries(): NovumResult<List<MediaLibrary>> {
                libraryRequests++
                return NovumResult.Success(listOf(
                MediaLibrary(libraryId("movies"), "电影", "movies", null, null),
                MediaLibrary(libraryId("recent"), "全库追新", null, null, null),
                ))
            }
        }
        val viewModel = SettingsViewModel(
            settingsRepository = settings,
            authRepository = NoopAuthRepository,
            sessionHolder = holder,
            toast = RecordingToastSink(),
            logger = NoopNovumLogger,
            appContext = ApplicationProvider.getApplicationContext<Context>(),
            mediaRepository = media,
        )
        composeRule.setContent {
            val snapshot by settings.settings.collectAsStateWithLifecycle(initialValue = initial)
            NovumTheme { Column { if (homeVisible) HomeRecommendationSettings(snapshot, viewModel) } }
        }
        composeRule.waitForIdle()
        return settings
    }
}
