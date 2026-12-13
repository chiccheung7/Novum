package com.novum.tv.ui.screen.search

import android.app.Activity
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.core.app.ActivityOptionsCompat
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.test.core.app.ApplicationProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.novum.tv.data.search.SearchHistoryStore
import com.novum.tv.testing.NoopMediaRepository
import com.novum.tv.ui.screen.grid.GridViewModel
import com.novum.tv.ui.theme.NovumTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land-mdpi")
class SearchVoiceTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private var retainedQuery = ""

    @Test
    fun unavailableDeviceKeepsTheKeyboardAndScopePath() {
        showSearch()
        compose.onNodeWithTag("search-voice-button").assertDoesNotExist()
        compose.onNode(hasSetTextAction()).assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithTag("search-category-button").assertIsFocused()
        compose.runOnIdle { assertEquals("原关键词", retainedQuery) }
    }

    @Test
    fun recognizedPhraseReplacesTheFieldAndReturnsEditableFocus() {
        installTestSpeechRecognizer(context)
        val registry = SpeechTestRegistry()
        showSearch(registry)
        startVoice()
        compose.runOnIdle {
            assertEquals(RecognizerIntent.ACTION_RECOGNIZE_SPEECH, registry.launched?.action)
            registry.complete(Activity.RESULT_OK, "  流浪地球  ")
        }
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).assertIsFocused().assertTextEquals("流浪地球")
            .performTextInput("2")
        compose.runOnIdle { assertEquals("流浪地球2", retainedQuery) }
    }

    @Test
    fun cancelAndEmptyResultsKeepTheExistingQueryAndReturnToVoice() {
        installTestSpeechRecognizer(context)
        val registry = SpeechTestRegistry()
        showSearch(registry)
        startVoice()
        compose.runOnIdle { registry.complete(Activity.RESULT_CANCELED, "不能覆盖旧查询") }
        compose.waitForIdle()
        compose.onNodeWithTag("search-voice-button").assertIsFocused()
        compose.onNode(hasSetTextAction()).assertTextEquals("原关键词")
        startVoice()
        compose.runOnIdle { registry.complete(Activity.RESULT_OK, " ") }
        compose.waitForIdle()
        compose.onNodeWithTag("search-voice-button").assertIsFocused()
        compose.onNodeWithText("未识别到内容，请重试或使用键盘输入").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).assertTextEquals("原关键词")
        compose.runOnIdle { assertEquals("原关键词", retainedQuery) }
    }

    @Test
    fun disappearingProviderDoesNotCrashOrEraseInput() {
        installTestSpeechRecognizer(context)
        val registry = SpeechTestRegistry(failToLaunch = true)
        showSearch(registry)
        startVoice()
        compose.onNodeWithTag("search-voice-button").assertDoesNotExist()
        compose.onNode(hasSetTextAction()).assertIsFocused().assertTextEquals("原关键词")
        compose.onNodeWithText("语音暂不可用，请使用键盘输入").assertIsDisplayed()
        compose.runOnIdle { assertNull(registry.launched); assertEquals("原关键词", retainedQuery) }
    }

    @Test
    fun resumingWithoutAProviderResultReenablesTheAction() {
        installTestSpeechRecognizer(context)
        val registry = SpeechTestRegistry()
        val lifecycleOwner = object : LifecycleOwner {
            val lifecycleRegistry = LifecycleRegistry.createUnsafe(this)
            override val lifecycle: Lifecycle get() = lifecycleRegistry
        }
        lifecycleOwner.lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        showSearch(registry, lifecycleOwner)
        startVoice()
        compose.onNodeWithTag("search-voice-button").assertIsNotEnabled()
        compose.runOnIdle {
            lifecycleOwner.lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            lifecycleOwner.lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        compose.waitForIdle()
        compose.onNodeWithTag("search-voice-button").assertIsEnabled().assertIsFocused()
        compose.onNode(hasSetTextAction()).assertTextEquals("原关键词")
    }

    private fun showSearch(registry: SpeechTestRegistry = SpeechTestRegistry(), lifecycleOwner: LifecycleOwner? = null) {
        retainedQuery = "原关键词"
        val dataStore = object : DataStore<Preferences> {
            override val data = MutableStateFlow<Preferences>(emptyPreferences())
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
                transform(data.value).also { data.value = it }
        }
        val history = SearchHistoryViewModel(SearchHistoryStore(dataStore))
        val grid = GridViewModel(NoopMediaRepository)
        val owner = object : ActivityResultRegistryOwner { override val activityResultRegistry = registry }
        compose.setContent {
            CompositionLocalProvider(
                LocalActivityResultRegistryOwner provides owner,
                LocalLifecycleOwner provides (lifecycleOwner ?: LocalLifecycleOwner.current),
            ) {
                NovumTheme {
                    SearchScreen(
                        onOpenDetail = {}, onBack = {}, viewModel = grid, historyViewModel = history,
                        initialQuery = retainedQuery,
                        onSearchStateChanged = { query, _ -> retainedQuery = query },
                    )
                }
            }
        }
    }

    private fun startVoice() {
        compose.onNodeWithTag("search-voice-button")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionCenter) }
        compose.waitForIdle()
    }

    private inner class SpeechTestRegistry(private val failToLaunch: Boolean = false) : ActivityResultRegistry() {
        private var pendingCode = 0
        var launched: Intent? = null
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
            if (failToLaunch) throw ActivityNotFoundException()
            pendingCode = requestCode
            launched = contract.createIntent(context, input)
        }

        fun complete(resultCode: Int, query: String) {
            dispatchResult(pendingCode, resultCode, Intent().putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, arrayListOf(query)))
        }
    }
}
