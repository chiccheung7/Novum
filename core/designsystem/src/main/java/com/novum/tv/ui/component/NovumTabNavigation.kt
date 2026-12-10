package com.novum.tv.ui.component

import androidx.compose.runtime.Stable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.novum.tv.ui.theme.NovumDimens
import com.novum.tv.ui.theme.NovumType

/** Shared by the fixed navigation and the page beneath it. */
@Stable
class NovumTabNavigationState {
    val selectedTabFocus = FocusRequester()
    var active by mutableStateOf(false)
    var retainHeaderFocus by mutableStateOf(false)
    var contentHadFocus = false
    private val contentTargets = linkedMapOf<Any, FocusRequester>()
    private val enteredTargets = mutableSetOf<Any>()

    fun registerContentTarget(owner: Any, requester: FocusRequester) {
        contentTargets[owner] = requester
    }

    fun unregisterContentTarget(owner: Any) {
        contentTargets.remove(owner)
        enteredTargets.remove(owner)
    }

    fun enterContent(): Boolean {
        retainHeaderFocus = false
        return contentTargets.entries.toList().asReversed().any { (owner, requester) ->
            runCatching { requester.requestFocus() }.getOrDefault(false).also { success ->
                if (success) {
                    enteredTargets += owner
                    lastEnteredOwner = owner
                }
            }
        }
    }

    private var lastEnteredOwner: Any? = null

    fun hasEntered(owner: Any): Boolean = owner in enteredTargets

    fun markEntered(owner: Any) {
        enteredTargets += owner
        lastEnteredOwner = owner
    }
}

/** Null in standalone screen previews; the app supplies a single stable tab bar. */
val LocalNovumTabNavigation = staticCompositionLocalOf<NovumTabNavigationState?> { null }

/** 32dp at default text size, with room for accessibility line height. */
@Composable
fun novumTabHeight(): Dp = maxOf(
    NovumDimens.TopBarHeight,
    with(LocalDensity.current) { NovumType.Button.lineHeight.toDp() } + 10.dp,
)

@Composable
fun novumTabContentInset(): Dp = NovumDimens.SafeVertical + novumTabHeight() + 20.dp
