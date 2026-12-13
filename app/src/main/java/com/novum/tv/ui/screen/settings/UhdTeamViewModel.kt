package com.novum.tv.ui.screen.settings

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.novum.tv.core.designsystem.R
import com.novum.tv.core.result.runCatchingSuspend
import com.novum.tv.data.remote.uhd.team.TeamHttpException
import com.novum.tv.data.repository.team.TeamAuthorizationStatus
import com.novum.tv.data.repository.team.TeamMemberDraft
import com.novum.tv.data.repository.team.TeamMemberQuery
import com.novum.tv.data.repository.team.UhdTeamRepository
import com.novum.tv.data.repository.team.teamText
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

data class TeamSettingsState(
    val authorization: TeamAuthorizationStatus = TeamAuthorizationStatus(), val team: JsonObject? = null,
    val members: List<JsonObject> = emptyList(), val nextCursor: String? = null,
    val query: TeamMemberQuery = TeamMemberQuery(), val member: JsonObject? = null,
    val covers: List<JsonObject> = emptyList(), val previews: Map<String, Bitmap> = emptyMap(),
    val loading: Boolean = false, val error: String? = null, val notice: String? = null,
    val membersNeedRefresh: Boolean = true,
)

@HiltViewModel
class UhdTeamViewModel @Inject constructor(
    private val repository: UhdTeamRepository,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    private val mutable = MutableStateFlow(TeamSettingsState())
    val state = mutable.asStateFlow()
    init { viewModelScope.launch { repository.authorization.catch { error ->
        mutable.value = TeamSettingsState(loading = mutable.value.loading, error = teamErrorMessage(context, error))
    }.collectLatest { authorization ->
        val old = mutable.value
        // The shared preference store can emit an unchanged disconnected status while
        // connect is still verifying credentials. Only the action may release its lock.
        mutable.value = if (!authorization.connected) TeamSettingsState(authorization = authorization,
            loading = old.loading, error = old.error)
            else old.copy(authorization = authorization)
        if (authorization.connected && mutable.value.team == null && !mutable.value.loading) refresh()
    } } }

    fun connect(base: String, key: String) = action {
        val team = repository.connect(base, key)
        mutable.value = TeamSettingsState(authorization = mutable.value.authorization, team = team,
            loading = true, notice = context.getString(R.string.uhd_team_notice_connected))
    }
    fun disconnect(clear: Boolean = false) = action {
        repository.disconnect(clear)
        mutable.value = TeamSettingsState(authorization = if (clear) TeamAuthorizationStatus() else mutable.value.authorization.copy(connected = false),
            loading = true, notice = if (clear) context.getString(R.string.uhd_team_notice_credentials_cleared) else context.getString(R.string.uhd_team_notice_disconnected))
    }
    fun refresh() = action { mutable.value = mutable.value.copy(team = repository.overview()) }
    fun members(query: TeamMemberQuery = mutable.value.query, append: Boolean = false) = action {
        if (append && mutable.value.membersNeedRefresh) return@action
        val cursor = if (append) mutable.value.nextCursor ?: return@action else null
        val result = repository.members(query, cursor)
        val rows = (result["items"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        val next = result.teamText("next_cursor").takeIf { it.isNotBlank() && it != "null" }
        check(next == null || next != cursor) { context.getString(R.string.uhd_team_error_cursor) }
        mutable.value = mutable.value.copy(query = query,
            members = ((if (append) mutable.value.members else emptyList()) + rows).distinctBy { it.teamText("id") },
            nextCursor = next, membersNeedRefresh = false)
    }
    fun member(row: JsonObject) {
        if (mutable.value.loading) return
        mutable.value = mutable.value.copy(member = row)
        action { mutable.value = mutable.value.copy(member = repository.member(row.teamText("id"))) }
    }
    fun create(draft: TeamMemberDraft) = action {
        val member = repository.create(draft)
        mutable.value = mutable.value.copy(member = member, team = null, nextCursor = null,
            membersNeedRefresh = true, notice = context.getString(R.string.uhd_team_notice_member_created))
        refreshOverviewAfterMutation()
    }
    fun update(original: JsonObject, draft: TeamMemberDraft) = action {
        val member = repository.update(original, draft)
        mutable.value = mutable.value.copy(member = member, nextCursor = null,
            membersNeedRefresh = true, notice = context.getString(R.string.uhd_team_notice_member_updated))
    }
    fun password(member: JsonObject, value: String) = action {
        repository.setPassword(member, value)
        mutable.value = mutable.value.copy(member = repository.member(member.teamText("id")), notice = context.getString(R.string.uhd_team_notice_password_set))
    }
    fun traffic(member: JsonObject, gib: String) = action {
        val updated = repository.setTraffic(member, gib)
        mutable.value = mutable.value.copy(member = updated, team = null, nextCursor = null,
            membersNeedRefresh = true, notice = context.getString(R.string.uhd_team_notice_traffic_set))
        refreshOverviewAfterMutation()
    }
    fun delete(member: JsonObject) = action {
        repository.delete(member)
        mutable.value = mutable.value.copy(member = null, members = mutable.value.members.filterNot { it.teamText("id") == member.teamText("id") },
            team = null, nextCursor = null, membersNeedRefresh = true,
            notice = context.getString(R.string.uhd_team_notice_member_deleted))
        refreshOverviewAfterMutation()
    }
    fun settings(original: JsonObject, limit: String, download: Boolean) = action {
        repository.updateSettings(original, limit, download)
        mutable.value = mutable.value.copy(team = null, nextCursor = null,
            membersNeedRefresh = true, notice = context.getString(R.string.uhd_team_notice_settings_updated))
        refreshOverviewAfterMutation()
    }

    private suspend fun refreshOverviewAfterMutation() {
        // A failed follow-up read leaves the overview reloadable after the write has succeeded.
        val team = runCatchingSuspend { repository.overview() }.getOrNull() ?: return
        mutable.value = mutable.value.copy(team = team)
    }
    fun covers() = action { mutable.value = mutable.value.copy(covers = repository.covers()) }
    fun preview(cover: JsonObject) = action {
        val bytes = repository.previewCover(cover.teamText("poster_url"))
        val bitmap = withContext(Dispatchers.Default) {
            val dimensions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, dimensions)
            require(dimensions.outWidth > 0 && dimensions.outHeight > 0 && dimensions.outWidth <= 8192 && dimensions.outHeight <= 8192) { context.getString(R.string.uhd_team_error_preview_size) }
            val options = BitmapFactory.Options().apply {
                var scale = 1
                while (dimensions.outWidth / scale > 512 || dimensions.outHeight / scale > 512) scale *= 2
                inSampleSize = scale
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: error(context.getString(R.string.uhd_team_error_preview_decode))
        }
        mutable.value = mutable.value.copy(previews = mutable.value.previews.entries.toList().takeLast(1).associate { it.toPair() } + (cover.teamText("id") to bitmap))
    }
    fun resetCover(cover: JsonObject) = action {
        repository.resetCover(cover.teamText("id"))
        mutable.value = mutable.value.copy(covers = repository.covers(), previews = emptyMap(), notice = context.getString(R.string.uhd_team_notice_cover_reset))
    }
    fun unchanged() { mutable.value = mutable.value.copy(notice = context.getString(R.string.uhd_team_notice_unchanged), error = null) }
    fun clearFeedback() { mutable.value = mutable.value.copy(notice = null, error = null) }

    private fun action(block: suspend () -> Unit) {
        if (mutable.value.loading) return
        mutable.value = mutable.value.copy(loading = true, error = null, notice = null)
        viewModelScope.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { mutable.value = mutable.value.copy(error = teamErrorMessage(context, error)) }
            finally { mutable.value = mutable.value.copy(loading = false) }
        }
    }
}

private fun teamErrorMessage(context: Context, error: Throwable): String = when (error) {
    is TeamHttpException -> when (error.status) {
        401 -> context.getString(R.string.uhd_team_error_unauthorized)
        403 -> context.getString(R.string.uhd_team_error_forbidden)
        404 -> context.getString(R.string.uhd_team_error_missing)
        409 -> context.getString(R.string.uhd_team_error_conflict)
        429 -> error.retryAfterSeconds
            ?.let { context.getString(R.string.uhd_team_error_rate_limit_wait, it) }
            ?: context.getString(R.string.uhd_team_error_rate_limit)
        503 -> context.getString(R.string.uhd_team_error_unavailable)
        else -> context.getString(R.string.uhd_team_error_other_http, error.status)
    }
    is IllegalArgumentException -> error.message ?: context.getString(R.string.uhd_team_error_invalid)
    else -> context.getString(R.string.uhd_team_error_network)
}
