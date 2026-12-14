package com.novum.tv.ui.screen.home

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.border
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.CarouselDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.novum.tv.core.designsystem.R
import com.novum.tv.model.HomeEntry
import com.novum.tv.ui.component.NovumImage
import com.novum.tv.ui.component.novumButtonBorder
import com.novum.tv.ui.component.novumButtonColors
import com.novum.tv.ui.component.novumTabContentInset
import com.novum.tv.ui.icon.NovumIcons
import com.novum.tv.ui.theme.NovumDimens
import com.novum.tv.ui.theme.NovumFocusTokens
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
    onIndicatorFocusChanged: (Boolean) -> Unit = {},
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
                modifier = Modifier.padding(horizontal = NovumDimens.SafeHorizontal)
                    .padding(top = contentTopInset, bottom = HOME_HERO_BOTTOM),
            ) {
                val metadata = buildList {
                    entry.year?.let { add(it.toString()) }
                    addAll(entry.genres.take(2))
                    entry.officialRating?.takeIf { it.isNotBlank() }?.let(::add)
                    entry.runtimeMinutes?.let { add(formatRuntime(it)) }
                }
                var logoFailed by remember(entry.id, entry.logoUrl) { mutableStateOf(false) }
                val showLogo = !entry.logoUrl.isNullOrBlank() && !logoFailed
                Box(Modifier.width(HOME_HERO_CONTENT_WIDTH).heightIn(min = 56.dp)) {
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
                    Row(Modifier.widthIn(max = HOME_HERO_CONTENT_WIDTH), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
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
                    Text(overview, modifier = Modifier.widthIn(max = HOME_HERO_CONTENT_WIDTH), style = NovumType.Synopsis, color = NovumPalette.PaperMuted,
                        minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(18.dp))
                }
                val play = firstFocus ?: remember { FocusRequester() }
                val detail = remember { FocusRequester() }
                val favorite = remember { FocusRequester() }
                val indicator = remember { FocusRequester() }
                var choosingPage by remember { mutableStateOf(false) }
                Row(
                    Modifier.fillMaxWidth().onFocusChanged { onActionFocusChanged?.invoke(it.hasFocus) }.focusGroup(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    FlowRow(
                        modifier = Modifier.weight(1f),
                        itemVerticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        HeroAction(onClick = { onPlay(entry) }, primary = true,
                            modifier = Modifier.focusRequester(play)
                                .focusProperties { left = FocusRequester.Cancel; right = detail }
                                .onFocusChanged { onPlayFocused?.invoke(it.isFocused) },
                        ) {
                            Icon(NovumIcons.Play, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.home_hero_play), style = NovumType.ButtonLg, maxLines = 1)
                        }
                        HeroAction(onClick = { onDetail(entry.seriesId ?: entry.id) },
                            modifier = Modifier.focusRequester(detail).focusProperties { left = play; right = favorite },
                        ) {
                            Icon(NovumIcons.Info, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.home_hero_detail), style = NovumType.ButtonLg, maxLines = 1)
                        }
                        HeroAction(
                            onClick = { onFavorite(entry) },
                            iconOnly = true,
                            modifier = Modifier.focusRequester(favorite).focusProperties {
                                left = detail
                                right = if (pageCount > 1) indicator else FocusRequester.Cancel
                            }.semantics { selected = entry.isFavorite },
                        ) {
                            Icon(
                                if (entry.isFavorite) NovumIcons.Check else NovumIcons.Add,
                                stringResource(if (entry.isFavorite) R.string.home_hero_remove_favorite else R.string.home_hero_add_favorite),
                                Modifier.size(22.dp),
                            )
                        }
                    }
                    // Keep the target attached through a refresh until focus has returned to Play.
                    if (pageCount > 1 || choosingPage) {
                        LaunchedEffect(pageCount) { if (pageCount <= 1) play.requestFocus() }
                        HeroIndicator(
                            pageIndex, pageCount, onPageChange, onConfirm = { play.requestFocus() },
                            modifier = Modifier.focusRequester(indicator).onFocusChanged {
                                choosingPage = it.isFocused
                                onIndicatorFocusChanged(it.isFocused)
                            },
                        )
                    }
                }
            }
        }
    }
}

/** The dots form one control. A held key entering from Favorite must not turn a page. */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun HeroIndicator(
    page: Int,
    count: Int,
    onChange: (Int) -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier,
) {
    val description = stringResource(R.string.home_hero_page_description, page + 1, count)
    Button(
        onClick = onConfirm,
        modifier = modifier.height(40.dp).semantics { contentDescription = description }
            .onPreviewKeyEvent { event ->
                val delta = when (event.key) {
                    Key.DirectionLeft -> -1
                    Key.DirectionRight -> 1
                    else -> return@onPreviewKeyEvent false
                }
                if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0 && count > 1) {
                    onChange((page + delta + count) % count)
                }
                true
            },
        shape = ButtonDefaults.shape(NovumShapes.Pill),
        colors = novumButtonColors(idle = NovumPalette.GlassDeep),
        scale = ButtonDefaults.scale(focusedScale = NovumFocusTokens.CompactButtonScale, pressedScale = 1f),
        contentPadding = PaddingValues(horizontal = 10.dp),
    ) {
        Icon(NovumIcons.ChevronDown, null, Modifier.size(16.dp).rotate(90f))
        CarouselDefaults.IndicatorRow(count, page, modifier = Modifier.padding(horizontal = 6.dp), spacing = 5.dp) { active ->
            val ink = LocalContentColor.current
            Box(Modifier.size(6.dp).background(if (active) ink else ink.copy(alpha = .32f), CircleShape))
        }
        Icon(NovumIcons.ChevronDown, null, Modifier.size(16.dp).rotate(-90f))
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
        border = novumButtonBorder(primary, outlined = false),
        shape = ButtonDefaults.shape(NovumShapes.Pill),
        scale = ButtonDefaults.scale(focusedScale = NovumFocusTokens.ButtonScale, pressedScale = 1f),
        contentPadding = if (iconOnly) PaddingValues(0.dp) else PaddingValues(horizontal = 18.dp, vertical = 8.dp),
        colors = novumButtonColors(primary, idle = NovumPalette.SurfaceHigh),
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
