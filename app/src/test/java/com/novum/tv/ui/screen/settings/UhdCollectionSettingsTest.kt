package com.novum.tv.ui.screen.settings

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.semantics.SemanticsActions
import androidx.lifecycle.viewModelScope
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.remote.uhd.UhdNowClient
import com.novum.tv.data.repository.UhdFeaturesRepository
import com.novum.tv.data.repository.UhdLibraryModeStore
import com.novum.tv.data.session.ServiceKind
import com.novum.tv.data.session.Session
import com.novum.tv.ui.theme.NovumTheme
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
class UhdCollectionSettingsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun collectionControlsPrecedeRefreshWithoutRedundantSyncHint() = withSettings { _, _, _, _ ->
        compose.onNodeWithContentDescription("首页栏目排序")
            .performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()

        val collectionTop = compose.onNodeWithText("Collection A")
            .fetchSemanticsNode().boundsInRoot.top
        val refreshBottom = compose.onNodeWithText("刷新栏目")
            .fetchSemanticsNode().boundsInRoot.bottom
        assertTrue("Collection controls should come before refresh", collectionTop < refreshBottom)
        compose.onNodeWithText("保存会同步此账号在其他设备上的集合显示与顺序。").assertDoesNotExist()
    }

    @Test
    fun movesFollowTheSameCollectionAcrossEndpointsAndVisibilityChanges() = withSettings { model, _, _, fixture ->
        compose.onNodeWithContentDescription("首页栏目排序").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithContentDescription("上移Collection A").assertIsNotEnabled()
        val toggle = compose.onNodeWithContentDescription("Collection B")
        val up = compose.onNodeWithContentDescription("上移Collection B")
        val down = compose.onNodeWithContentDescription("下移Collection B")
        down.assertIsNotEnabled()
        toggle.assertIsOn().performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionLeft) }
        up.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.waitForIdle()
        up.assertIsNotEnabled()
        down.assertIsFocused()
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf("b", "a"), model.state.value.selected) }
        down.performKeyInput { pressKey(Key.DirectionRight) }
        toggle.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.waitForIdle()
        toggle.assertIsOff().assertIsFocused()
        up.assertIsNotEnabled()
        down.assertIsNotEnabled()
        compose.onNodeWithContentDescription("下移Collection A").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(listOf("a"), model.state.value.selected) }
        toggle.performKeyInput { pressKey(Key.DirectionCenter) }
        compose.waitForIdle()
        toggle.assertIsOn().assertIsFocused()
        compose.runOnIdle {
            assertEquals(listOf("a", "b"), model.state.value.selected)
            assertEquals(0, fixture.saves.get())
        }
    }

    @Test
    fun downButtonReordersAndSavePersistsTheConfirmedOrder() = withSettings { model, _, notifications, fixture ->
        compose.onNodeWithContentDescription("首页栏目排序").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithContentDescription("下移Collection A").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        compose.onNodeWithContentDescription("上移Collection A").assertIsFocused()
        compose.onNodeWithText("保存到 UHDNow 账户").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNode(hasText("保存") and hasAnyAncestor(isDialog())).performSemanticsAction(SemanticsActions.OnClick)
        awaitSaved(model)
        compose.runOnIdle {
            assertEquals(1, notifications.get())
            assertEquals(1, fixture.saves.get())
            model.load()
        }
        awaitLoaded(model)
        compose.runOnIdle { assertEquals(listOf("b", "a"), model.state.value.selected) }
    }

    @Test
    fun eachSaveNotifiesOnceAcrossSectionRemovalAndReentry() = withSettings { model, mounted, notifications, fixture ->
        saveWithoutSecondCollection(model)
        compose.runOnIdle {
            assertEquals(1, notifications.get())
            assertTrue("The success notice remains after notifying the parent", model.state.value.saved)
        }

        showSection(mounted, false)
        showSection(mounted, true)
        compose.runOnIdle { assertEquals("A saved notice must not replay as a new change", 1, notifications.get()) }

        compose.runOnIdle {
            model.setPosition("b", 1)
            model.save()
        }
        awaitSaved(model)
        compose.runOnIdle {
            assertEquals(2, fixture.saves.get())
            assertEquals("A later successful save still notifies", 2, notifications.get())
            assertTrue(model.state.value.saved)
        }
    }

    @Test
    fun editingBeforeReentryCannotDropAnUnobservedSaveNotification() = withSettings { model, mounted, notifications, _ ->
        showSection(mounted, false)
        saveWithoutSecondCollection(model)
        compose.runOnIdle {
            assertEquals(0, notifications.get())
            model.setPosition("a", null)
        }
        showSection(mounted, true)
        compose.runOnIdle {
            assertEquals(1, notifications.get())
            assertTrue(model.state.value.changed)
        }
    }

    @Test
    fun refreshingBeforeReentryCannotDropAnUnobservedSaveNotification() = withSettings { model, mounted, notifications, _ ->
        showSection(mounted, false)
        saveWithoutSecondCollection(model)
        compose.runOnIdle {
            assertEquals(0, notifications.get())
            model.load()
        }
        awaitLoaded(model)
        showSection(mounted, true)
        compose.runOnIdle { assertEquals(1, notifications.get()) }
    }

    private fun saveWithoutSecondCollection(model: UhdLibraryViewModel) {
        compose.runOnIdle {
            model.setPosition("b", null)
            model.save()
        }
        awaitSaved(model)
    }

    private fun awaitSaved(model: UhdLibraryViewModel) {
        compose.waitUntil(5_000) {
            compose.runOnIdle {
                assertNull(model.state.value.error)
                !model.state.value.loading && model.state.value.saved
            }
        }
        compose.waitForIdle()
    }

    private fun awaitLoaded(model: UhdLibraryViewModel) {
        compose.waitUntil(5_000) {
            compose.runOnIdle {
                assertNull(model.state.value.error)
                !model.state.value.loading && model.state.value.source != null
            }
        }
    }

    private fun showSection(mounted: MutableState<Boolean>, show: Boolean) {
        compose.runOnIdle { mounted.value = show }
        compose.waitForIdle()
    }

    private fun withSettings(test: (UhdLibraryViewModel, MutableState<Boolean>, AtomicInteger, LibraryFixture) -> Unit) {
        val fixture = LibraryFixture()
        lateinit var model: UhdLibraryViewModel
        compose.runOnUiThread { model = UhdLibraryViewModel(fixture.repository) }
        val mounted = mutableStateOf(true)
        val notifications = AtomicInteger()
        try {
            compose.setContent {
                NovumTheme {
                    Column {
                        if (mounted.value) UhdCollectionSettings(model) { notifications.incrementAndGet() }
                    }
                }
            }
            compose.runOnIdle { model.load() }
            awaitLoaded(model)
            test(model, mounted, notifications, fixture)
        } finally {
            compose.runOnUiThread { model.viewModelScope.cancel() }
            fixture.http.dispatcher.cancelAll()
            fixture.http.connectionPool.evictAll()
        }
    }

    /** Real session, client, parser and repository; only HTTP responses are intercepted. */
    internal class LibraryFixture(
        private val collections: String = """[{"id":"a","name":"Collection A"},{"id":"b","name":"Collection B"}]""",
        initialIds: String = """["a","b"]""",
    ) {
        val saves = AtomicInteger()
        @Volatile private var displayedIds = initialIds
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            check(request.url.encodedPath.endsWith("/me/library"))
            val preferences = when (request.method) {
                "GET" -> """{"collections":$collections,"preferences":${preferences()}}"""
                "PUT" -> {
                    val buffer = Buffer()
                    requireNotNull(request.body).writeTo(buffer)
                    displayedIds = Json.parseToJsonElement(buffer.readUtf8()).jsonObject.getValue("collection_ids").toString()
                    saves.incrementAndGet()
                    preferences()
                }
                else -> error("Unexpected library request")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body("""{"ok":true,"data":$preferences}""".toResponseBody("application/json".toMediaType())).build()
        }.build()
        private val sessions = SessionHolder().apply {
            update(Session("https://library.example", "fixture-token", "user", "Fixture user", "", "device", ServiceKind.UhdNow))
        }
        private val client = UhdNowClient(Json, sessions, http)
        val repository = UhdFeaturesRepository(client, sessions, UhdLibraryModeStore(client, sessions))

        private fun preferences() = """{"mode":"normal","normal_collection_ids":$displayedIds}"""
    }
}
