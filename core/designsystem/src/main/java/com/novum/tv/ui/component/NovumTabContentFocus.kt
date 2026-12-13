package com.novum.tv.ui.component

import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties

/**
 * Route a root page's left boundary into the modal drawer. Standalone legacy
 * tab hosts instead keep upward exits on their selected tab.
 * Child scrollers own their restoration state so changing pages cannot restore
 * a focus target from the outgoing destination.
 */
@Composable
fun Modifier.novumTabContentFocus(): Modifier {
    val navigation = LocalNovumTabNavigation.current ?: return this
    return focusRequester(navigation.contentFocus).focusProperties {
        onExit = exit@ {
            if (navigation.modalDrawer && navigation.active) {
                if (requestedFocusDirection == FocusDirection.Left) {
                    if (!navigation.openDrawer()) cancelFocusChange()
                } else if (requestedFocusDirection == FocusDirection.Up) cancelFocusChange()
                return@exit
            }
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
