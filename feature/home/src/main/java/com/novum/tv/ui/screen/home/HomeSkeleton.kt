package com.novum.tv.ui.screen.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import com.novum.tv.model.HomeFeed
import com.novum.tv.ui.component.NovumSkeletonBlock
import com.novum.tv.ui.component.NovumSkeletonCard
import com.novum.tv.ui.component.POSTER_ASPECT
import com.novum.tv.ui.component.mediaGridColumns
import com.novum.tv.ui.component.mediaRowCardWidth
import com.novum.tv.ui.theme.NovumDimens

internal val LoadingHomeFeed = HomeFeed(emptyList(), null, nextUp = null, latest = emptyList(), heroPending = true)

/** Preview the same loading state rendered by HomeScreen, including the focusable Hero. */
@Composable
fun HomeSkeleton(modifier: Modifier = Modifier) {
    Box(modifier) {
        HomeContent(feed = LoadingHomeFeed, onOpenDetail = {}, onPlay = {}, onOpenLibrary = { _, _ -> })
    }
}

@Composable
internal fun HomeSkeletonRow(aspect: Float) {
    val contentWidth = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() } -
        NovumDimens.SafeHorizontal * 2
    val poster = aspect == POSTER_ASPECT
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = NovumDimens.SafeHorizontal),
        verticalArrangement = Arrangement.spacedBy(NovumDimens.TitleToRow),
    ) {
        NovumSkeletonBlock(width = 144.dp, height = 28.dp)
        Row(
            modifier = Modifier.padding(vertical = NovumDimens.FocusBleed),
            horizontalArrangement = Arrangement.spacedBy(if (poster) NovumDimens.CardGap else HOME_RESUME_CARD_GAP),
        ) {
            val columns = if (poster) mediaGridColumns(contentWidth.value) else homeResumeColumns(contentWidth)
            val width = if (poster) mediaRowCardWidth(contentWidth, aspect) else homeResumeCardWidth(contentWidth)
            repeat(columns) { NovumSkeletonCard(width, aspectRatio = aspect) }
        }
    }
}
