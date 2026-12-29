package com.novum.tv.ui.screen.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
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
import com.novum.tv.ui.component.NovumFavoriteButton
import com.novum.tv.ui.component.NovumImage
import com.novum.tv.ui.component.NovumSkeletonBlock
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
internal val HOME_HERO_CONTENT_WIDTH = 408.dp
internal val HOME_HERO_BOTTOM = 16.dp
internal val HOME_ROW_GAP = 24.dp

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
    val loading = entry == null
    val item = entry ?: HomeEntry("pending-hero", "")
    var suppressConfirmation by remember { mutableStateOf(false) }
    val windowHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    val contentTopInset = novumTabContentInset() + 4.dp
    Box(
        modifier = Modifier.fillMaxWidth().heightIn(min = adaptiveHeroInfoZoneHeight(windowHeight)),
        contentAlignment = Alignment.BottomStart,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = NovumDimens.SafeHorizontal)
                .padding(top = contentTopInset, bottom = HOME_HERO_BOTTOM),
        ) {
            val metadata = buildList {
                item.year?.let { add(it.toString()) }
                addAll(item.genres.take(2))
                item.officialRating?.takeIf { it.isNotBlank() }?.let(::add)
                item.runtimeMinutes?.let { add(formatRuntime(it)) }
            }
            var logoFailed by remember(item.id, item.logoUrl) { mutableStateOf(false) }
            val showLogo = !item.logoUrl.isNullOrBlank() && !logoFailed
            Box(Modifier.width(HOME_HERO_CONTENT_WIDTH).heightIn(min = 56.dp)) {
                if (loading) {
                    NovumSkeletonBlock(width = 220.dp, height = 48.dp)
                } else if (!showLogo) {
                    Text(item.title, style = NovumType.Display, color = NovumPalette.Paper,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (showLogo) {
                    NovumImage(
                        item.logoUrl, item.title, Modifier.width(320.dp).height(56.dp),
                        contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                        alignment = Alignment.CenterStart,
                        onLoadState = { if (!it) logoFailed = true },
                    )
                }
            }
            val formats = (listOfNotNull(item.resolution) + item.videoFormats).filter(String::isNotBlank).distinct().take(2)
            if (loading) {
                Spacer(Modifier.height(8.dp))
                NovumSkeletonBlock(width = 256.dp, height = 18.dp)
            }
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
                                .background(NovumPalette.GlassDeep, NovumShapes.Badge)
                                .padding(horizontal = 5.dp, vertical = 1.dp),
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            if (loading) {
                NovumSkeletonBlock(width = HOME_HERO_CONTENT_WIDTH, height = 40.dp)
                Spacer(Modifier.height(18.dp))
            }
            item.overview?.takeIf { it.isNotBlank() }?.let { overview ->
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
                    HeroAction(onClick = { if (!loading) onPlay(item) }, primary = true,
                        modifier = Modifier.focusRequester(play)
                            .onPreviewKeyEvent { event ->
                                val confirm = event.key == Key.DirectionCenter || event.key == Key.Enter || event.key == Key.NumPadEnter
                                if (!confirm) return@onPreviewKeyEvent false
                                if (event.type == KeyEventType.KeyDown && loading) suppressConfirmation = true
                                if (!suppressConfirmation) return@onPreviewKeyEvent false
                                if (event.type == KeyEventType.KeyUp) suppressConfirmation = false
                                true
                            }
                            .focusProperties { left = FocusRequester.Cancel; right = if (loading) FocusRequester.Cancel else detail }
                            .onFocusChanged { onPlayFocused?.invoke(it.isFocused) },
                    ) {
                        if (!loading) {
                            Icon(NovumIcons.Play, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(stringResource(if (loading) R.string.home_hero_loading else R.string.home_hero_play), style = NovumType.ButtonLg, maxLines = 1)
                    }
                    if (!loading) {
                        HeroAction(onClick = { onDetail(item.seriesId ?: item.id) },
                            modifier = Modifier.focusRequester(detail).focusProperties { left = play; right = favorite },
                        ) {
                            Icon(NovumIcons.Info, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.home_hero_detail), style = NovumType.ButtonLg, maxLines = 1)
                        }
                        NovumFavoriteButton(
                            contentDescription = stringResource(
                                if (item.isFavorite) R.string.home_hero_remove_favorite else R.string.home_hero_add_favorite,
                            ),
                            onClick = { onFavorite(item) },
                            selected = item.isFavorite,
                            size = 40.dp,
                            modifier = Modifier.focusRequester(favorite).focusProperties {
                                left = detail
                                right = if (pageCount > 1) indicator else FocusRequester.Cancel
                            },
                        )
                    }
                }
                // Keep the target attached through a refresh until focus has returned to Play.
                if (!loading && (pageCount > 1 || choosingPage)) {
                    LaunchedEffect(pageCount) { if (pageCount <= 1) play.requestFocus() }
                    HeroIndicator(
                        pageIndex, pageCount, onPageChange, focused = choosingPage, onConfirm = { play.requestFocus() },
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

/** The dots form one control. A held key entering from Favorite must not turn a page. */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun HeroIndicator(
    page: Int,
    count: Int,
    onChange: (Int) -> Unit,
    focused: Boolean,
    onConfirm: () -> Unit,
    modifier: Modifier,
) {
    val description = stringResource(R.string.home_hero_page_description, page + 1, count)
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.height(40.dp)
            .semantics { contentDescription = description }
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
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() }, indication = null,
                role = Role.Button, onClick = onConfirm,
            )
            .padding(horizontal = 12.dp),
    ) {
        CarouselDefaults.IndicatorRow(count, page, spacing = 1.dp) { active ->
            val highlight = focused && active
            Box(
                modifier = Modifier.size(14.dp).then(
                    if (highlight) Modifier.border(1.5.dp, NovumPalette.Paper, CircleShape) else Modifier,
                ),
                contentAlignment = Alignment.Center,
            ) {
                val color = if (active) NovumPalette.Paper else NovumPalette.IndicatorInactive
                Box(Modifier.size(if (highlight) 7.dp else 6.dp).background(color, CircleShape))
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
        border = novumButtonBorder(primary),
        shape = ButtonDefaults.shape(NovumShapes.Pill),
        scale = ButtonDefaults.scale(focusedScale = NovumFocusTokens.ButtonScale, pressedScale = 1f),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
        colors = novumButtonColors(primary),
        content = content,
    )
}

internal fun adaptiveHeroInfoZoneHeight(windowHeight: Dp): Dp = (windowHeight * 0.62f).coerceIn(300.dp, 680.dp)

@Composable
private fun formatRuntime(minutes: Int): String = when {
    minutes < 60 -> stringResource(R.string.media_runtime_minutes, minutes)
    minutes % 60 == 0 -> stringResource(R.string.media_runtime_hours, minutes / 60)
    else -> stringResource(R.string.media_runtime_hours_minutes, minutes / 60, minutes % 60)
}
