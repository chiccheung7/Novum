package com.novum.tv.ui.screen.settings

import android.content.res.Resources
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Text
import com.novum.tv.core.designsystem.R
import com.novum.tv.data.repository.team.TeamMemberDraft
import com.novum.tv.data.repository.team.TeamMemberQuery
import com.novum.tv.data.repository.team.TeamValidation
import com.novum.tv.data.repository.team.teamBoolean
import com.novum.tv.data.repository.team.teamLong
import com.novum.tv.data.repository.team.teamText
import com.novum.tv.ui.component.NovumConfirmDialog
import com.novum.tv.ui.component.NovumInitialFocus
import com.novum.tv.ui.component.NovumTextField
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumShapes
import com.novum.tv.ui.theme.NovumType
import java.time.Instant
import java.time.OffsetDateTime
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonObject

private enum class TeamPage { Credentials, Overview, Members, Member, Create, Edit, Password, Traffic, Settings, Covers }
private class TeamConfirmation(val title: String, val message: String, val confirm: String, val action: () -> Unit)

/** Independent settings section; the playback account and its navigation are never replaced. */
@Composable
internal fun UhdTeamSettings(
    viewModel: UhdTeamViewModel = hiltViewModel(),
    onPageChanged: () -> Unit = {},
    allowInitialFocus: Boolean = true,
) {
    val resources = LocalResources.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    var page by remember { mutableStateOf(TeamPage.Overview) }
    var contentFocused by remember { mutableStateOf(false) }
    val visiblePage = if (page == TeamPage.Overview && !state.authorization.connected) TeamPage.Credentials else page
    val pageFocus = remember { FocusRequester() }
    // Internal destinations replace the focused node. Hand focus to their first
    // control; normal loading and feedback updates must keep the user's position.
    if (allowInitialFocus) {
        NovumInitialFocus(pageFocus, key = visiblePage to (visiblePage == TeamPage.Overview && state.team != null))
    }
    var afterSuccess by remember { mutableStateOf<TeamPage?>(null) }
    var confirmation by remember { mutableStateOf<TeamConfirmation?>(null) }
    fun navigate(target: TeamPage) { if (!state.loading) { viewModel.clearFeedback(); page = target } }
    fun back() {
        confirmation = null
        // The request may finish after the user has returned to a parent page.
        // Its success can update data, but must not repeat the abandoned navigation.
        afterSuccess = null
        page = when (page) {
            TeamPage.Member, TeamPage.Create -> TeamPage.Members
            TeamPage.Edit, TeamPage.Password, TeamPage.Traffic -> TeamPage.Member
            TeamPage.Members, TeamPage.Settings, TeamPage.Covers, TeamPage.Credentials ->
                TeamPage.Overview
            else -> TeamPage.Overview
        }
    }
    BackHandler(enabled = page != TeamPage.Overview && confirmation == null && contentFocused) { back() }
    LaunchedEffect(visiblePage) { onPageChanged() }
    LaunchedEffect(state.loading, state.notice, state.error) {
        if (!state.loading && afterSuccess != null) {
            if (state.error == null && state.notice != null) page = afterSuccess!!
            afterSuccess = null
        }
    }
    LaunchedEffect(state.authorization.connected) {
        if (!state.authorization.connected) page = TeamPage.Overview
    }
    LaunchedEffect(page, state.authorization.connected) {
        if (page == TeamPage.Members && state.authorization.connected) {
            val ready = viewModel.state.first { !it.loading }
            if (ready.authorization.connected && ready.membersNeedRefresh) viewModel.members()
        }
    }
    Column(
        Modifier.fillMaxWidth().focusRequester(pageFocus).focusGroup()
            .onFocusChanged { contentFocused = it.hasFocus },
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (page != TeamPage.Overview) {
            TeamHeading(when (visiblePage) {
                TeamPage.Credentials -> resources.getString(R.string.uhd_team_connect_title)
                TeamPage.Members -> resources.getString(R.string.uhd_team_members)
                TeamPage.Member -> resources.getString(R.string.uhd_team_member_detail)
                TeamPage.Create -> resources.getString(R.string.uhd_team_create_member_title)
                TeamPage.Edit -> resources.getString(R.string.uhd_team_edit_member_title)
                TeamPage.Password -> resources.getString(R.string.uhd_team_set_password_title)
                TeamPage.Traffic -> resources.getString(R.string.uhd_team_correct_traffic)
                TeamPage.Settings -> resources.getString(R.string.uhd_team_unified_settings)
                TeamPage.Covers -> resources.getString(R.string.uhd_team_covers)
                else -> resources.getString(R.string.uhd_team_title)
            })
        }
        if (state.loading) TeamNote(resources.getString(R.string.uhd_team_processing))
        state.error?.let { Text(it, style = NovumType.Caption, color = NovumPalette.Danger) }
        state.notice?.let { TeamNote(it) }
        if (visiblePage == TeamPage.Overview) TeamPageInfo(visiblePage, state)
        if (page != TeamPage.Overview) {
            SettingRow(resources.getString(R.string.uhd_team_back), resources.getString(R.string.uhd_team_parent_page), { back() })
        }
        val team = state.team
        val member = state.member
        when (visiblePage) {
            TeamPage.Credentials -> TeamSection(resources.getString(R.string.uhd_team_credential_section)) {
                TeamCredentialForm(state, onConnect = { base, key ->
                    afterSuccess = TeamPage.Overview; viewModel.connect(base, key)
                }, onClear = {
                    confirmation = TeamConfirmation(resources.getString(R.string.uhd_team_clear_title), resources.getString(R.string.uhd_team_clear_message), resources.getString(R.string.uhd_team_clear)) {
                        afterSuccess = TeamPage.Overview; viewModel.disconnect(clear = true)
                    }
                })
            }
            TeamPage.Overview -> {
                if (team == null) TeamButton(resources.getString(R.string.uhd_team_load_overview), !state.loading, viewModel::refresh)
                else {
                    TeamSection(resources.getString(R.string.uhd_team_member_permission_section)) {
                        SettingRow(resources.getString(R.string.uhd_team_member_list), resources.getString(R.string.uhd_team_member_list_hint), { navigate(TeamPage.Members) })
                        if (teamMayCreate(team)) SettingRow(resources.getString(R.string.uhd_team_new_member), resources.getString(R.string.uhd_team_new_member_hint), { navigate(TeamPage.Create) })
                        SettingRow(resources.getString(R.string.uhd_team_unified_settings), resources.getString(R.string.uhd_team_unified_settings_hint), { navigate(TeamPage.Settings) })
                        SettingRow(resources.getString(R.string.uhd_team_collection_cover), resources.getString(R.string.uhd_team_cover_actions_hint), { navigate(TeamPage.Covers); viewModel.covers() })
                        SettingRow(resources.getString(R.string.uhd_team_refresh_overview), resources.getString(R.string.uhd_team_query_again), viewModel::refresh)
                    }
                }
                TeamSection(resources.getString(R.string.uhd_team_connection_section)) {
                    SettingRow(resources.getString(R.string.uhd_team_update_credential), resources.getString(R.string.uhd_team_replace_verified), { navigate(TeamPage.Credentials) })
                    SettingRow(resources.getString(R.string.uhd_team_disconnect), resources.getString(R.string.uhd_team_keep_credential), { afterSuccess = TeamPage.Overview; viewModel.disconnect() })
                }
            }
            TeamPage.Members -> TeamSection(resources.getString(R.string.uhd_team_member_filter_section)) {
                TeamMemberList(state, onQuery = viewModel::members,
                    onMore = { viewModel.members(append = true) }, onOpen = { row -> navigate(TeamPage.Member); viewModel.member(row) })
            }
            TeamPage.Member -> if (member != null) {
                TeamSection(resources.getString(R.string.uhd_team_member_actions)) {
                    SettingRow(resources.getString(R.string.uhd_team_edit_member), resources.getString(R.string.uhd_team_changed_fields_only), { navigate(TeamPage.Edit) })
                    SettingRow(resources.getString(R.string.uhd_team_set_password), resources.getString(R.string.uhd_team_revoke_sessions_hint), { navigate(TeamPage.Password) })
                    SettingRow(resources.getString(R.string.uhd_team_correct_traffic), resources.getString(R.string.uhd_team_overwrite_traffic), { navigate(TeamPage.Traffic) })
                    SettingRow(resources.getString(R.string.uhd_team_delete_account), member.teamText("username"), {
                        if (!state.loading) confirmation = TeamConfirmation(resources.getString(R.string.uhd_team_delete_title, member.teamText("username")),
                            resources.getString(R.string.uhd_team_delete_message), resources.getString(R.string.uhd_team_delete_account)) {
                            afterSuccess = TeamPage.Members; viewModel.delete(member)
                        }
                    })
                }
            }
            TeamPage.Create, TeamPage.Edit -> TeamSection(if (page == TeamPage.Create) resources.getString(R.string.uhd_team_new_member_section) else resources.getString(R.string.uhd_team_member_settings)) {
                TeamMemberForm(if (page == TeamPage.Edit) member else null,
                    enabled = !state.loading, onUnchanged = viewModel::unchanged) { draft, changes ->
                    val creating = page == TeamPage.Create
                    val name = if (creating) draft.username.trim() else member?.teamText("username").orEmpty()
                    confirmation = TeamConfirmation(if (creating) resources.getString(R.string.uhd_team_create_title, name) else resources.getString(R.string.uhd_team_save_title, name),
                        if (creating) resources.getString(R.string.uhd_team_create_message, name, draft.expiresAt, draft.trafficGiB)
                        else resources.getString(R.string.uhd_team_save_message, changes.joinToString(resources.getString(R.string.uhd_team_list_separator)) { teamFieldLabel(resources, it) }), if (creating) resources.getString(R.string.uhd_team_create) else resources.getString(R.string.uhd_team_save_changes)) {
                        afterSuccess = TeamPage.Member
                        if (creating) viewModel.create(draft) else member?.let { viewModel.update(it, draft) }
                    }
                }
            }
            TeamPage.Password -> if (member != null) TeamSection(resources.getString(R.string.uhd_team_password_section)) {
                TeamPasswordForm(!state.loading) { password ->
                    confirmation = TeamConfirmation(resources.getString(R.string.uhd_team_password_title, member.teamText("username")), resources.getString(R.string.uhd_team_password_message), resources.getString(R.string.uhd_team_set_revoke)) {
                        afterSuccess = TeamPage.Member; viewModel.password(member, password)
                    }
                }
            }
            TeamPage.Traffic -> if (member != null) TeamSection(resources.getString(R.string.uhd_team_traffic_section)) {
                TeamTrafficForm(member, !state.loading, viewModel::unchanged) { value, bytes ->
                    confirmation = TeamConfirmation(resources.getString(R.string.uhd_team_traffic_title, member.teamText("username")),
                        resources.getString(R.string.uhd_team_traffic_message, value, bytes), resources.getString(R.string.uhd_team_overwrite_traffic)) {
                        afterSuccess = TeamPage.Member; viewModel.traffic(member, value)
                    }
                }
            }
            TeamPage.Settings -> (team?.get("settings") as? JsonObject)?.let { original -> TeamSection(resources.getString(R.string.uhd_team_unified_section)) {
                TeamUnifiedForm(original, !state.loading, viewModel::unchanged) { limit, download, changes ->
                    val scope = buildList {
                        if ("active_video_delivery_limit" in changes) add(resources.getString(R.string.uhd_team_delivery_scope))
                        if ("allow_download" in changes) add(resources.getString(R.string.uhd_team_download_scope))
                    }.joinToString(resources.getString(R.string.uhd_team_scope_separator))
                    confirmation = TeamConfirmation(resources.getString(R.string.uhd_team_apply_unified), resources.getString(R.string.uhd_team_unified_message, scope), resources.getString(R.string.uhd_team_confirm_overwrite)) {
                        afterSuccess = TeamPage.Overview; viewModel.settings(original, limit, download)
                    }
                }
            } }
            TeamPage.Covers -> {
                TeamSection(resources.getString(R.string.uhd_team_cover_actions_hint)) {
                    state.covers.forEach { cover ->
                        val name = cover.teamText("name")
                        val custom = cover.teamBoolean("has_custom_cover")
                        SettingsRow(
                            label = resources.getString(R.string.uhd_team_cover_preview, name),
                            value = resources.getString(if (custom) R.string.uhd_team_custom_cover else R.string.uhd_team_public_cover),
                            onAction = { viewModel.preview(cover) },
                            enabled = !state.loading,
                        )
                        if (custom) SettingsRow(
                            label = resources.getString(R.string.uhd_team_reset_public_cover),
                            value = name,
                            onAction = {
                                confirmation = TeamConfirmation(resources.getString(R.string.uhd_team_cover_reset_title, name), resources.getString(R.string.uhd_team_reset_cover_message), resources.getString(R.string.uhd_team_reset_public_cover)) { viewModel.resetCover(cover) }
                            },
                            enabled = !state.loading,
                        )
                    }
                    TeamButton(resources.getString(R.string.uhd_team_refresh_covers), !state.loading, viewModel::covers)
                }
                if (state.previews.isNotEmpty()) TeamSection(resources.getString(R.string.uhd_team_covers), readOnly = true, showHeading = false) {
                    state.covers.forEach { cover -> state.previews[cover.teamText("id")]?.let { bitmap ->
                        Image(bitmap.asImageBitmap(), contentDescription = resources.getString(R.string.uhd_team_cover_description, cover.teamText("name")), modifier = Modifier.heightIn(max = 220.dp).fillMaxWidth())
                    } }
                }
            }
        }
        if (visiblePage != TeamPage.Overview) TeamPageInfo(visiblePage, state)
    }
    confirmation?.let { current -> NovumConfirmDialog(current.title, current.message, current.confirm, resources.getString(R.string.uhd_team_cancel),
        onConfirm = { confirmation = null; if (!state.loading) current.action() }, onCancel = { confirmation = null }) }
}

@Composable
private fun TeamCredentialForm(state: TeamSettingsState, onConnect: (String, String) -> Unit, onClear: () -> Unit) {
    val resources = LocalResources.current
    var base by remember(state.authorization.baseUrl) { mutableStateOf(state.authorization.baseUrl) }
    var key by remember { mutableStateOf("") }
    NovumTextField(base, { base = it }, resources.getString(R.string.uhd_team_team_api_address), placeholder = resources.getString(R.string.uhd_team_team_api_placeholder))
    NovumTextField(key, { key = it }, resources.getString(R.string.uhd_team_platform_api_key), isPassword = true,
        placeholder = if (state.authorization.hasCredential && base.trimEnd('/') == state.authorization.baseUrl) resources.getString(R.string.uhd_team_reuse_key) else resources.getString(R.string.uhd_team_key_placeholder))
    TeamButton(if (state.authorization.connected) resources.getString(R.string.uhd_team_verify_update) else resources.getString(R.string.uhd_team_verify_connect), !state.loading) { onConnect(base, key) }
    if (state.authorization.hasCredential) TeamButton(resources.getString(R.string.uhd_team_clear_title), !state.loading, onClear)
}

@Composable
internal fun TeamMemberList(state: TeamSettingsState, onQuery: (TeamMemberQuery, Boolean) -> Unit,
    onMore: () -> Unit, onOpen: (JsonObject) -> Unit) {
    val resources = LocalResources.current
    var keyword by remember(state.query.keyword) { mutableStateOf(state.query.keyword) }
    NovumTextField(keyword, { keyword = it.take(128) }, resources.getString(R.string.uhd_team_search_username), placeholder = resources.getString(R.string.uhd_team_search_placeholder))
    TeamButton(resources.getString(R.string.uhd_team_search), !state.loading) { onQuery(state.query.copy(keyword = keyword), false) }
    SettingRow(resources.getString(R.string.uhd_team_expiry_filter), when (state.query.expired) { true -> resources.getString(R.string.uhd_team_expired); false -> resources.getString(R.string.uhd_team_not_expired); null -> resources.getString(R.string.uhd_team_all) }, {
        if (!state.loading) onQuery(state.query.copy(expired = when (state.query.expired) { null -> false; false -> true; true -> null }), false)
    })
    SettingRow(resources.getString(R.string.uhd_team_sort_field), when (state.query.sortBy) { "expires_at" -> resources.getString(R.string.uhd_team_expiry); "traffic_used_bytes" -> resources.getString(R.string.uhd_team_traffic_used); else -> resources.getString(R.string.uhd_team_member_id) }, {
        if (!state.loading) onQuery(state.query.copy(sortBy = when (state.query.sortBy) { "id" -> "expires_at"; "expires_at" -> "traffic_used_bytes"; else -> "id" }), false)
    })
    SettingRow(resources.getString(R.string.uhd_team_sort_direction), if (state.query.ascending) resources.getString(R.string.uhd_team_ascending) else resources.getString(R.string.uhd_team_descending), { if (!state.loading) onQuery(state.query.copy(ascending = !state.query.ascending), false) })
    if (state.membersNeedRefresh) return
    val membersScroll = rememberLazyListState()
    LaunchedEffect(state.query) { membersScroll.scrollToItem(0) }
    // The settings form itself scrolls; bound this viewport so only visible member rows
    // are composed, including after multiple pages have been appended.
    LazyColumn(
        modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp).testTag("team-members"),
        state = membersScroll,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(state.members, key = { it.teamText("id") }) { member ->
            SettingRow(member.teamText("username"),
                resources.getString(R.string.uhd_team_member_summary, formatAccountDateTime(member.teamText("expires_at")), gib(member.teamLong("traffic_used_bytes"))), { if (!state.loading) onOpen(member) })
        }
        if (state.nextCursor != null) item(key = "more") {
            TeamButton(resources.getString(R.string.uhd_team_more_members), !state.loading, onMore)
        }
    }
}

@Composable private fun TeamMemberInfo(member: JsonObject) {
    val resources = LocalResources.current
    TeamInfo(resources.getString(R.string.uhd_team_username), member.teamText("username"))
    TeamInfo(resources.getString(R.string.uhd_team_expiry), formatAccountDateTime(member.teamText("expires_at")))
    TeamInfo(resources.getString(R.string.uhd_team_current_traffic), "${gib(member.teamLong("traffic_used_bytes"))} / ${gib(member.teamLong("traffic_limit_bytes"))}")
    TeamInfo(resources.getString(R.string.uhd_team_renew_day), member.teamLong("renew_day").toString())
    TeamInfo(resources.getString(R.string.uhd_team_simultaneous_playback), member.teamLong("active_video_delivery_limit").let { if (it == 0L) resources.getString(R.string.uhd_team_unlimited) else it.toString() })
    TeamInfo(resources.getString(R.string.uhd_team_download_permission), if (member.teamBoolean("allow_download")) resources.getString(R.string.uhd_team_allow) else resources.getString(R.string.uhd_team_deny))
    TeamInfo(resources.getString(R.string.uhd_team_session_count), member.teamLong("session_count").toString())
    TeamNote(resources.getString(R.string.uhd_team_session_count_hint))
}

@Composable
private fun TeamPageInfo(page: TeamPage, state: TeamSettingsState) {
    val resources = LocalResources.current
    val team = state.team
    val member = state.member
    when (page) {
        TeamPage.Credentials -> TeamSection(resources.getString(R.string.uhd_team_credential_section), readOnly = true, showHeading = false) {
            TeamNote(resources.getString(R.string.uhd_team_credential_hint))
        }
        TeamPage.Overview -> {
            team?.let {
                TeamSection(resources.getString(R.string.uhd_team_overview), readOnly = true) {
                    TeamInfo(resources.getString(R.string.uhd_team_owner_expiry), formatAccountDateTime(it.teamText("expires_at")))
                    TeamInfo(resources.getString(R.string.uhd_team_occupied_slots), "${it.teamLong("member_count")} / ${if (it.teamLong("member_limit") == 0L) resources.getString(R.string.uhd_team_unlimited) else it.teamLong("member_limit")}")
                    TeamInfo(resources.getString(R.string.uhd_team_traffic_period), "${gib(it.teamLong("traffic_used_bytes"))} / ${gib(it.teamLong("traffic_limit_bytes"))}")
                    TeamInfo(resources.getString(R.string.uhd_team_renew_day), it.teamLong("renew_day").toString())
                    TeamNote(resources.getString(R.string.uhd_team_overview_hint))
                    if (!teamMayCreate(it)) TeamNote(resources.getString(R.string.uhd_team_create_unavailable))
                }
            }
            TeamSection(resources.getString(R.string.uhd_team_connection_section), readOnly = true, showHeading = false) {
                TeamInfo(resources.getString(R.string.uhd_team_api_address), state.authorization.baseUrl)
                TeamInfo(resources.getString(R.string.uhd_team_credential), resources.getString(R.string.uhd_team_credential_mask))
            }
        }
        TeamPage.Members -> if (!state.membersNeedRefresh) TeamSection(resources.getString(R.string.uhd_team_member_filter_section), readOnly = true, showHeading = false) {
            TeamNote(resources.getString(R.string.uhd_team_members_loaded, state.members.size))
            if (state.members.isEmpty() && !state.loading) TeamNote(resources.getString(R.string.uhd_team_members_empty))
        }
        TeamPage.Member -> if (member != null) {
            TeamSection(resources.getString(R.string.uhd_team_member_overview), readOnly = true) { TeamMemberInfo(member) }
        } else TeamNote(resources.getString(R.string.uhd_team_select_member_hint))
        TeamPage.Create, TeamPage.Edit -> TeamSection(
            resources.getString(if (page == TeamPage.Create) R.string.uhd_team_new_member_section else R.string.uhd_team_member_settings),
            readOnly = true,
            showHeading = false,
        ) {
            if (page == TeamPage.Edit) member?.let { TeamInfo(resources.getString(R.string.uhd_team_target_member), it.teamText("username")) }
            TeamNote(resources.getString(R.string.uhd_team_member_form_hint))
        }
        TeamPage.Password -> if (member != null) TeamSection(resources.getString(R.string.uhd_team_password_section), readOnly = true, showHeading = false) {
            TeamInfo(resources.getString(R.string.uhd_team_target_member), member.teamText("username"))
            TeamNote(resources.getString(R.string.uhd_team_password_hint))
        }
        TeamPage.Traffic -> if (member != null) TeamSection(resources.getString(R.string.uhd_team_traffic_section), readOnly = true, showHeading = false) {
            TeamInfo(resources.getString(R.string.uhd_team_target_member), member.teamText("username"))
            TeamInfo(resources.getString(R.string.uhd_team_current_used_traffic), gib(member.teamLong("traffic_used_bytes")))
            TeamNote(resources.getString(R.string.uhd_team_traffic_hint))
        }
        TeamPage.Settings -> TeamSection(resources.getString(R.string.uhd_team_unified_section), readOnly = true, showHeading = false) {
            TeamNote(resources.getString(R.string.uhd_team_unified_delivery_hint))
            TeamNote(resources.getString(R.string.uhd_team_unified_download_hint))
        }
        TeamPage.Covers -> TeamSection(resources.getString(R.string.uhd_team_covers), readOnly = true, showHeading = false) {
            TeamNote(resources.getString(R.string.uhd_team_covers_hint))
            if (state.covers.isEmpty() && !state.loading) TeamNote(resources.getString(R.string.uhd_team_covers_empty))
        }
    }
}

@Composable
private fun TeamMemberForm(original: JsonObject?, enabled: Boolean, onUnchanged: () -> Unit,
    onSubmit: (TeamMemberDraft, Set<String>) -> Unit) {
    val resources = LocalResources.current
    var draft by remember(original?.teamText("id")) { mutableStateOf(original?.let(TeamValidation::memberDraft) ?: TeamMemberDraft()) }
    var error by remember { mutableStateOf<String?>(null) }
    if (original == null) {
        NovumTextField(draft.username, { draft = draft.copy(username = it) }, resources.getString(R.string.uhd_team_username_label))
        NovumTextField(draft.password, { draft = draft.copy(password = it) }, resources.getString(R.string.uhd_team_password_label), isPassword = true)
    }
    NovumTextField(draft.expiresAt, { draft = draft.copy(expiresAt = it) }, resources.getString(R.string.uhd_team_absolute_expiry), placeholder = "YYYY-MM-DDTHH:mm:ss+08:00")
    NovumTextField(draft.trafficGiB, { draft = draft.copy(trafficGiB = it) }, resources.getString(R.string.uhd_team_quota_label), keyboardType = KeyboardType.Decimal)
    NovumTextField(draft.renewDay, { draft = draft.copy(renewDay = it) }, resources.getString(R.string.uhd_team_renew_day_label), placeholder = if (original == null) resources.getString(R.string.uhd_team_renew_day_default) else null, keyboardType = KeyboardType.Number)
    NovumTextField(draft.deliveryLimit, { draft = draft.copy(deliveryLimit = it) }, resources.getString(R.string.uhd_team_delivery_label), placeholder = if (original == null) resources.getString(R.string.uhd_team_plan_default) else null, keyboardType = KeyboardType.Number)
    if (original == null) SettingRow(resources.getString(R.string.uhd_team_download_permission), when (draft.allowDownload) { null -> resources.getString(R.string.uhd_team_copy_plan); true -> resources.getString(R.string.uhd_team_allow); false -> resources.getString(R.string.uhd_team_deny) }, {
        draft = draft.copy(allowDownload = when (draft.allowDownload) { null -> true; true -> false; false -> null })
    }) else SettingsSwitchRow(text = resources.getString(R.string.uhd_team_allow_download), checked = draft.allowDownload == true, onCheckedChange = { draft = draft.copy(allowDownload = it) })
    error?.let { Text(it, style = NovumType.Caption, color = NovumPalette.Danger) }
    TeamButton(if (original == null) resources.getString(R.string.uhd_team_create) else resources.getString(R.string.uhd_team_save_changes), enabled) {
        try {
            val body = if (original == null) TeamValidation.create(draft) else TeamValidation.memberPatch(original, draft)
            error = null
            if (body.isEmpty()) onUnchanged() else onSubmit(draft, body.keys)
        } catch (exception: IllegalArgumentException) { error = exception.message }
    }
}

@Composable
private fun TeamPasswordForm(enabled: Boolean, onSubmit: (String) -> Unit) {
    val resources = LocalResources.current
    var value by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    NovumTextField(value, { value = it }, resources.getString(R.string.uhd_team_new_password), isPassword = true)
    error?.let { Text(it, style = NovumType.Caption, color = NovumPalette.Danger) }
    TeamButton(resources.getString(R.string.uhd_team_set_new_password), enabled) { try { onSubmit(TeamValidation.password(value)); error = null } catch (exception: IllegalArgumentException) { error = exception.message } }
}

@Composable
private fun TeamTrafficForm(member: JsonObject, enabled: Boolean, onUnchanged: () -> Unit, onSubmit: (String, Long) -> Unit) {
    val resources = LocalResources.current
    var value by remember(member.teamText("id")) { mutableStateOf(TeamValidation.bytesToGiB(member.teamLong("traffic_used_bytes"))) }
    var error by remember { mutableStateOf<String?>(null) }
    NovumTextField(value, { value = it }, resources.getString(R.string.uhd_team_corrected_traffic_label), keyboardType = KeyboardType.Decimal)
    error?.let { Text(it, style = NovumType.Caption, color = NovumPalette.Danger) }
    TeamButton(resources.getString(R.string.uhd_team_correct_traffic), enabled) {
        try {
            val bytes = TeamValidation.gibToBytes(value, 0, 4_294_967_296_000L)
            error = null
            if (bytes == member.teamLong("traffic_used_bytes")) onUnchanged() else onSubmit(value, bytes)
        } catch (exception: IllegalArgumentException) { error = exception.message }
    }
}

@Composable
private fun TeamUnifiedForm(original: JsonObject, enabled: Boolean, onUnchanged: () -> Unit,
    onSubmit: (String, Boolean, Set<String>) -> Unit) {
    val resources = LocalResources.current
    var limit by remember(original) { mutableStateOf(original.teamLong("active_video_delivery_limit").toString()) }
    var download by remember(original) { mutableStateOf(original.teamBoolean("allow_download")) }
    var error by remember { mutableStateOf<String?>(null) }
    NovumTextField(limit, { limit = it }, resources.getString(R.string.uhd_team_unified_delivery_label), keyboardType = KeyboardType.Number)
    SettingsSwitchRow(text = resources.getString(R.string.uhd_team_unified_download), checked = download, onCheckedChange = { download = it })
    error?.let { Text(it, style = NovumType.Caption, color = NovumPalette.Danger) }
    TeamButton(resources.getString(R.string.uhd_team_apply_changes), enabled) {
        try {
            val patch = TeamValidation.settingsPatch(original, limit, download)
            error = null
            if (patch.isEmpty()) onUnchanged() else onSubmit(limit, download, patch.keys)
        } catch (exception: IllegalArgumentException) { error = exception.message }
    }
}

@Composable private fun TeamHeading(value: String) = SettingsGroupHeading(value)
@Composable private fun TeamNote(value: String) = Text(value, style = NovumType.Caption,
    color = NovumPalette.PaperMuted, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
@Composable
private fun TeamSection(
    title: String,
    readOnly: Boolean = false,
    showHeading: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier.fillMaxWidth()
            .then(if (readOnly) Modifier.onFocusChanged { focused = it.isFocused }
                .semantics { contentDescription = title }.focusable() else Modifier)
            .border(2.dp, if (focused) NovumPalette.Paper else Color.Transparent, NovumShapes.Card),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (showHeading) SettingsGroupHeading(title)
        content()
    }
}
@Composable private fun TeamInfo(label: String, value: String) {
    InfoRow(label, value)
}
@Composable private fun TeamButton(label: String, enabled: Boolean, action: () -> Unit) {
    SettingsRow(label = label, value = "", onAction = action, enabled = enabled)
}
private fun teamMayCreate(team: JsonObject): Boolean = runCatching {
    OffsetDateTime.parse(team.teamText("expires_at")).toInstant().isAfter(Instant.now()) &&
        (team.teamLong("member_limit") == 0L || team.teamLong("member_count") < team.teamLong("member_limit"))
}.getOrDefault(false)
private fun teamFieldLabel(resources: Resources, key: String): String = when (key) {
    "expires_at" -> resources.getString(R.string.uhd_team_expiry); "traffic_limit_bytes" -> resources.getString(R.string.uhd_team_quota); "renew_day" -> resources.getString(R.string.uhd_team_reset_day)
    "active_video_delivery_limit" -> resources.getString(R.string.uhd_team_simultaneous_playback); "allow_download" -> resources.getString(R.string.uhd_team_download_permission); else -> key
}
