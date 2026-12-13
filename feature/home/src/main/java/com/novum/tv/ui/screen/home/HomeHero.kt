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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.tv.material3.Border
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
import com.novum.tv.ui.component.novumTabContentInset
import com.novum.tv.ui.icon.NovumIcons
import com.novum.tv.ui.theme.NovumDimens
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumShapes
import com.novum.tv.ui.theme.NovumType

/** The space below the feature holds a complete landscape row and both caption lines. */
internal val HOME_HERO_CONTENT_WIDTH = 432.dp
internal val HOME_HERO_BOTTOM = 6.dp
internal val HOME_ROW_GAP = 12.dp

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun HeroSection(
    entry: HomeEntry?,
    onPlay: (HomeEntry) -> Unit,
    onDetail: (String) -> Unit,
    firstFocus: FocusRequester?,
    onPlayFocused: ((Boolean) -> Unit)? = null,
    onActionFocusChanged: ((Boolean) -> Unit)? = null,
    onFavorite: (HomeEntry) -> Unit = {},
    pageIndex: Int = 0,
    pageCount: Int = 1,
    onPageChange: (Int) -> Unit = {},
) {
    val windowHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    val contentTopInset = novumTabContentInset() + 4.dp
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
                }
                var logoFailed by remember(entry.id, entry.logoUrl) { mutableStateOf(false) }
                val showLogo = !entry.logoUrl.isNullOrBlank() && !logoFailed
                Box(Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                    if (!showLogo) {
                        Text(entry.title, style = NovumType.Display, color = NovumPalette.Paper,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    if (showLogo) {
                        NovumImage(
                            entry.logoUrl, entry.title, Modifier.width(320.dp).height(56.dp),
                            contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                            alignment = Alignment.CenterStart,
                            onLoadState = { if (!it) logoFailed = true },
                        )
                    }
                }
                val formats = (listOfNotNull(entry.resolution) + entry.videoFormats).filter(String::isNotBlank).distinct().take(2)
                if (metadata.isNotEmpty() || formats.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (metadata.isNotEmpty()) {
                            Text(metadata.joinToString("  ·  "), style = NovumType.Caption,
                                modifier = Modifier.weight(1f, fill = false), color = NovumPalette.PaperMuted,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        formats.forEach { label ->
                            Text(label, style = NovumType.Label, color = NovumPalette.Paper,
                                modifier = Modifier.widthIn(max = 104.dp)
                                    .border(1.dp, NovumPalette.ControlOutline, NovumShapes.Badge)
                                    .padding(horizontal = 5.dp, vertical = 1.dp),
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                entry.overview?.takeIf { it.isNotBlank() }?.let { overview ->
                    Text(overview, style = NovumType.Synopsis, color = NovumPalette.PaperMuted,
                        minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(18.dp))
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    HeroAction(onClick = { onPlay(entry) }, primary = true,
                        modifier = Modifier.then(firstFocus?.let { Modifier.focusRequester(it) } ?: Modifier)
                            .onFocusChanged { state ->
                                onPlayFocused?.invoke(state.isFocused)
                                onActionFocusChanged?.invoke(state.hasFocus)
                            }
                            .onPreviewKeyEvent {
                                if (pageCount > 1 && it.type == KeyEventType.KeyDown && it.key == Key.DirectionLeft) {
                                    onPageChange((pageIndex - 1 + pageCount) % pageCount)
                                    true
                                } else false
                            },
                    ) {
                        Icon(NovumIcons.Play, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.home_hero_play), style = NovumType.ButtonLg, maxLines = 1)
                    }
                    HeroAction(onClick = { onDetail(entry.seriesId ?: entry.id) },
                        modifier = Modifier.onFocusChanged { onActionFocusChanged?.invoke(it.hasFocus) },
                    ) {
                        Icon(NovumIcons.Info, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.home_hero_detail), style = NovumType.ButtonLg, maxLines = 1)
                    }
                    HeroAction(
                        onClick = { onFavorite(entry) },
                        iconOnly = true,
                        modifier = Modifier.onFocusChanged { onActionFocusChanged?.invoke(it.hasFocus) }
                            .onPreviewKeyEvent {
                                if (pageCount > 1 && it.type == KeyEventType.KeyDown && it.key == Key.DirectionRight) {
                                    onPageChange((pageIndex + 1) % pageCount)
                                    true
                                } else false
                            },
                    ) {
                        Icon(
                            if (entry.isFavorite) NovumIcons.Check else NovumIcons.Add,
                            stringResource(if (entry.isFavorite) R.string.home_hero_remove_favorite else R.string.home_hero_add_favorite),
                            Modifier.size(22.dp),
                        )
                    }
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
    iconOnly: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = if (iconOnly) modifier.size(40.dp) else modifier.heightIn(min = 40.dp),
        border = ButtonDefaults.border(
            focusedBorder = Border(BorderStroke(2.dp, NovumPalette.Paper), inset = 4.dp, shape = NovumShapes.Pill),
        ),
        shape = ButtonDefaults.shape(NovumShapes.Pill),
        scale = ButtonDefaults.scale(focusedScale = 1.05f, pressedScale = 1f),
        contentPadding = if (iconOnly) PaddingValues(0.dp) else PaddingValues(horizontal = 18.dp, vertical = 8.dp),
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

internal fun adaptiveHeroInfoZoneHeight(windowHeight: Dp): Dp = (windowHeight * 0.55f).coerceIn(284.dp, 600.dp)

@Composable
private fun formatRuntime(minutes: Int): String = when {
    minutes < 60 -> stringResource(R.string.media_runtime_minutes, minutes)
    minutes % 60 == 0 -> stringResource(R.string.media_runtime_hours, minutes / 60)
    else -> stringResource(R.string.media_runtime_hours_minutes, minutes / 60, minutes % 60)
}
