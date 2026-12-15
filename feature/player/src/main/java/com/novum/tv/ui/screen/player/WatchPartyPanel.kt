package com.novum.tv.ui.screen.player

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Text
import com.novum.tv.core.designsystem.R
import com.novum.tv.data.repository.uhd.UhdWatchPartyRepository
import com.novum.tv.data.repository.uhd.WatchPartyState
import com.novum.tv.ui.component.NovumOptionRow
import com.novum.tv.ui.component.NovumSwitchRow
import com.novum.tv.ui.component.NovumTextField
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumType
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.launch

@HiltViewModel
class WatchPartyViewModel @Inject constructor(val repository: UhdWatchPartyRepository) : ViewModel() {
    val state = repository.state
    fun join(invite: String) { viewModelScope.launch { repository.join(invite) } }
    fun create(assetId: String) { viewModelScope.launch { repository.create(assetId) } }
    fun leave(endRoom: Boolean = false) { viewModelScope.launch { repository.leave(endRoom) } }
    fun switchItem(itemId: String, assetId: String?) { viewModelScope.launch { repository.switchItem(itemId, assetId) } }
    fun switchAsset(assetId: String, positionMs: Long, rate: Float, playing: Boolean) {
        repository.switchAsset(assetId, positionMs, rate, playing)
    }
    fun lock(locked: Boolean) { viewModelScope.launch { repository.lock(locked) } }
    fun transfer(userId: String) { viewModelScope.launch { repository.transfer(userId) } }
    fun kick(userId: String) { viewModelScope.launch { repository.kick(userId) } }
}

/** Content only: the host supplies title, back navigation and vertical scrolling. */
@Composable
fun WatchPartyPanel(
    onOpenMedia: (itemId: String, assetId: String, positionMs: Long) -> Unit,
    modifier: Modifier = Modifier,
    createAssetId: String? = null,
    fullPage: Boolean = false,
    viewModel: WatchPartyViewModel = hiltViewModel(),
    introFocus: FocusRequester? = null,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    WatchPartyPanelContent(
        state = state,
        onOpenMedia = onOpenMedia,
        onJoin = viewModel::join,
        onCreate = viewModel::create,
        onLeave = viewModel::leave,
        onLock = viewModel::lock,
        onTransfer = viewModel::transfer,
        onKick = viewModel::kick,
        modifier = modifier,
        createAssetId = createAssetId,
        fullPage = fullPage,
        introFocus = introFocus,
    )
}

@Composable
internal fun WatchPartyPanelContent(
    state: WatchPartyState,
    onOpenMedia: (itemId: String, assetId: String, positionMs: Long) -> Unit,
    onJoin: (String) -> Unit,
    onCreate: (String) -> Unit,
    onLeave: (Boolean) -> Unit,
    onLock: (Boolean) -> Unit,
    onTransfer: (String) -> Unit,
    onKick: (String) -> Unit,
    modifier: Modifier = Modifier,
    createAssetId: String? = null,
    fullPage: Boolean = false,
    introFocus: FocusRequester? = null,
) {
    if (fullPage) {
        WatchPartyPageContent(
            state = state,
            onOpenMedia = onOpenMedia,
            onJoin = onJoin,
            onLeave = onLeave,
            onLock = onLock,
            onTransfer = onTransfer,
            onKick = onKick,
            modifier = modifier,
        )
        return
    }
    // In the player drawer, its category tab keeps initial focus. Avoid requesting
    // a child target here when a room arrives, which would steal focus from that tab.
    var invite by remember { mutableStateOf("") }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // The OSD lacks a category tab. Keep focus on the introduction until a deliberate D-pad move.
        Text(
            stringResource(R.string.party_description), style = NovumType.Body, color = NovumPalette.PaperMuted,
            modifier = if (introFocus != null) Modifier.focusRequester(introFocus).focusable() else Modifier,
        )
        val room = state.room
        if (room == null) {
            if (createAssetId != null) {
                NovumOptionRow(stringResource(R.string.party_create), false, { onCreate(createAssetId) },
                    enabled = !state.busy)
            }
            NovumTextField(
                value = invite,
                onValueChange = { invite = it.filter(Char::isDigit).take(8) },
                label = stringResource(R.string.party_invite_label),
                modifier = Modifier.fillMaxWidth(),
                keyboardType = KeyboardType.Number, imeAction = ImeAction.Done,
            )
            NovumOptionRow(stringResource(if (state.busy) R.string.party_connecting else R.string.party_join),
                false, { onJoin(invite) }, enabled = !state.busy && invite.matches(Regex("[0-9]{8}")))
        } else {
            Text(stringResource(R.string.party_invite_value, room.invite), style = NovumType.Section, color = NovumPalette.Paper)
            Text(stringResource(if (state.isHost) R.string.party_host_controls else R.string.party_member_controls),
                style = NovumType.Body, color = NovumPalette.PaperMuted)
            Text(stringResource(if (state.connected) R.string.party_connected else R.string.party_reconnecting),
                style = NovumType.Caption, color = NovumPalette.PaperMuted)
            NovumOptionRow(stringResource(R.string.party_open_player), false, {
                onOpenMedia(room.media.encodedItemId, room.media.assetId,
                    room.positionAt(System.currentTimeMillis() + state.serverOffsetMs))
            }, enabled = state.connected)
            room.members.forEachIndexed { index, member ->
                key(member.userId) {
                    val label = member.displayLabel(index)
                    WatchPartyMemberRow(
                        name = label,
                        online = member.online,
                        compact = true,
                    )
                    if (state.isHost && member.userId != room.hostId) {
                        if (member.online) NovumOptionRow(stringResource(R.string.party_transfer, label), false,
                            { onTransfer(member.userId) }, enabled = !state.busy)
                        NovumOptionRow(stringResource(R.string.party_kick, label), false,
                            { onKick(member.userId) }, enabled = !state.busy)
                    }
                }
            }
            if (state.isHost) NovumSwitchRow(
                text = stringResource(R.string.party_lock),
                checked = room.locked,
                enabled = !state.busy,
                onCheckedChange = onLock,
                consumeAtBoundary = true,
            )
            // A reconnecting room cannot enter playback. Keep a mounted, enabled target
            // in the navigation order so the remote can still reach its controls.
            NovumOptionRow(stringResource(R.string.party_leave), false, { onLeave(false) },
                enabled = !state.busy)
            if (state.isHost) NovumOptionRow(stringResource(R.string.party_end), false,
                { onLeave(true) }, enabled = !state.busy)
        }
        state.error?.let { error ->
            val resource = when (error) {
                "http401", "session" -> R.string.party_error_login
                "http403" -> R.string.party_error_permission
                "http404", "closed" -> R.string.party_error_closed
                "http409" -> R.string.party_error_conflict
                "http429" -> R.string.party_error_limit
                "removed" -> R.string.party_error_removed
                "replaced" -> R.string.party_error_replaced
                else -> R.string.party_error_network
            }
            Text(stringResource(resource), style = NovumType.Body, color = NovumPalette.PaperMuted)
        }
    }
}
