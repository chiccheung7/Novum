package com.novum.tv.ui.screen.player

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.ListItem
import androidx.tv.material3.ListItemDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import androidx.tv.material3.Text
import com.novum.tv.core.designsystem.R
import com.novum.tv.data.repository.uhd.WatchPartyRoom
import com.novum.tv.data.repository.uhd.WatchPartyState
import com.novum.tv.ui.component.NovumInitialFocus
import com.novum.tv.ui.component.NovumTextField
import com.novum.tv.ui.icon.NovumIcons
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumShapes
import com.novum.tv.ui.theme.NovumType

/** TV action layout: context at the left, one clear remote-control path at the right. */
@Composable
internal fun WatchPartyPageContent(
    state: WatchPartyState,
    onOpenMedia: (String, String, Long) -> Unit,
    onJoin: (String) -> Unit,
    onLeave: (Boolean) -> Unit,
    onLock: (Boolean) -> Unit,
    onTransfer: (String) -> Unit,
    onKick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var invite by rememberSaveable { mutableStateOf("") }
    val initialFocus = remember { FocusRequester() }
    NovumInitialFocus(initialFocus, key = state.room?.id)
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val split = maxWidth >= 680.dp && LocalDensity.current.fontScale <= 1.4f
        val context: @Composable (Modifier) -> Unit = { contextModifier ->
            WatchPartyContext(state, contextModifier)
        }
        val controls: @Composable (Modifier) -> Unit = { controlsModifier ->
            Column(controlsModifier, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                val room = state.room
                if (room == null) {
                    WatchPartyJoinForm(
                        invite = invite,
                        onInviteChange = { invite = it.filter(Char::isDigit).take(8) },
                        busy = state.busy,
                        onJoin = { onJoin(invite) },
                        initialFocus = initialFocus,
                    )
                } else {
                    WatchPartyRoomControls(state, room, initialFocus, onOpenMedia, onLeave, onLock, onTransfer, onKick)
                }
                state.error?.let { error ->
                    Text(stringResource(partyErrorResource(error)), style = NovumType.Body,
                        color = NovumPalette.PaperMuted, modifier = Modifier.padding(horizontal = 16.dp))
                }
            }
        }
        if (split) {
            Row(horizontalArrangement = Arrangement.spacedBy(56.dp)) {
                context(Modifier.weight(.42f).padding(top = 12.dp))
                controls(Modifier.weight(.58f))
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(32.dp)) {
                controls(Modifier.fillMaxWidth())
                context(Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun WatchPartyContext(state: WatchPartyState, modifier: Modifier) {
    val room = state.room
    Column(modifier, verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Icon(NovumIcons.WatchParty, contentDescription = null, Modifier.size(48.dp), tint = NovumPalette.Paper)
        if (room == null) {
            Text(stringResource(R.string.party_page_heading), style = NovumType.Title, color = NovumPalette.Paper)
            Text(stringResource(R.string.party_page_description), style = NovumType.Body, color = NovumPalette.PaperMuted)
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.party_page_room_invite), style = NovumType.Caption, color = NovumPalette.PaperMuted)
                Text(room.invite, style = NovumType.Display, color = NovumPalette.Paper)
                Text(stringResource(if (state.connected) R.string.party_connected else R.string.party_reconnecting),
                    style = NovumType.Caption, color = NovumPalette.PaperMuted)
            }
            Text(stringResource(if (state.isHost) R.string.party_host_controls else R.string.party_member_controls),
                style = NovumType.Body, color = NovumPalette.PaperMuted)
        }
    }
}

@Composable
private fun WatchPartyJoinForm(
    invite: String,
    onInviteChange: (String) -> Unit,
    busy: Boolean,
    onJoin: () -> Unit,
    initialFocus: FocusRequester,
) {
    val canJoin = !busy && invite.matches(Regex("[0-9]{8}"))
    Surface(shape = NovumShapes.Large,
        colors = SurfaceDefaults.colors(containerColor = NovumPalette.InkElevated, contentColor = NovumPalette.Paper)) {
        Column(Modifier.padding(28.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            Text(stringResource(R.string.party_page_join_heading), style = NovumType.Section)
            NovumTextField(
                value = invite,
                onValueChange = onInviteChange,
                label = stringResource(R.string.party_page_join_hint),
                placeholder = stringResource(R.string.party_page_invite_placeholder),
                modifier = Modifier.focusRequester(initialFocus),
                keyboardType = KeyboardType.Number,
                imeAction = ImeAction.Done,
                keyboardActions = KeyboardActions(onDone = { if (canJoin) onJoin() }),
            )
            Button(
                onClick = onJoin,
                enabled = canJoin,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).focusProperties { canFocus = canJoin },
                shape = ButtonDefaults.shape(NovumShapes.Card),
                scale = ButtonDefaults.scale(focusedScale = 1.03f),
                contentPadding = PaddingValues(0.dp),
                colors = ButtonDefaults.colors(
                    containerColor = NovumPalette.SurfaceHigh,
                    contentColor = NovumPalette.Paper,
                    focusedContainerColor = NovumPalette.Paper,
                    focusedContentColor = NovumPalette.Ink,
                    disabledContainerColor = NovumPalette.Surface,
                    disabledContentColor = NovumPalette.PaperFaint,
                ),
            ) {
                Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 12.dp),
                    contentAlignment = Alignment.Center) {
                    Text(stringResource(if (busy) R.string.party_connecting else R.string.party_join), style = NovumType.ButtonLg)
                }
            }
        }
    }
}

@Composable
private fun WatchPartyRoomControls(
    state: WatchPartyState,
    room: WatchPartyRoom,
    initialFocus: FocusRequester,
    onOpenMedia: (String, String, Long) -> Unit,
    onLeave: (Boolean) -> Unit,
    onLock: (Boolean) -> Unit,
    onTransfer: (String) -> Unit,
    onKick: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        WatchPartyAction(
            label = stringResource(R.string.party_open_player),
            enabled = state.connected,
            focusRequester = initialFocus.takeIf { state.connected },
            onClick = { onOpenMedia(room.media.encodedItemId, room.media.assetId,
                room.positionAt(System.currentTimeMillis() + state.serverOffsetMs)) },
        )
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.party_page_members), style = NovumType.BodyStrong, modifier = Modifier.weight(1f),
                color = NovumPalette.Paper)
            Text(stringResource(R.string.party_page_member_count, room.members.size, room.maxMembers),
                style = NovumType.Caption, color = NovumPalette.PaperMuted)
        }
        room.members.forEachIndexed { index, member ->
            key(member.userId) {
                // A member is readable information; it must not advertise an empty click action.
                var focused by remember(member.userId) { mutableStateOf(false) }
                Surface(
                    modifier = Modifier.fillMaxWidth()
                        .then(if (!state.connected && state.busy && index == 0) Modifier.focusRequester(initialFocus) else Modifier)
                        .onFocusChanged { focused = it.isFocused }
                        .semantics(mergeDescendants = true) {}.focusable(),
                    shape = NovumShapes.Card,
                    border = if (focused) Border(BorderStroke(2.dp, NovumPalette.Paper), shape = NovumShapes.Card) else Border.None,
                    colors = SurfaceDefaults.colors(containerColor = Color.Transparent, contentColor = NovumPalette.Paper),
                ) {
                    Text(stringResource(if (member.online) R.string.party_member_online else R.string.party_member_offline,
                        member.name.ifBlank { member.userId }), style = NovumType.Body, modifier = Modifier.padding(16.dp))
                }
                if (state.isHost && member.userId != room.hostId) {
                    if (member.online) WatchPartyAction(stringResource(R.string.party_transfer, member.name),
                        enabled = !state.busy, onClick = { onTransfer(member.userId) })
                    WatchPartyAction(stringResource(R.string.party_kick, member.name),
                        enabled = !state.busy, onClick = { onKick(member.userId) })
                }
            }
        }
        Text(stringResource(R.string.party_page_room_actions), style = NovumType.BodyStrong, color = NovumPalette.Paper,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        if (state.isHost) WatchPartyAction(stringResource(if (room.locked) R.string.party_unlock else R.string.party_lock),
            enabled = !state.busy, onClick = { onLock(!room.locked) })
        WatchPartyAction(stringResource(R.string.party_leave), enabled = !state.busy,
            focusRequester = initialFocus.takeIf { !state.connected && !state.busy }, onClick = { onLeave(false) })
        if (state.isHost) WatchPartyAction(stringResource(R.string.party_end),
            enabled = !state.busy, onClick = { onLeave(true) })
    }
}

@Composable
private fun WatchPartyAction(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    focusRequester: FocusRequester? = null,
) {
    ListItem(
        selected = false,
        enabled = enabled,
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .focusProperties { canFocus = enabled },
        shape = ListItemDefaults.shape(NovumShapes.Card),
        scale = ListItemDefaults.scale(focusedScale = 1.02f),
        colors = ListItemDefaults.colors(
            containerColor = Color.Transparent,
            contentColor = NovumPalette.Paper,
            focusedContainerColor = NovumPalette.Paper,
            focusedContentColor = NovumPalette.Ink,
            disabledContentColor = NovumPalette.PaperFaint,
        ),
        headlineContent = { Text(label, style = NovumType.Body) },
    )
}

private fun partyErrorResource(error: String): Int = when (error) {
    "http401", "session" -> R.string.party_error_login
    "http403" -> R.string.party_error_permission
    "http404", "closed" -> R.string.party_error_closed
    "http409" -> R.string.party_error_conflict
    "http429" -> R.string.party_error_limit
    "removed" -> R.string.party_error_removed
    "replaced" -> R.string.party_error_replaced
    else -> R.string.party_error_network
}
