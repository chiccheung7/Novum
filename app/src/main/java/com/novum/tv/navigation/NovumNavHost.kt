package com.novum.tv.navigation

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.activity.compose.BackHandler
import com.novum.tv.ui.component.NovumNavigationDrawer
import com.novum.tv.ui.component.NovumNavigationRailWidth
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.lifecycle.Lifecycle
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.padding
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation.compose.currentBackStackEntryAsState
import com.novum.tv.ui.component.LocalNovumTabNavigation
import com.novum.tv.ui.component.NovumTabNavigationState
import com.novum.tv.ui.component.novumTabContentFocus
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.novum.tv.ui.component.NovumNavTab
import com.novum.tv.ui.screen.detail.DetailScreen
import com.novum.tv.ui.screen.favorites.FavoritesScreen
import com.novum.tv.ui.screen.grid.GridScreen
import com.novum.tv.ui.screen.home.HomeScreen
import com.novum.tv.ui.screen.libraries.LibrariesScreen
import com.novum.tv.ui.screen.login.LoginScreen
import com.novum.tv.ui.screen.person.PersonScreen
import com.novum.tv.ui.screen.player.PlayerScreen
import com.novum.tv.ui.screen.search.SearchScreen
import com.novum.tv.ui.screen.search.SearchCategory
import com.novum.tv.ui.screen.settings.SettingsScreen
import com.novum.tv.ui.screen.calendar.CalendarScreen
import com.novum.tv.ui.screen.watchparty.WatchPartyScreen

/**
 * 应用的唯一导航图。
 *
 * 路由约定：
 * - 页面通过 lambda 回调通信，不把 NavController 传进 Screen。
 * - 详情页返回到实际来源页，弹窗由页面自行处理 BackHandler 优先级。
 * - 页签跳转使用 popUpTo(HomeRoute)+launchSingleTop；当前页签点击由组件守卫为 no-op。
 *
 * 详情目的地采用缩放淡入：进入时 0.94 → 1，返回时对称缩小淡出；其他目的地使用默认淡入。
 * 缩放仅作用于绘制，不改变布局和焦点，时长由 DETAIL_TRANSITION_MS 控制。
 *
 * @param navController 可注入的导航控制器，测试时可替换。
 * @param modifier 作用于 NavHost 的修饰符。
 */
@Composable
fun NovumNavHost(
    modifier: Modifier = Modifier,
    startDestination: Any = HomeRoute,
    navController: NavHostController = rememberNavController(),
    navigationViewModel: NovumNavigationViewModel = hiltViewModel(),
) {
    // Keep only the user's search inputs when the destination is popped. The
    // SearchScreen/ViewModel are recreated on return, so results load afresh.
    var retainedSearchQuery by rememberSaveable { mutableStateOf("") }
    var retainedSearchCategory by rememberSaveable { mutableStateOf(SearchCategory.All) }

    val currentEntry by navController.currentBackStackEntryAsState()
    // collectAsState retains its previous value when only its Flow changes.
    // Key the collection to the destination so a popped detail's RESUMED state
    // cannot briefly reveal the returning root's rail during its transition.
    val currentLifecycleState = currentEntry?.let { entry ->
        key(entry.id) {
            val state by entry.lifecycle.currentStateFlow.collectAsState()
            state
        }
    } ?: Lifecycle.State.INITIALIZED
    val currentTab = currentEntry?.destination?.tabIndex()?.let { NovumNavTab.entries[it] }
    var lastTab by rememberSaveable { mutableStateOf(NovumNavTab.Home) }
    val tabNavigation = remember { NovumTabNavigationState().apply { modalDrawer = true } }
    val hasBrowseNavigation = currentEntry?.destination?.showsBrowseNavigation() == true &&
        !tabNavigation.hasSubpage(currentEntry)
    val showBrowseNavigation = hasBrowseNavigation && shouldShowBrowseHeader(
        retainingHeader = tabNavigation.retainHeaderFocus,
        destinationState = currentLifecycleState,
    )
    SideEffect {
        tabNavigation.active = hasBrowseNavigation
        tabNavigation.headerAvailable = showBrowseNavigation
        tabNavigation.scrollOwner = currentEntry
        if (!hasBrowseNavigation) {
            tabNavigation.retainHeaderFocus = false
            tabNavigation.drawerOpen = false
            tabNavigation.headerFocused = false
        }
    }
    LaunchedEffect(currentTab) { if (currentTab != null) lastTab = currentTab }
    val navigateTab: (NovumNavTab) -> Unit = navController::navigateBrowseTab

    // Keep one host for incoming and outgoing destinations. Removing this local
    // during Home's exit used to recreate its standalone row and focus graph.
    CompositionLocalProvider(LocalNovumTabNavigation provides tabNavigation) {
    NovumNavigationDrawer(
        current = currentTab ?: lastTab,
        enabled = showBrowseNavigation,
        navigation = tabNavigation,
        onNavigate = navigateTab,
        showCalendar = navigationViewModel.nativeFeaturesAvailable,
        showWatchParty = navigationViewModel.nativeFeaturesAvailable,
        modifier = modifier,
    ) {
    NavHost(
        navController = navController,
        startDestination = startDestination,
        modifier = Modifier.fillMaxSize(),
    ) {
        composable<LoginRoute> {
            val loginDestinationId = navController.currentBackStackEntry?.destination?.id
            LoginScreen(
                reauthenticate = it.toRoute<LoginRoute>().reauthenticate,
                onLoggedIn = {
                    navController.navigate(HomeRoute) {
                        // 登录成功后把登录页从回退栈移除，避免返回键回到登录
                        if (loginDestinationId != null) {
                            popUpTo(loginDestinationId) { inclusive = true }
                        }
                        launchSingleTop = true
                    }
                },
            )
        }
        composable<HomeRoute>(
            enterTransition = { tabEnterTransition(this) },
            exitTransition = { tabExitTransition(this) },
            popEnterTransition = { tabEnterTransition(this) },
            popExitTransition = { tabExitTransition(this) },
        ) {
            HomeScreen(
                modifier = Modifier.browsePageModifier(it, tabNavigation),
                onOpenDetail = { itemId -> navController.navigate(DetailRoute(itemId)) },
                // 继续观看行剧集卡：直达详情页的集级语境。
                onOpenSeriesResume = { seriesId ->
                    navController.navigate(DetailRoute(seriesId, focusCurrentEpisode = true))
                },
                // Hero「播放」CTA：电影/已解析的分集直接起播，null 起点沿用续播规则。
                onPlay = { itemId ->
                    navController.navigate(PlayerRoute(itemId)) { launchSingleTop = true }
                },
                onNavigateTab = navigateTab,
                onOpenLibrary = { id, name -> navController.navigate(GridRoute(id, name)) },
                onReauthenticate = {
                    retainedSearchQuery = ""
                    retainedSearchCategory = SearchCategory.All
                    navController.resetForAuthentication(reauthenticate = true)
                },
            )
        }
        composable<LibrariesRoute>(
            enterTransition = { tabEnterTransition(this) },
            exitTransition = { tabExitTransition(this) },
            popEnterTransition = { tabEnterTransition(this) },
            popExitTransition = { tabExitTransition(this) },
        ) {
            LibrariesScreen(
                modifier = Modifier.browsePageModifier(it, tabNavigation),
                onOpenLibrary = { id, name -> navController.navigate(GridRoute(id, name)) },
                onBack = { navController.popBackStack() },
            )
        }
        composable<CalendarRoute>(
            enterTransition = { tabEnterTransition(this) },
            exitTransition = { tabExitTransition(this) },
            popEnterTransition = { tabEnterTransition(this) },
            popExitTransition = { tabExitTransition(this) },
        ) {
            CalendarScreen(
                modifier = Modifier.browsePageModifier(it, tabNavigation),
                onOpenDetail = { navController.navigate(DetailRoute(it)) },
                onBack = { navController.popBackStack() },
            )
        }
        composable<WatchPartyRoute>(
            enterTransition = { tabEnterTransition(this) },
            exitTransition = { tabExitTransition(this) },
            popEnterTransition = { tabEnterTransition(this) },
            popExitTransition = { tabExitTransition(this) },
        ) {
            WatchPartyScreen(
                modifier = Modifier.browsePageModifier(it, tabNavigation),
                onBack = { navController.popBackStack() },
                onOpenMedia = { itemId, assetId, positionMs ->
                    navController.navigate(PlayerRoute(itemId, positionMs, assetId)) {
                        popUpTo<WatchPartyRoute> { inclusive = true }
                        launchSingleTop = true
                    }
                },
            )
        }
        // 详情页进入时缩放淡入，返回时对称缩小淡出；其余方向使用默认淡入淡出。
        composable<DetailRoute>(
            enterTransition = {
                fadeIn(tween(DETAIL_TRANSITION_MS, easing = FastOutSlowInEasing)) +
                    scaleIn(
                        initialScale = DETAIL_ENTER_SCALE,
                        animationSpec = tween(DETAIL_TRANSITION_MS, easing = FastOutSlowInEasing),
                    )
            },
            popExitTransition = {
                fadeOut(tween(DETAIL_TRANSITION_MS, easing = FastOutSlowInEasing)) +
                    scaleOut(
                        targetScale = DETAIL_ENTER_SCALE,
                        animationSpec = tween(DETAIL_TRANSITION_MS, easing = FastOutSlowInEasing),
                    )
            },
        ) {
            DetailScreen(
                onBack = { navController.popBackStack() },
                onPlay = { itemId, startPositionMs, mediaSourceId ->
                    navController.navigate(PlayerRoute(itemId, startPositionMs, mediaSourceId))
                },
                // 演职员头像：人物作品页
                onOpenPerson = { personId, personName ->
                    navController.navigate(PersonRoute(personId, personName))
                },
            )
        }
        composable<PersonRoute> { backStackEntry ->
            val route: PersonRoute = backStackEntry.toRoute()
            PersonScreen(
                personName = route.personName,
                onOpenDetail = { itemId -> navController.navigate(DetailRoute(itemId)) },
                onBack = { navController.popBackStack() },
            )
        }
        composable<PlayerRoute> {
            PlayerScreen(
                onBack = { navController.popBackStack() },
                onOpenEpisode = { itemId, mediaSourceId, _ ->
                    // 上一集/下一集/抽屉选集：替换当前播放页而不是叠加——否则退出
                    // 播放要按 N 次返回才能回详情页（每次 Back 都回到上一集的播放页）。
                    // mediaSourceId 非空 = 抽屉「每次询问」里选定的本次播放版本；
                    // finished 只给播放页收尾上报用（是否已看完），导航侧无关
                    val currentPlayerId = navController.currentBackStackEntry?.destination?.id
                    navController.navigate(PlayerRoute(itemId, mediaSourceId = mediaSourceId)) {
                        if (currentPlayerId != null) {
                            popUpTo(currentPlayerId) { inclusive = true }
                        }
                        launchSingleTop = true
                    }
                },
            )
        }
        composable<FavoritesRoute>(
            enterTransition = { tabEnterTransition(this) },
            exitTransition = { tabExitTransition(this) },
            popEnterTransition = { tabEnterTransition(this) },
            popExitTransition = { tabExitTransition(this) },
        ) {
            FavoritesScreen(
                modifier = Modifier.browsePageModifier(it, tabNavigation),
                onOpenDetail = { itemId -> navController.navigate(DetailRoute(itemId)) },
                onBack = { navController.popBackStack() },
            )
        }
        composable<SearchRoute>(
            enterTransition = { tabEnterTransition(this) },
            exitTransition = { tabExitTransition(this) },
            popEnterTransition = { tabEnterTransition(this) },
            popExitTransition = { tabExitTransition(this) },
        ) {
            SearchScreen(
                modifier = Modifier.browsePageModifier(it, tabNavigation),
                onOpenDetail = { itemId -> navController.navigate(DetailRoute(itemId)) },
                onBack = { navController.popBackStack() },
                initialQuery = retainedSearchQuery,
                initialCategory = retainedSearchCategory,
                onSearchStateChanged = { query, category ->
                    retainedSearchQuery = query
                    retainedSearchCategory = category
                },
            )
        }
        composable<GridRoute> { backStackEntry ->
            val route: GridRoute = backStackEntry.toRoute()
            GridScreen(
                libraryId = route.parentId,
                title = route.title,
                onOpenDetail = { itemId -> navController.navigate(DetailRoute(itemId)) },
                onBack = { navController.popBackStack() },
            )
        }
        composable<SettingsRoute>(
            enterTransition = { tabEnterTransition(this) },
            exitTransition = { tabExitTransition(this) },
            popEnterTransition = { tabEnterTransition(this) },
            popExitTransition = { tabExitTransition(this) },
        ) {
            SettingsScreen(
                modifier = Modifier.browsePageModifier(it, tabNavigation),
                onBack = { navController.popBackStack() },
                onLoggedOut = {
                    retainedSearchQuery = ""
                    retainedSearchCategory = SearchCategory.All
                    navController.resetForAuthentication()
                },
            )
        }
    }
    // Registered after page BackHandlers: the modal navigation owns Back while open.
    BackHandler(enabled = showBrowseNavigation && tabNavigation.drawerOpen) { tabNavigation.closeDrawer() }
    }
    }
}

/** Each root keeps its own rail space while incoming/outgoing pages animate independently. */
@Composable
private fun Modifier.browsePageModifier(entry: NavBackStackEntry, navigation: NovumTabNavigationState): Modifier =
    fillMaxSize()
        .padding(start = if (navigation.hasSubpage(entry)) 0.dp else NovumNavigationRailWidth)
        .novumTabContentFocus()

/** 详情页缩放淡入转场时长（毫秒）。 */
private const val DETAIL_TRANSITION_MS = 300

/** 详情页进场起始缩放（0.94 → 1：轻微放大，克制不炫技）。 */
private const val DETAIL_ENTER_SCALE = 0.94f

/** 页签切换轻滑移转场时长（毫秒）。 */
private const val TAB_TRANSITION_MS = 300

/** 页签滑移幅度（视口宽的 100%，按页签顺序滑动）。 */
private const val TAB_SLIDE_RATIO = 1f

/** A returning page restores its header with its content, after the exit animation has finished. */
internal fun shouldShowBrowseHeader(retainingHeader: Boolean, destinationState: Lifecycle.State): Boolean =
    retainingHeader || destinationState.isAtLeast(Lifecycle.State.RESUMED)

/** The shared tab bar belongs to the seven root pages; child pages use the full canvas. */
internal fun NavDestination.showsBrowseNavigation(): Boolean = tabIndex() != null

/** Save tab roots without reviving a detail page when its source tab is selected. */
internal fun NavHostController.navigateBrowseTab(tab: NovumNavTab) {
    while (currentDestination?.tabIndex() == null && previousBackStackEntry != null) {
        if (!popBackStack()) break
    }
    if (currentDestination?.tabIndex() == tab.ordinal) return
    val route: Any = when (tab) {
        NovumNavTab.Home -> HomeRoute
        NovumNavTab.Libraries -> LibrariesRoute
        NovumNavTab.Favorites -> FavoritesRoute
        NovumNavTab.Calendar -> CalendarRoute
        NovumNavTab.WatchParty -> WatchPartyRoute
        NovumNavTab.Search -> SearchRoute
        NovumNavTab.Settings -> SettingsRoute
    }
    navigate(route) {
        popUpTo(HomeRoute) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

/** Page-tab order for transitions; typed route checks survive Release obfuscation. */
internal fun NavDestination.tabIndex(): Int? = when {
    hasRoute<HomeRoute>() -> NovumNavTab.Home.ordinal
    hasRoute<LibrariesRoute>() -> NovumNavTab.Libraries.ordinal
    hasRoute<FavoritesRoute>() -> NovumNavTab.Favorites.ordinal
    hasRoute<CalendarRoute>() -> NovumNavTab.Calendar.ordinal
    hasRoute<WatchPartyRoute>() -> NovumNavTab.WatchParty.ordinal
    hasRoute<SearchRoute>() -> NovumNavTab.Search.ordinal
    hasRoute<SettingsRoute>() -> NovumNavTab.Settings.ordinal
    else -> null
}

/** 页签切换方向（+1 = 往页签序右侧去 / -1 = 往左）；任一端不是页签目的地为 null
 *  （转场回退 NavHost 默认淡入淡出——详情/播放器等进出不受影响）。 */
private fun tabSlideDirection(
    initial: NavBackStackEntry,
    target: NavBackStackEntry,
): Int? {
    val from = initial.destination.tabIndex() ?: return null
    val to = target.destination.tabIndex() ?: return null
    return when {
        to > from -> 1
        to < from -> -1
        else -> null
    }
}

/** 页签进场的方向感知横向滑动（全幅滑入）。 */
internal fun tabEnterTransition(
    scope: AnimatedContentTransitionScope<NavBackStackEntry>,
): EnterTransition? {
    val dir = tabSlideDirection(scope.initialState, scope.targetState) ?: return null
    val fade = tween<Float>(TAB_TRANSITION_MS, easing = FastOutSlowInEasing)
    val slide = tween<IntOffset>(TAB_TRANSITION_MS, easing = FastOutSlowInEasing)
    return fadeIn(fade) + slideInHorizontally(slide) { full -> (full * TAB_SLIDE_RATIO * dir).toInt() }
}

/** 页签离场的方向感知横向滑动（反向全幅滑出）。 */
internal fun tabExitTransition(
    scope: AnimatedContentTransitionScope<NavBackStackEntry>,
): ExitTransition? {
    val dir = tabSlideDirection(scope.initialState, scope.targetState) ?: return null
    val fade = tween<Float>(TAB_TRANSITION_MS, easing = FastOutSlowInEasing)
    val slide = tween<IntOffset>(TAB_TRANSITION_MS, easing = FastOutSlowInEasing)
    return fadeOut(fade) + slideOutHorizontally(slide) { full -> (full * TAB_SLIDE_RATIO * -dir).toInt() }
}
