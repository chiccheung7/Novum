package com.novum.tv.ui.screen.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Text
import com.novum.tv.core.designsystem.R
import com.novum.tv.core.error.NovumError
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.repository.UhdFeaturesRepository
import com.novum.tv.ui.common.userMessage
import com.novum.tv.ui.component.novumGlassPanel
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumShapes
import com.novum.tv.ui.theme.NovumType
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Instant
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*

data class NativeAccountState(
    val subscription: JsonObject? = null, val traffic: JsonObject? = null,
    val checkedAt: String? = null, val loading: Boolean = false, val error: NovumError? = null,
)

@HiltViewModel
class UhdAccountViewModel @Inject constructor(private val repository: UhdFeaturesRepository) : ViewModel() {
    val available = repository.available
    private val mutable = MutableStateFlow(NativeAccountState())
    val state = mutable.asStateFlow()
    init { if (available) refresh() }
    fun refresh() {
        if (!available || mutable.value.loading) return
        mutable.value = mutable.value.copy(loading = true, error = null)
        viewModelScope.launch {
            mutable.value = when (val result = repository.account()) {
                is NovumResult.Success -> NativeAccountState(result.value.first, result.value.second, Instant.now().toString())
                is NovumResult.Failure -> mutable.value.copy(loading = false, error = result.error)
            }
        }
    }
}

@Composable
internal fun UhdAccountSettings(viewModel: UhdAccountViewModel = hiltViewModel()) {
    if (!viewModel.available) return
    val state by viewModel.state.collectAsStateWithLifecycle()
    UhdAccountContent(state, onRefresh = viewModel::refresh)
}

@Composable
internal fun UhdAccountContent(state: NativeAccountState, onRefresh: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp)) {
        val subscription = state.subscription
        val traffic = state.traffic
        val plan = subscription?.get("plan") as? JsonObject
        AccountSection(stringResource(R.string.uhd_account_usage_section)) {
            AccountInfo(stringResource(R.string.uhd_account_plan), plan?.value("name") ?: if (state.loading) stringResource(R.string.uhd_loading) else "—")
            AccountInfo(stringResource(R.string.uhd_account_expires), formatAccountDateTime(subscription?.value("expires_at")))
            val used = traffic?.long("used_bytes")
            val limit = traffic?.long("limit_bytes")
            AccountInfo(stringResource(R.string.uhd_account_traffic), when {
                traffic?.bool("display_unlimited_traffic") == true -> stringResource(R.string.uhd_account_traffic_unlimited, gib(used))
                traffic != null -> "${gib(used)} / ${gib(limit)}"
                else -> "—"
            })
            AccountInfo(stringResource(R.string.uhd_account_traffic_updated), formatAccountDateTime(traffic?.value("updated_at")))
        }
        AccountSection(stringResource(R.string.uhd_account_device_section)) {
            AccountInfo(stringResource(R.string.uhd_account_video_limit), subscription?.value("active_video_delivery_limit") ?: "—")
            AccountInfo(stringResource(R.string.uhd_account_device_limit), plan?.value("login_device_limit") ?: "—")
            AccountInfo(stringResource(R.string.uhd_account_download), yesNo(subscription?.bool("allow_download")))
            AccountInfo(stringResource(R.string.uhd_account_auto_renew), yesNo(subscription?.bool("auto_renew")))
        }
        state.error?.let { Text(it.userMessage(), style = NovumType.Caption, color = NovumPalette.Danger) }
        AccountSection(stringResource(R.string.uhd_account_status_section)) {
            AccountInfo(stringResource(R.string.uhd_account_checked), formatAccountDateTime(state.checkedAt))
        }
        SettingRow(label = stringResource(R.string.uhd_account_refresh_label), value = if (state.loading) stringResource(R.string.uhd_updating) else stringResource(R.string.uhd_refresh), onAction = onRefresh)
    }
}

@Composable
private fun AccountSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Column(
        // Read-only blocks also need focus targets on TV: otherwise DPAD jumps over the
        // subscription information to the actions below and cannot scroll back through it.
        modifier = Modifier.fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = title }
            .focusable()
            .novumGlassPanel()
            .border(2.dp, if (focused) NovumPalette.Paper else Color.Transparent, NovumShapes.Large)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, style = NovumType.Caption, color = NovumPalette.Accent)
        content()
    }
}

@Composable
private fun AccountInfo(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(label, style = NovumType.Body, color = NovumPalette.PaperMuted, modifier = Modifier.weight(0.42f))
        Text(value, style = NovumType.Body, color = NovumPalette.Paper, modifier = Modifier.weight(0.58f))
    }
}

private fun JsonObject.value(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull?.takeIf { it >= 0 }
private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
@Composable
private fun yesNo(value: Boolean?): String = when (value) { true -> stringResource(R.string.uhd_yes); false -> stringResource(R.string.uhd_no); null -> "—" }
internal fun gib(bytes: Long?): String = bytes?.let { String.format(Locale.ROOT, "%.2f GiB", it.toDouble() / 1_073_741_824) } ?: "—"
