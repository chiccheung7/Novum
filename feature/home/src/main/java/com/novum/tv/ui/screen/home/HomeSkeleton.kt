package com.novum.tv.ui.screen.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.unit.dp
import com.novum.tv.ui.component.LANDSCAPE_ASPECT
import com.novum.tv.ui.component.POSTER_ASPECT
import com.novum.tv.ui.component.novumTabContentInset
import com.novum.tv.ui.component.LocalNovumTabNavigation
import com.novum.tv.ui.component.NovumSkeletonBlock
import com.novum.tv.ui.component.NovumSkeletonCard
import com.novum.tv.ui.component.NovumSkeletonMediaInfo
import com.novum.tv.ui.component.mediaRowCardWidth
import com.novum.tv.ui.component.mediaGridColumns
import com.novum.tv.ui.theme.NovumDimens
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumShapes

/** Same flow as home: a fixed navigation row, immersive Hero, resume cards and a poster row. */
@Composable
fun HomeSkeleton(modifier: Modifier = Modifier) {
    BoxWithConstraints(
        modifier = modifier.fillMaxSize().background(NovumPalette.Ink).clipToBounds(),
    ) {
        val contentWidth = maxWidth - NovumDimens.SafeHorizontal * 2
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = if (LocalNovumTabNavigation.current?.active == true) {
                    novumTabContentInset()
                } else NovumDimens.SafeVertical,
                bottom = NovumDimens.SafeVertical,
            ),
            verticalArrangement = Arrangement.spacedBy(NovumDimens.RowGap),
            userScrollEnabled = false,
        ) {
            item {
                Box(
                    modifier = Modifier.fillMaxWidth().height(HOME_HERO_HEIGHT)
                        .padding(start = NovumDimens.SafeHorizontal, top = 120.dp, bottom = HOME_HERO_BOTTOM),
                    contentAlignment = Alignment.BottomStart,
                ) {
                    NovumSkeletonMediaInfo(Modifier.width(HOME_HERO_CONTENT_WIDTH))
                }
            }
            items(listOf(LANDSCAPE_ASPECT, POSTER_ASPECT)) { aspect ->
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = NovumDimens.SafeHorizontal),
                    verticalArrangement = Arrangement.spacedBy(NovumDimens.TitleToRow),
                ) {
                    NovumSkeletonBlock(width = 144.dp, height = 35.dp)
                    Row(
                        modifier = Modifier.padding(vertical = NovumDimens.FocusBleed),
                        horizontalArrangement = Arrangement.spacedBy(NovumDimens.CardGap),
                    ) {
                        val target = if (aspect == POSTER_ASPECT) NovumDimens.PosterCardWidth else NovumDimens.CardWidth
                        repeat(mediaGridColumns(contentWidth.value, target.value)) {
                            NovumSkeletonCard(mediaRowCardWidth(contentWidth, aspect), aspectRatio = aspect)
                        }
                    }
                }
            }
        }
    }
}
