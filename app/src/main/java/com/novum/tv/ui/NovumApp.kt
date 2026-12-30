package com.novum.tv.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.activity.compose.ReportDrawnWhen
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.novum.tv.ui.theme.NovumDimens
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.novum.tv.navigation.HomeRoute
import com.novum.tv.navigation.LoginRoute
import com.novum.tv.navigation.NovumNavHost
import com.novum.tv.cast.CastViewModel
import com.novum.tv.core.designsystem.R as DesignR
import com.novum.tv.core.state.UiState
import com.novum.tv.ui.component.LocalNovumToast
import com.novum.tv.ui.component.NovumStateView
import com.novum.tv.ui.component.NovumFocusScrollTuning
import com.novum.tv.ui.component.NovumToastHost
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumTheme

/**
 * 应用根 Composable：主题 + 入口分流 + 导航图 + 全局 Toast 层。
 *
 * 入口分流由 [AppEntryViewModel] 决定：本地有会话直接进首页，否则进登录页。
 *
 * Toast 层挂在 [NovumNavHost] **之外**：
 * - 高于所有页面内容（含播放器控制条与抽屉）；
 * - 低于 `Dialog` 独立窗口（播放退出确认框）与系统弹窗；
 * - 容器不参与焦点，遥控器导航完全不受影响。
 *
 * 焦点滚动死区也挂在根部：它只调整"焦点滚动多少距离"，
 * 对业务无感，但能消掉横移卡片时按下瞬间的上下抖动。
 *
 * 视口归一化（[TvViewport]）挂得最外：不同电视上报的 density 差异极大，
 * 只有把画布收敛到设计基准（960×540dp，见 [TV_BASE_WIDTH_DP]），
 * 尺寸令牌的相对比例才处处一致；「界面大小」档位也在这一层整体缩放。
 */
@Composable
fun NovumApp(
    entryViewModel: AppEntryViewModel = hiltViewModel(),
    appearanceViewModel: AppearanceViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val castViewModel: CastViewModel = hiltViewModel()
    val castSession by castViewModel.activeSession.collectAsStateWithLifecycle(
        initialValue = remember(castViewModel) { castViewModel.session.value?.takeIf { it.started } },
    )
    val entry by entryViewModel.entry.collectAsStateWithLifecycle()
    val uiScale by appearanceViewModel.uiScale.collectAsStateWithLifecycle()
    var initialContentReady by remember { mutableStateOf(false) }
    ReportDrawnWhen {
        when (entry) {
            AppEntryViewModel.Entry.Loading -> false
            AppEntryViewModel.Entry.LoggedIn -> initialContentReady
            else -> true
        }
    }

    TvViewport(uiScale = uiScale) {
        NovumTheme {
            NovumFocusScrollTuning {
                val toastViewModel: NovumToastViewModel = hiltViewModel()
                Box(modifier = Modifier.fillMaxSize()) {
                    CompositionLocalProvider(LocalNovumToast provides toastViewModel.controller) {
                        when (val currentEntry = entry) {
                            AppEntryViewModel.Entry.Loading -> Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(NovumPalette.Ink),
                            )

                            AppEntryViewModel.Entry.LoggedIn ->
                                NovumNavHost(
                                    startDestination = HomeRoute, castViewModel = castViewModel,
                                    onInitialContentReady = { initialContentReady = true },
                                )

                            AppEntryViewModel.Entry.LoggedOut ->
                                NovumNavHost(startDestination = LoginRoute(), castViewModel = castViewModel)

                            is AppEntryViewModel.Entry.RestoreFailed ->
                                NovumStateView(
                                    state = UiState.Error(currentEntry.error),
                                    onRetry = entryViewModel::retryRestore,
                                    onReturn = { context.findActivity()?.finish() },
                                    modifier = Modifier
                                        .align(Alignment.Center)
                                        .fillMaxSize(),
                                )
                        }
                    }

                    val connected = stringResource(DesignR.string.cast_phone_connected, castSession?.title.orEmpty().take(48))
                    androidx.compose.runtime.LaunchedEffect(castSession?.id, castSession?.started) {
                        if (castSession?.started == true) toastViewModel.controller.show(connected)
                    }

                    NovumToastHost(
                        controller = toastViewModel.controller,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            // 在底部安全区上沿再抬高 48dp。
                            .padding(bottom = NovumDimens.SafeVertical + 48.dp),
                    )
                }
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
