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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.novum.tv.core.designsystem.R
import com.novum.tv.ui.component.NovumContentScaffold
import com.novum.tv.ui.component.NovumNoScrollDeadZone
import com.novum.tv.ui.component.NovumTabScrollBinding
import com.novum.tv.ui.component.novumTabScrollBottomInset
import com.novum.tv.ui.screen.player.WatchPartyPanel
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumType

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
                Text(
                    stringResource(R.string.top_nav_watch_party),
                    style = NovumType.Title,
                    color = NovumPalette.Paper,
                )
                WatchPartyPanel(onOpenMedia, Modifier.padding(bottom = 12.dp))
            }
        }
    }
}
