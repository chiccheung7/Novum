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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation.compose.currentBackStackEntryAsState
import com.novum.tv.ui.component.LocalNovumTabNavigation
import com.novum.tv.ui.component.NovumTabNavigationState
import com.novum.tv.ui.component.novumTabContentInset
import com.novum.tv.ui.component.NovumContentScaffold
import com.novum.tv.ui.component.novumTabScrollOffset
import com.novum.tv.ui.component.NovumTopBar
import com.novum.tv.ui.theme.NovumDimens
import com.novum.tv.ui.theme.NovumPalette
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
    val currentTab = currentEntry?.destination?.tabIndex()?.let { NovumNavTab.entries[it] }
    var lastTab by rememberSaveable { mutableStateOf(NovumNavTab.Home) }
    var initialBrowseFocusRequested by remember { mutableStateOf(false) }
    val showTopBar = currentEntry?.destination?.showsBrowseNavigation() == true
    val tabNavigation = remember { NovumTabNavigationState() }
    SideEffect {
        tabNavigation.active = showTopBar
        tabNavigation.scrollOwner = currentEntry
        // JetStream enters browsing through the selected tab. Content's automatic
        // first focus must not scroll a restored/enlarged Home before the user acts.
        if (currentTab != null && !initialBrowseFocusRequested) {
            tabNavigation.retainHeaderFocus = true
        }
        if (!showTopBar) tabNavigation.headerFocused = false
    }
    LaunchedEffect(currentEntry?.id) {
        if (currentTab == null) {
            tabNavigation.retainHeaderFocus = false
            tabNavigation.contentHadFocus = false
            if (currentEntry?.destination?.hasRoute<LoginRoute>() == true) {
                initialBrowseFocusRequested = false
            }
        } else {
            lastTab = currentTab
            initialBrowseFocusRequested = true
            if (tabNavigation.retainHeaderFocus) {
                // An explicit tab selection replaces only page content. Keep
                // focus on its pill until the user enters that content.
                withFrameNanos { }
                tabNavigation.revealHeader()
                runCatching { tabNavigation.selectedTabFocus.requestFocus() }
            }
        }
    }

    val navigateTab: (NovumNavTab) -> Unit = navController::navigateBrowseTab

    // Keep one host for incoming and outgoing destinations. Removing this local
    // during Home's exit used to recreate its standalone row and focus graph.
    CompositionLocalProvider(LocalNovumTabNavigation provides tabNavigation) {
    Box(modifier = modifier.fillMaxSize()) {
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
                modifier = Modifier.fillMaxSize(),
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
            NovumContentScaffold(contentHorizontalPadding = 0.dp, bottomPadding = 0.dp) {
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
                modifier = Modifier.fillMaxSize(),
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
                modifier = Modifier.fillMaxSize(),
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
                modifier = Modifier.fillMaxSize(),
                onBack = { navController.popBackStack() },
                onLoggedOut = {
                    retainedSearchQuery = ""
                    retainedSearchCategory = SearchCategory.All
                    navController.resetForAuthentication()
                },
            )
        }
    }
    // This row is outside NavHost's animated destination: only page content slides.
    if (showTopBar) {
        Box(
            modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth()
                .height(novumTabContentInset())
                .novumTabScrollOffset()
                .background(Brush.verticalGradient(listOf(NovumPalette.Ink, Color.Transparent))),
        ) {
            NovumTopBar(
                current = currentTab ?: lastTab,
                onNavigateTab = navigateTab,
                modifier = Modifier.padding(start = NovumDimens.SafeHorizontal, end = NovumDimens.SafeHorizontal, top = NovumDimens.SafeVertical),
                showCalendar = navigationViewModel.nativeFeaturesAvailable,
                showWatchParty = navigationViewModel.nativeFeaturesAvailable,
                selectedTabFocus = tabNavigation.selectedTabFocus,
                currentTabIsPage = currentTab != null,
            )
        }
    }
    }
    }
}

/** 详情页缩放淡入转场时长（毫秒）。 */
private const val DETAIL_TRANSITION_MS = 300

/** 详情页进场起始缩放（0.94 → 1：轻微放大，克制不炫技）。 */
private const val DETAIL_ENTER_SCALE = 0.94f

/** 页签切换轻滑移转场时长（毫秒）。 */
private const val TAB_TRANSITION_MS = 300

/** 页签滑移幅度（视口宽的 100%，按页签顺序滑动）。 */
private const val TAB_SLIDE_RATIO = 1f

/** Browsing keeps the same navigation row; login and video own the full screen. */
internal fun NavDestination.showsBrowseNavigation(): Boolean =
    tabIndex() != null || hasRoute<DetailRoute>() || hasRoute<PersonRoute>() || hasRoute<GridRoute>()

/** Save tab roots without reviving a detail page when its source tab is selected. */
internal fun NavHostController.navigateBrowseTab(tab: NovumNavTab) {
    while (currentDestination?.showsBrowseNavigation() == true &&
        currentDestination?.tabIndex() == null && previousBackStackEntry != null
    ) {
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

/** 页签序（转场方向基准）：顶栏从左到右。 */
private fun NavDestination.tabIndex(): Int? {
    // 类型安全路由的 destination.route = 路由类的限定名（容错：以简单名结尾亦认）
    val route = route ?: return null
    val classes = listOf(
        HomeRoute::class,
        LibrariesRoute::class,
        FavoritesRoute::class,
        CalendarRoute::class,
        WatchPartyRoute::class,
        SearchRoute::class,
        SettingsRoute::class,
    )
    return classes.indexOfFirst { cls ->
        route == cls.qualifiedName || route.endsWith("." + cls.simpleName)
    }.takeIf { it >= 0 }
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
