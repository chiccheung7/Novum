package com.novum.tv.ui.component

import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.lifecycle.compose.LocalLifecycleOwner

/** Only an upward exit from a root page moves focus into the selected tab. */
@Composable
fun Modifier.novumTabContentFocus(): Modifier {
    val navigation = LocalNovumTabNavigation.current ?: return this
    val owner = LocalLifecycleOwner.current
    return onFocusChanged { state ->
        if (state.hasFocus && navigation.isCurrentPage(owner)) {
            navigation.retainHeaderFocus = false
            navigation.contentHadFocus = true
        }
    }.focusProperties {
        onExit = {
            if (navigation.active && requestedFocusDirection == FocusDirection.Up) {
                if (!navigation.headerAvailable) {
                    // The returning root reserves its normal layout before its
                    // header mounts. Keep focus in content until that hand-off
                    // target exists, rather than requesting an unattached node.
                    cancelFocusChange()
                } else {
                    val wasRetaining = navigation.retainHeaderFocus
                    navigation.retainHeaderFocus = true
                    if (!runCatching { navigation.selectedTabFocus.requestFocus() }.getOrDefault(false)) {
                        navigation.retainHeaderFocus = wasRetaining
                        cancelFocusChange()
                    }
                }
            }
        }
    }.focusGroup()
}
