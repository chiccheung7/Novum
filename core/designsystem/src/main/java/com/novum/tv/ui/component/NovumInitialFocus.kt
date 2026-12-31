package com.novum.tv.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import androidx.lifecycle.compose.LocalLifecycleOwner

/**
 * 页面初始焦点抓取。
 *
 * 问题：NavHost 切页（顶栏 OK 切页 / 详情返回）会销毁旧目的地的组合，
 * 新页面若无抓焦逻辑，窗口焦点会回落到层次最上方的可聚焦项——顶栏页签，
 * 表现为「按了页签焦点还停在页签上」。
 *
 * 用法：页面内容首项挂 [FocusRequester]，本副作用在组合后反复尝试抓焦
 * （每帧一查 + 100ms 兜底，最多约 2 秒）：目标可能晚于副作用完成组合
 * （异步加载的首卡、focusRequester 延迟挂接），未挂接或未接受焦点时继续重试。
 *
 * 默认 `requester` 实例跨重组稳定，因此每次进入组合只抓一次；
 * 需要「数据到位后再抓」的场景传显式 key（如 PosterGrid 的 items 非空）。
 *
 * @param requester 目标焦点索取器（应已挂到内容首项）。
 * @param key 重跑键；默认每次进入本组合只执行一轮。
 */
@Composable
fun NovumInitialFocus(requester: FocusRequester, key: Any? = requester) {
    val navigation = LocalNovumTabNavigation.current
    val pageOwner = LocalLifecycleOwner.current
    val inputModeManager = LocalInputModeManager.current
    val focusOwner = remember { Any() }
    var focusAcquired by remember(key) { mutableStateOf(false) }
    // An outgoing tab remains composed during NavHost's animation. Removing its
    // navigation local must not turn false into a new initial-focus request.
    val retainHeaderFocus = navigation?.let { it.active && it.retainHeaderFocus } == true
    DisposableEffect(navigation, requester, pageOwner, key) {
        navigation?.registerContentTarget(focusOwner, requester, pageOwner)
        onDispose { navigation?.unregisterContentTarget(focusOwner) }
    }
    // A refreshed page may replace an unattached return target with its first item.
    // Restart pending attempts, while keeping a completed hand-off scoped to the epoch.
    LaunchedEffect(key, requester, retainHeaderFocus, pageOwner, navigation?.scrollOwner) {
        // A tab hand-off has already focused and marked this target. Releasing
        // retained navigation focus must not issue a second request to the same node.
        if (navigation?.hasEntered(focusOwner) == true) {
            focusAcquired = true
            return@LaunchedEffect
        }
        // Switching tabs must leave focus in navigation until the host hands it off.
        // A successful hand-off stays complete until the caller changes its key;
        // returning to the header or changing its host cannot steal focus back.
        if (focusAcquired || retainHeaderFocus || navigation?.isCurrentPage(pageOwner) == false) return@LaunchedEffect
        // A Dialog is a separate Android window. On TV/Android 15 the first composition can
        // happen before that window has received focus, so a single post-frame request is
        // legitimately rejected. Keep trying for a short, bounded hand-off window; the loop
        // exits immediately when the requester accepts focus.
        repeat(INITIAL_FOCUS_ATTEMPTS) {
            if (!isActive || navigation?.isCurrentPage(pageOwner) == false ||
                navigation?.let { it.active && it.retainHeaderFocus } == true) return@LaunchedEffect
            // Dialog owns another input manager and Android may restore its initial touch
            // mode after the first composition. Request keyboard mode immediately before
            // each attempt so the focus request is not discarded by that transition.
            inputModeManager.requestInputMode(InputMode.Keyboard)
            withFrameNanos { }
            if (navigation?.isCurrentPage(pageOwner) == false ||
                navigation?.let { it.active && it.retainHeaderFocus } == true) return@LaunchedEffect
            if (runCatching { requester.requestFocus() }.getOrDefault(false)) {
                focusAcquired = true
                navigation?.contentHadFocus = true
                navigation?.markEntered(focusOwner)
                return@LaunchedEffect
            }
            delay(INITIAL_FOCUS_RETRY_DELAY_MS)
        }
    }
}

/** Maximum time spent handing focus from a newly-created page/dialog to its first item. */
private const val INITIAL_FOCUS_ATTEMPTS = 20
private const val INITIAL_FOCUS_RETRY_DELAY_MS = 100L
