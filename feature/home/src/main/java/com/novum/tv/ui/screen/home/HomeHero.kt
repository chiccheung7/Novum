package com.novum.tv.ui.screen.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.CarouselDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.novum.tv.core.designsystem.R
import com.novum.tv.model.HomeEntry
import com.novum.tv.ui.component.NovumImage
import com.novum.tv.ui.component.LocalNovumTabNavigation
import com.novum.tv.ui.component.novumTabContentInset
import com.novum.tv.ui.icon.NovumIcons
import com.novum.tv.ui.theme.NovumDimens
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumShapes
import com.novum.tv.ui.theme.NovumType

/** Official 960 × 540 immersive carousel geometry, shared by content and skeleton. */
internal val HOME_HERO_HEIGHT = 380.dp
internal val HOME_HERO_CONTENT_WIDTH = 484.dp
internal val HOME_HERO_BOTTOM = 24.dp

/**
 * Information is bottom aligned inside the 380dp featured area. It may grow for
 * accessibility text instead of compressing the actions or overlapping the next row.
 * Horizontal keys at the action edges change the slide and keep the action focused.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun HeroSection(
    entry: HomeEntry?,
    onPlay: (HomeEntry) -> Unit,
    onDetail: (String) -> Unit,
    firstFocus: FocusRequester?,
    onPlayFocused: ((Boolean) -> Unit)? = null,
    onActionFocusChanged: ((Boolean) -> Unit)? = null,
    topBarFocus: FocusRequester? = null,
    pageIndex: Int = 0,
    pageCount: Int = 1,
    onPageChange: (Int) -> Unit = {},
) {
    val navigation = LocalNovumTabNavigation.current
    val windowHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    val contentTopInset = maxOf(100.dp, novumTabContentInset() + 24.dp)
    Box(
        modifier = Modifier.fillMaxWidth().heightIn(min = adaptiveHeroInfoZoneHeight(windowHeight)),
        contentAlignment = Alignment.BottomStart,
    ) {
        if (entry != null) {
            Column(
                modifier = Modifier.padding(start = NovumDimens.SafeHorizontal, top = contentTopInset, bottom = HOME_HERO_BOTTOM)
                    .width(HOME_HERO_CONTENT_WIDTH),
            ) {
                val metadata = buildList {
                    entry.year?.let { add(it.toString()) }
                    addAll(entry.genres.take(2))
                    entry.officialRating?.takeIf { it.isNotBlank() }?.let(::add)
                    entry.runtimeMinutes?.let { add(formatRuntime(it)) }
                    entry.resolution?.let(::add)
                    addAll(entry.videoFormats.take(2))
                }
                var logoFailed by remember(entry.id, entry.logoUrl) { mutableStateOf(false) }
                val showLogo = !entry.logoUrl.isNullOrBlank() && !logoFailed
                Box(Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                    if (!showLogo) {
                        Text(entry.title, style = NovumType.Title, color = NovumPalette.Paper,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    if (showLogo) {
                        NovumImage(
                            entry.logoUrl, entry.title, Modifier.width(320.dp).height(52.dp),
                            contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                            alignment = Alignment.CenterStart,
                            onLoadState = { if (!it) logoFailed = true },
                        )
                    }
                }
                if (metadata.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text(metadata.joinToString("  ·  "), style = NovumType.Caption,
                        color = NovumPalette.PaperMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(20.dp))
                entry.overview?.takeIf { it.isNotBlank() }?.let { overview ->
                    Text(overview, style = NovumType.Synopsis, color = NovumPalette.PaperMuted,
                        minLines = 2, maxLines = adaptiveHeroOverviewLines(HOME_HERO_HEIGHT), overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(28.dp))
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    HeroAction(onClick = { onPlay(entry) }, primary = true,
                        modifier = Modifier.then(topBarFocus?.let { Modifier.focusProperties { up = it } } ?: Modifier).then(firstFocus?.let { Modifier.focusRequester(it) } ?: Modifier)
                            .onFocusChanged { state ->
                                onPlayFocused?.invoke(state.isFocused)
                                onActionFocusChanged?.invoke(state.hasFocus)
                            }
                            .onPreviewKeyEvent {
                                if (it.type == KeyEventType.KeyDown && it.key == Key.DirectionLeft &&
                                    navigation?.modalDrawer == true && navigation.active) {
                                    navigation.openDrawer()
                                    true
                                } else if (pageCount > 1 && it.type == KeyEventType.KeyDown && it.key == Key.DirectionLeft) {
                                    onPageChange((pageIndex - 1 + pageCount) % pageCount); true
                                } else false
                            },
                    ) {
                        Icon(NovumIcons.Play, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.home_hero_play), style = NovumType.ButtonLg, maxLines = 1)
                    }
                    HeroAction(onClick = { onDetail(entry.seriesId ?: entry.id) },
                        modifier = Modifier.then(topBarFocus?.let { Modifier.focusProperties { up = it } } ?: Modifier).onPreviewKeyEvent {
                            if (pageCount > 1 && it.type == KeyEventType.KeyDown && it.key == Key.DirectionRight) {
                                onPageChange((pageIndex + 1) % pageCount); true
                            } else false
                        }.onFocusChanged { onActionFocusChanged?.invoke(it.hasFocus) },
                    ) { Text(stringResource(R.string.home_hero_detail), style = NovumType.ButtonLg, maxLines = 1) }
                }
            }
            if (pageCount > 1) {
                val pageDescription = stringResource(R.string.home_hero_page_description, pageIndex + 1, pageCount)
                CarouselDefaults.IndicatorRow(
                    itemCount = pageCount,
                    activeItemIndex = pageIndex,
                    modifier = Modifier.align(Alignment.BottomEnd)
                        .padding(end = NovumDimens.SafeHorizontal, bottom = HOME_HERO_BOTTOM)
                        .background(NovumPalette.GlassDeep, NovumShapes.Pill)
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                        .semantics { contentDescription = pageDescription },
                )
            }
        }
    }
}

/** Buttons retain 40dp targets at normal text size and expand with system font scale. */
@Composable
private fun HeroAction(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = 40.dp),
        shape = ButtonDefaults.shape(NovumShapes.Pill),
        scale = ButtonDefaults.scale(focusedScale = 1.05f, pressedScale = 1f),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
        colors = ButtonDefaults.colors(
            containerColor = if (primary) NovumPalette.Paper else NovumPalette.SurfaceHigh,
            contentColor = if (primary) NovumPalette.Ink else NovumPalette.Paper,
            focusedContainerColor = NovumPalette.Paper,
            focusedContentColor = NovumPalette.Ink,
            pressedContainerColor = NovumPalette.PaperPressed,
            pressedContentColor = NovumPalette.Ink,
        ),
        content = content,
    )
}

internal fun adaptiveHeroInfoZoneHeight(windowHeight: Dp): Dp = HOME_HERO_HEIGHT
internal fun adaptiveHeroOverviewLines(zoneHeight: Dp): Int = 2

@Composable
private fun formatRuntime(minutes: Int): String = when {
    minutes < 60 -> stringResource(R.string.media_runtime_minutes, minutes)
    minutes % 60 == 0 -> stringResource(R.string.media_runtime_hours, minutes / 60)
    else -> stringResource(R.string.media_runtime_hours_minutes, minutes / 60, minutes % 60)
}
