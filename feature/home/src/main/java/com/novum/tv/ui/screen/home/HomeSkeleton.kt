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
import com.novum.tv.ui.component.NovumSkeletonBlock
import com.novum.tv.ui.component.NovumSkeletonCard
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
        val heroHeight = adaptiveHeroInfoZoneHeight(maxHeight)
        val contentWidth = maxWidth - NovumDimens.SafeHorizontal * 2
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                bottom = NovumDimens.SafeVertical,
            ),
            verticalArrangement = Arrangement.spacedBy(HOME_ROW_GAP),
            userScrollEnabled = false,
        ) {
            item {
                Box(
                    modifier = Modifier.fillMaxWidth().height(heroHeight)
                        .padding(start = NovumDimens.SafeHorizontal, top = novumTabContentInset() + 4.dp, bottom = HOME_HERO_BOTTOM),
                    contentAlignment = Alignment.BottomStart,
                ) {
                    Column(Modifier.width(HOME_HERO_CONTENT_WIDTH), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        NovumSkeletonBlock(width = 220.dp, height = 48.dp)
                        NovumSkeletonBlock(width = 256.dp, height = 18.dp)
                        NovumSkeletonBlock(modifier = Modifier.fillMaxWidth(), height = 40.dp)
                        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            listOf(134.dp, 98.dp, 40.dp).forEach {
                                NovumSkeletonBlock(width = it, height = 40.dp, shape = NovumShapes.Pill)
                            }
                        }
                    }
                }
            }
            items(listOf(LANDSCAPE_ASPECT, POSTER_ASPECT)) { aspect ->
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = NovumDimens.SafeHorizontal),
                    verticalArrangement = Arrangement.spacedBy(NovumDimens.TitleToRow),
                ) {
                    NovumSkeletonBlock(width = 144.dp, height = 28.dp)
                    Row(
                        modifier = Modifier.padding(vertical = NovumDimens.FocusBleed),
                        horizontalArrangement = Arrangement.spacedBy(
                            if (aspect == POSTER_ASPECT) NovumDimens.CardGap else HOME_RESUME_CARD_GAP,
                        ),
                    ) {
                        val poster = aspect == POSTER_ASPECT
                        val columns = if (poster) mediaGridColumns(contentWidth.value) else homeResumeColumns(contentWidth)
                        val width = if (poster) mediaRowCardWidth(contentWidth, aspect) else homeResumeCardWidth(contentWidth)
                        repeat(columns) {
                            NovumSkeletonCard(width, aspectRatio = aspect)
                        }
                    }
                }
            }
        }
    }
}
