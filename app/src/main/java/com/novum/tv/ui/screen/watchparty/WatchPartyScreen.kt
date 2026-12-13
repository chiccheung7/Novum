package com.novum.tv.ui.screen.watchparty

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.novum.tv.ui.component.NovumContentScaffold
import com.novum.tv.ui.component.NovumNoScrollDeadZone
import com.novum.tv.ui.component.NovumTabScrollBinding
import com.novum.tv.ui.component.novumTabScrollBottomInset
import com.novum.tv.ui.screen.player.WatchPartyPanel

@Composable
fun WatchPartyScreen(
    onOpenMedia: (itemId: String, assetId: String, positionMs: Long) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onBack)
    val scrollState = rememberScrollState()
    NovumTabScrollBinding(scrollState)
    NovumContentScaffold(modifier) {
        NovumNoScrollDeadZone {
            Column(
                Modifier.fillMaxSize().verticalScroll(scrollState).padding(bottom = novumTabScrollBottomInset()),
                verticalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                WatchPartyPanel(onOpenMedia, Modifier.padding(top = 12.dp, bottom = 12.dp), fullPage = true)
            }
        }
    }
}
