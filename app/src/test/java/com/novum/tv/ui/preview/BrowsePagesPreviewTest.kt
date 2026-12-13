package com.novum.tv.ui.preview

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.SavedStateHandle
import com.novum.tv.core.result.NovumResult
import com.novum.tv.core.state.UiState
import com.novum.tv.data.repository.MediaRepository
import com.novum.tv.data.repository.UhdCalendar
import com.novum.tv.data.repository.UhdCalendarEntry
import com.novum.tv.model.MediaItem
import com.novum.tv.model.MediaLibrary
import com.novum.tv.model.MediaPage
import com.novum.tv.testing.NoopMediaRepository
import com.novum.tv.testing.RepoPaths
import com.novum.tv.ui.component.LocalNovumTabNavigation
import com.novum.tv.ui.component.NovumNavTab
import com.novum.tv.ui.component.NovumNavigationDrawer
import com.novum.tv.ui.component.NovumNavigationRailWidth
import com.novum.tv.ui.component.NovumTabNavigationState
import com.novum.tv.ui.component.novumTabContentFocus
import com.novum.tv.ui.screen.calendar.CalendarContent
import com.novum.tv.ui.screen.favorites.FavoritesScreen
import com.novum.tv.ui.screen.grid.GridScreen
import com.novum.tv.ui.screen.grid.GridViewModel
import com.novum.tv.ui.screen.libraries.LibrariesScreen
import com.novum.tv.ui.screen.libraries.LibrariesViewModel
import com.novum.tv.ui.screen.person.PersonScreen
import com.novum.tv.ui.screen.person.PersonViewModel
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumTheme
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Current production pages, rendered offline; no network images or alternate designs. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BrowsePagesPreviewTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun renderLibraries() = render(Scene.Libraries)
    @Test fun renderGrid() = render(Scene.Grid)
    @Test fun renderFavorites() = render(Scene.Favorites)
    @Test fun renderPerson() = render(Scene.Person)
    @Test fun renderCalendar() = render(Scene.Calendar)

    private fun render(scene: Scene) {
        val repository = offlineRepository()
        val libraries = LibrariesViewModel(repository)
        val grid = GridViewModel(repository)
        val person = PersonViewModel(repository,
            SavedStateHandle(mapOf("personId" to "preview-person", "personName" to "林远 · 作品")))
        compose.activityRule.scenario.onActivity { activity ->
            activity.enableEdgeToEdge()
            WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                .hide(WindowInsetsCompat.Type.systemBars())
        }
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale = 1f)) {
                NovumTheme {
                    Box(Modifier.requiredSize(1280.dp, 720.dp).background(NovumPalette.Ink)) {
                        ProductionBrowseShell(scene) { pageModifier ->
                            when (scene) {
                                Scene.Libraries -> LibrariesScreen({ _, _ -> }, {}, pageModifier, libraries)
                                Scene.Grid -> GridScreen("preview-films", "华语电影", {}, {}, pageModifier, grid)
                                Scene.Favorites -> FavoritesScreen({}, {}, pageModifier, grid)
                                Scene.Person -> PersonScreen("林远 · 作品", {}, {}, pageModifier, person)
                                Scene.Calendar -> CalendarContent(
                                    selected = 7, state = UiState.Success(calendar), available = true,
                                    onSelectDay = {}, onRetry = {}, onOpenDetail = {}, onBack = {},
                                    modifier = pageModifier,
                                )
                            }
                        }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        shadowOf(Looper.getMainLooper()).idleFor(32, TimeUnit.MILLISECONDS)
        when (scene) {
            Scene.Libraries -> compose.onNodeWithContentDescription("华语电影").assertIsDisplayed()
            Scene.Grid -> {
                compose.onNodeWithText("华语电影").assertIsDisplayed()
                compose.onNodeWithContentDescription(titles.first()).assertIsDisplayed()
            }
            Scene.Favorites -> compose.onNodeWithContentDescription(titles[1]).assertIsDisplayed()
            Scene.Person -> {
                compose.onNodeWithText("林远 · 作品").assertIsDisplayed()
                compose.onNodeWithContentDescription(titles[2]).assertIsDisplayed()
            }
            Scene.Calendar -> {
                compose.onNodeWithText("周日").assertIsDisplayed()
                compose.onNodeWithContentDescription("城市漫游记").assertIsDisplayed()
            }
        }
        val output = RepoPaths.root.resolve("app/build/reports/ui-preview").apply { mkdirs() }
        var screenshot: Bitmap? = null
        compose.activityRule.scenario.onActivity { activity ->
            val view = activity.window.decorView
            assertEquals(1280, view.width)
            assertEquals(720, view.height)
            screenshot = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888).also {
                view.invalidate()
                view.draw(Canvas(it))
            }
        }
        val file = output.resolve("current-${scene.id}.png")
        file.outputStream().use { stream ->
            assertTrue(requireNotNull(screenshot).compress(Bitmap.CompressFormat.PNG, 100, stream))
        }
        assertTrue(file.length() > 0)
        val hotspots = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().mapNotNull { node ->
            val rect = node.boundsInRoot
            if (rect.width <= 0 || rect.height <= 0 || rect.right <= 0 || rect.bottom <= 0 ||
                rect.left >= 1280 || rect.top >= 720) return@mapNotNull null
            val description = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            val text = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
            val label = (description + text).distinct().joinToString(" · ")
            buildJsonObject {
                put("label", label)
                put("target", hotspotTarget(scene, label))
                put("x", rect.left.coerceAtLeast(0f))
                put("y", rect.top.coerceAtLeast(0f))
                put("width", rect.right.coerceAtMost(1280f) - rect.left.coerceAtLeast(0f))
                put("height", rect.bottom.coerceAtMost(720f) - rect.top.coerceAtLeast(0f))
            }
        }
        val metadata = buildJsonObject {
            put("page", scene.id)
            put("image", file.name)
            put("width", 1280)
            put("height", 720)
            put("source", scene.source)
            put("state", "success-with-content")
            put("dataNote", "离线虚构示例数据；所有 imageUrl 为 null，海报为生产组件真实占位，无网络请求。")
            put("navigation", if (scene.rootTab != null) "production closed 80dp navigation rail" else "production subpage without rail")
            put("backTarget", if (scene == Scene.Person) "detail" else if (scene == Scene.Grid) "libraries" else "home")
            put("hotspots", buildJsonArray { hotspots.forEach { add(it) } })
        }
        output.resolve("current-${scene.id}.hotspots.json").writeText(metadata.toString())
        println("UI_PREVIEW ${file.absolutePath}")
    }

    @Composable
    private fun ProductionBrowseShell(scene: Scene, content: @Composable (Modifier) -> Unit) {
        val isRoot = scene.rootTab != null
        val navigation = remember {
            NovumTabNavigationState().apply {
                modalDrawer = true
                active = isRoot
                headerAvailable = isRoot
            }
        }
        CompositionLocalProvider(LocalNovumTabNavigation provides navigation) {
            NovumNavigationDrawer(
                current = scene.rootTab ?: NovumNavTab.Libraries,
                enabled = isRoot, navigation = navigation, onNavigate = {},
                showCalendar = true, showWatchParty = true,
            ) {
                content(if (isRoot) Modifier.fillMaxSize().padding(start = NovumNavigationRailWidth)
                    .novumTabContentFocus() else Modifier.fillMaxSize())
            }
        }
    }

    private fun offlineRepository() = object : MediaRepository by NoopMediaRepository {
        override fun supportsFavoriteSorting() = true
        override suspend fun libraries(): NovumResult<List<MediaLibrary>> = NovumResult.Success(listOf(
            MediaLibrary("preview-films", "华语电影", "movies", 128, null),
            MediaLibrary("preview-series", "剧集精选", "tvshows", 64, null),
            MediaLibrary("preview-documentary", "纪录世界", "movies", 36, null),
            MediaLibrary("preview-animation", "动画片场", "movies", 52, null),
            MediaLibrary("preview-classics", "光影经典", "movies", 96, null),
            MediaLibrary("preview-theatre", "短篇剧场", "tvshows", 24, null),
        ))
        override suspend fun items(parentId: String?, startIndex: Int, limit: Int, sortBy: String,
            ascending: Boolean, filters: String?, searchTerm: String?, includeItemTypes: String?): NovumResult<MediaPage> {
            val entries = if (filters == "IsFavorite") movies.drop(1).take(8) else movies
            return NovumResult.Success(MediaPage(entries.drop(startIndex).take(limit), entries.size, hasMore = false))
        }
        override suspend fun personWorks(personId: String): NovumResult<List<MediaItem>> =
            NovumResult.Success(movies.drop(2).take(7))
    }

    private fun hotspotTarget(scene: Scene, label: String): String = when {
        label == "首页" -> "home"
        label == "媒体库" -> "libraries"
        label == "收藏" -> "favorites"
        label == "日历" -> "calendar"
        label == "同播" -> "watchparty"
        label == "搜索" -> "search"
        label == "设置" -> "settings"
        label.startsWith("周") -> "calendar"
        label.startsWith("年份") || label.startsWith("片名") || label.startsWith("评分") -> "sort"
        scene == Scene.Libraries -> "grid"
        else -> "detail"
    }

    private enum class Scene(val id: String, val rootTab: NovumNavTab?, val source: String) {
        Libraries("libraries", NovumNavTab.Libraries, "LibrariesScreen + LibrariesViewModel + offline MediaRepository"),
        Grid("grid", null, "GridScreen + GridViewModel + offline MediaRepository"),
        Favorites("favorites", NovumNavTab.Favorites, "FavoritesScreen + GridViewModel + offline MediaRepository"),
        Person("person", null, "PersonScreen + PersonViewModel + offline MediaRepository"),
        Calendar("calendar", NovumNavTab.Calendar, "CalendarContent production rendering body + offline UiState.Success<UhdCalendar>"),
    }

    private val titles = listOf("星海来信", "远山之旅", "雨后的城市", "第二次出发", "四季之间", "明日航线",
        "岸边的风", "灯火归途", "夏日回声", "山谷慢车", "深蓝时刻", "云端旅人")
    private val movies = titles.mapIndexed { index, title -> MediaItem(
        id = "preview-movie-$index", title = title, type = "Movie", year = 2026 - index % 5,
        rating = 8.8f - index % 6 * .2f, imageUrl = null, subtitle = "${2026 - index % 5} · 剧情",
    ) }
    private val calendar = UhdCalendar((1..7).associateWith { 6L }, listOf(
        "城市漫游记", "山海之间", "沿途有光", "南风信笺", "街角咖啡馆", "漫长的周末",
    ).mapIndexed { index, title -> UhdCalendarEntry(MediaItem(
        id = "preview-series-$index", title = title, type = "Series", year = 2026, rating = 8.2f + index % 3 * .2f,
        imageUrl = null, subtitle = "2026-12-13 · 更新至第${index + 3}集",
    ), "2026-12-13", estimated = false) })
}
