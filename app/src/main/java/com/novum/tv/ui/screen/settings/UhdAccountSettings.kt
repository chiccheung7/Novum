package com.novum.tv.ui.screen.settings

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Modifier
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
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumType
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*

data class NativeAccountState(
    val subscription: JsonObject? = null, val traffic: JsonObject? = null,
    val loading: Boolean = false, val error: NovumError? = null,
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
                is NovumResult.Success -> NativeAccountState(result.value.first, result.value.second)
                is NovumResult.Failure -> mutable.value.copy(loading = false, error = result.error)
            }
        }
    }
}

@Composable
internal fun UhdAccountSettings(userName: String, modifier: Modifier = Modifier, viewModel: UhdAccountViewModel = hiltViewModel()) {
    if (!viewModel.available) return
    val state by viewModel.state.collectAsStateWithLifecycle()
    UhdAccountContent(state, modifier, userName, onRefresh = viewModel::refresh)
}

@Composable
internal fun UhdAccountContent(
    state: NativeAccountState,
    modifier: Modifier = Modifier,
    userName: String = "",
    onRefresh: () -> Unit,
) {
    val plan = state.subscription?.get("plan") as? JsonObject
    val planName = plan?.value("name")?.takeIf(String::isNotBlank)
    val expires = formatAccountDateTime(state.subscription?.value("expires_at")).takeUnless { it == "—" }
    val traffic = state.traffic
    val used = traffic?.long("used_bytes")
    val limit = traffic?.long("limit_bytes")
    if (userName.isNotBlank() || planName != null || expires != null || used != null || limit != null) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (userName.isNotBlank()) InfoRow(stringResource(R.string.settings_connection), userName)
            if (planName != null) InfoRow(stringResource(R.string.uhd_account_plan), planName)
            if (expires != null) InfoRow(stringResource(R.string.uhd_account_expires), expires)
            if (used != null || limit != null) InfoRow(stringResource(R.string.uhd_account_remaining_traffic), when {
                traffic.bool("display_unlimited_traffic") == true -> stringResource(R.string.uhd_account_unlimited)
                limit != null -> gib((limit - (used ?: 0L)).coerceAtLeast(0L))
                else -> "—"
            })
        }
    }
    state.error?.let {
        Text(it.userMessage(), style = NovumType.Caption, color = NovumPalette.Danger,
            modifier = Modifier.padding(horizontal = 20.dp))
    }
    SettingsRow(
        label = stringResource(R.string.uhd_account_usage_section),
        value = stringResource(if (state.loading) R.string.uhd_updating else R.string.uhd_refresh),
        onAction = onRefresh,
        modifier = modifier,
    )
}

private fun JsonObject.value(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull?.takeIf { it >= 0 }
private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
internal fun gib(bytes: Long?): String = bytes?.let { String.format(Locale.ROOT, "%.2f GiB", it.toDouble() / 1_073_741_824) } ?: "—"
