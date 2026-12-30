package com.novum.tv.ui.component

import android.content.Context
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.tv.material3.Text
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.intercept.Interceptor
import coil3.request.ImageResult
import com.novum.tv.ui.theme.NovumTheme
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 横向内容行测试：标题与首屏卡片渲染。
 *
 * 焦点自动滚动依赖 `bringIntoView`，本测试只验证结构与渲染。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1920dp-h1080dp-xhdpi")
class NovumRowTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Before fun resetTimer() = NovumFastNav.resetForTests()

    @Test
    fun showsHeaderAndFirstCards() {
        composeRule.setContent {
            NovumTheme {
                NovumRow(
                    elements = listOf("第一张", "第二张", "第三张"),
                    key = { it },
                    title = "继续观看",
                    trailing = "共 3 部",
                ) { _, item ->
                    NovumCard(title = item, onClick = {})
                }
            }
        }

        composeRule.onNodeWithText("继续观看").assertIsDisplayed()
        composeRule.onNodeWithText("共 3 部").assertIsDisplayed()
        composeRule.onNodeWithText("第一张").assertIsDisplayed()
    }

    @Test
    fun changingDirectionPrefetchesTheNearestCardsOnTheNewSide() {
        lateinit var listState: LazyListState
        val resolved = mutableListOf<Int>()
        val elements = (0 until 120).toList()
        composeRule.setContent {
            NovumTheme {
                listState = rememberLazyListState()
                NovumRow(elements = elements, key = { it }, listState = listState, prefetchUrl = {
                    resolved += it
                    null
                }) { _, item ->
                    Text("item:$item", Modifier.size(220.dp, 160.dp))
                }
            }
        }
        val list = composeRule.onNode(hasScrollToIndexAction())
        for ((target, step) in listOf(40 to 1, 20 to -1, 60 to 1)) {
            composeRule.runOnIdle { resolved.clear() }
            list.performScrollToIndex(target)
            composeRule.runOnIdle {
                val visible = listState.layoutInfo.visibleItemsInfo
                val edge = if (step > 0) visible.last().index else visible.first().index
                assertEquals((1..6).map { edge + step * it }, resolved.takeLast(6))
            }
        }
    }

    @Test
    fun pixelScrollInsideTheSameWindowDoesNotResolveImageUrlsAgain() {
        val calls = AtomicInteger()
        val entries = (0..30).toList()
        val resolve: (Int) -> String? = { calls.incrementAndGet(); null }
        composeRule.setContent {
            NovumTheme {
                NovumRow(elements = entries, key = { it }, prefetchUrl = resolve) { _, item ->
                    Text("片目$item", Modifier.size(220.dp, 160.dp))
                }
            }
        }
        composeRule.waitUntil(5_000) { calls.get() >= 6 }
        val before = calls.get()
        val list = composeRule.onNode(hasScrollToIndexAction())
        list.performSemanticsAction(SemanticsActions.ScrollBy) { it(4f, 0f) }
        composeRule.waitForIdle()
        assertEquals(before, calls.get())
        list.performScrollToIndex(15)
        composeRule.waitUntil(5_000) { calls.get() > before }
    }

    @OptIn(DelicateCoilApi::class)
    @Test
    fun leavingTheRowCancelsUnfinishedPrefetchRequests() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val originalLoader = SingletonImageLoader.get(context)
        val started = AtomicInteger()
        val cancelled = AtomicInteger()
        val imageLoader = ImageLoader.Builder(context)
            .components {
                add(object : Interceptor {
                    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
                        started.incrementAndGet()
                        try {
                            awaitCancellation()
                        } finally {
                            cancelled.incrementAndGet()
                        }
                    }
                })
            }
            .build()
        SingletonImageLoader.setUnsafe(imageLoader)
        val mounted = mutableStateOf(true)
        try {
            composeRule.setContent {
                NovumTheme {
                    if (mounted.value) {
                        NovumRow(
                            elements = (0 until 40).toList(),
                            key = { it },
                            prefetchUrl = { "test://poster/$it" },
                        ) { _, item ->
                            Text("item:$item", Modifier.size(220.dp, 160.dp))
                        }
                    }
                }
            }
            composeRule.waitUntil(timeoutMillis = 5_000) { started.get() >= 2 }
            composeRule.runOnIdle { mounted.value = false }
            // waitUntil polls external work; first let Compose apply the removal.
            composeRule.waitForIdle()
            composeRule.waitUntil(timeoutMillis = 5_000) { cancelled.get() == started.get() }
        } finally {
            SingletonImageLoader.setUnsafe(originalLoader)
            imageLoader.shutdown()
        }
    }

    @OptIn(DelicateCoilApi::class)
    @Test
    fun disabledPrefetchKeepsContentUsableAndResumesOnlyTheCurrentWindow() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val original = SingletonImageLoader.get(context)
        val started = CopyOnWriteArrayList<String>()
        val cancelled = CopyOnWriteArrayList<String>()
        val resolved = CopyOnWriteArrayList<Int>()
        val enabled = mutableStateOf(false)
        val state = LazyListState()
        val loader = ImageLoader.Builder(context).components {
            add(object : Interceptor {
                override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
                    val url = chain.request.data.toString()
                    started += url
                    try { awaitCancellation() } finally { cancelled += url }
                }
            })
        }.build()
        SingletonImageLoader.setUnsafe(loader)
        try {
            composeRule.setContent {
                NovumTheme {
                    NovumRow(
                        elements = (0 until 80).toList(), key = { it }, listState = state,
                        prefetchEnabled = enabled.value,
                        prefetchUrl = { resolved += it; "test://poster/$it" },
                    ) { _, item -> Text("item:$item", Modifier.size(220.dp, 160.dp)) }
                }
            }
            composeRule.onNodeWithText("item:0").assertIsDisplayed()
            composeRule.runOnIdle {
                assertTrue(resolved.isEmpty())
                assertTrue(started.isEmpty())
                enabled.value = true
            }
            composeRule.waitForIdle()
            composeRule.waitUntil(5_000) { started.size == 2 }
            composeRule.runOnIdle { enabled.value = false }
            composeRule.waitForIdle()
            composeRule.waitUntil(5_000) { cancelled.size == started.size }
            val previousStarts = started.size
            val previousResolutions = resolved.size
            composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(30)
            composeRule.onNodeWithText("item:30").assertIsDisplayed()
            composeRule.runOnIdle {
                assertEquals(previousStarts, started.size)
                assertEquals(previousResolutions, resolved.size)
                enabled.value = true
            }
            composeRule.waitForIdle()
            composeRule.waitUntil(5_000) { started.size == previousStarts + 2 }
            composeRule.runOnIdle {
                val last = state.layoutInfo.visibleItemsInfo.last().index
                assertEquals((last + 1..last + 6).toList(), resolved.drop(previousResolutions))
                assertTrue(started.drop(previousStarts).all { it.removePrefix("test://poster/").toInt() > last })
                enabled.value = false
            }
            composeRule.waitForIdle()
            composeRule.waitUntil(5_000) { cancelled.size == started.size }
        } finally {
            SingletonImageLoader.setUnsafe(original)
            loader.shutdown()
        }
    }

    @OptIn(DelicateCoilApi::class)
    @Test
    fun ordinaryRecompositionDoesNotCancelImagePrefetch() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val originalLoader = SingletonImageLoader.get(context)
        val started = AtomicInteger()
        val cancelled = AtomicInteger()
        val imageLoader = ImageLoader.Builder(context)
            .components {
                add(object : Interceptor {
                    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
                        started.incrementAndGet()
                        try {
                            awaitCancellation()
                        } finally {
                            cancelled.incrementAndGet()
                        }
                    }
                })
            }
            .build()
        SingletonImageLoader.setUnsafe(imageLoader)
        val generation = mutableIntStateOf(0)
        val elements = (0 until 40).toList()
        try {
            composeRule.setContent {
                NovumTheme {
                    // Reading the generation in the lambda makes it a new function on recomposition.
                    val currentGeneration = generation.intValue
                    NovumRow(
                        elements = elements,
                        key = { it },
                        title = "generation:$currentGeneration",
                        prefetchUrl = {
                            check(currentGeneration >= 0)
                            "test://poster/$it"
                        },
                        prefetchSize = IntSize(100, 100),
                    ) { _, item ->
                        Text("item:$item", Modifier.size(220.dp, 160.dp))
                    }
                }
            }
            composeRule.waitUntil(timeoutMillis = 5_000) { started.get() >= 2 }
            val initial = started.get()
            composeRule.runOnIdle { generation.intValue++ }
            composeRule.onNodeWithText("generation:1").assertIsDisplayed()
            composeRule.runOnIdle {
                assertEquals(2, initial)
                assertEquals("A label/focus recomposition must keep in-flight prefetch requests alive", 0, cancelled.get())
                assertEquals(initial, started.get())
            }
        } finally {
            SingletonImageLoader.setUnsafe(originalLoader)
            imageLoader.shutdown()
        }
    }

    @OptIn(DelicateCoilApi::class)
    @Test
    fun movingThePrefetchWindowCancelsImagesLeftBehind() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val originalLoader = SingletonImageLoader.get(context)
        val active = AtomicInteger()
        val started = AtomicInteger()
        val maximum = AtomicInteger()
        val imageLoader = ImageLoader.Builder(context).components {
            add(object : Interceptor {
                override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
                    started.incrementAndGet()
                    val count = active.incrementAndGet()
                    maximum.updateAndGet { maxOf(it, count) }
                    try { awaitCancellation() } finally { active.decrementAndGet() }
                }
            })
        }.build()
        SingletonImageLoader.setUnsafe(imageLoader)
        try {
            composeRule.setContent {
                NovumTheme {
                    NovumRow(elements = (0 until 120).toList(), key = { it },
                        prefetchUrl = { "test://poster/$it" }) { _, item ->
                        Text("item:$item", Modifier.size(220.dp, 160.dp))
                    }
                }
            }
            composeRule.waitUntil(5_000) { started.get() >= 2 }
            listOf(20, 40, 60, 80).forEach { index ->
                val previous = started.get()
                composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(index)
                composeRule.waitUntil(5_000) { started.get() >= previous + 2 }
                assertTrue("Only two look-ahead images may stay in flight: ${active.get()}", active.get() <= 2)
            }
            assertEquals("Scanning a long row must not accumulate background requests", 2, maximum.get())
        } finally {
            SingletonImageLoader.setUnsafe(originalLoader)
            imageLoader.shutdown()
        }
    }
}
