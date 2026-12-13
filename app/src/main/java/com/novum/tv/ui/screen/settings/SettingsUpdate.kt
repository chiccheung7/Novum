package com.novum.tv.ui.screen.settings

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.novum.tv.core.designsystem.R
import com.novum.tv.ui.component.LocalNovumToast
import com.novum.tv.ui.component.NovumConfirmDialog
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumType
import com.novum.tv.update.InstallResult
import com.novum.tv.update.UpdateError
import com.novum.tv.update.UpdatePhase
import com.novum.tv.update.UpdateState
import com.novum.tv.update.openUpdateInstaller
import java.util.Locale

@Composable
internal fun SettingsUpdate(
    state: UpdateState,
    onCheck: () -> Unit,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
) {
    // A confirmation belongs to the phase/release that opened it. A background
    // completion or retry must not resurrect a previous dialog on a later download.
    var confirmDownload by remember(state.phase, state.release?.version) { mutableStateOf(false) }
    var confirmCancel by remember(state.phase) { mutableStateOf(false) }
    val context = LocalContext.current
    val toast = LocalNovumToast.current
    val permissionMessage = stringResource(R.string.update_install_permission)
    val installError = stringResource(R.string.update_install_unavailable)
    val progress = if ((state.release?.size ?: 0) > 0) {
        (state.downloadedBytes.toDouble() / state.release!!.size).toFloat().coerceIn(0f, 1f)
    } else 0f
    val value = when (state.phase) {
        UpdatePhase.Idle -> stringResource(R.string.update_check_action)
        UpdatePhase.Checking -> stringResource(R.string.update_checking)
        UpdatePhase.Current -> stringResource(R.string.update_current)
        UpdatePhase.Available -> stringResource(R.string.update_available, state.release?.version.orEmpty())
        UpdatePhase.Downloading -> stringResource(R.string.update_downloading, (progress * 100).toInt())
        UpdatePhase.Ready -> stringResource(R.string.update_ready)
        UpdatePhase.Failed -> stringResource(R.string.update_retry)
    }
    state.error?.let { error ->
        Text(
            text = stringResource(when (error) {
                UpdateError.Network -> R.string.update_error_network
                UpdateError.RateLimited -> R.string.update_error_rate
                UpdateError.NoCompatibleApk -> R.string.update_error_asset
                UpdateError.InvalidApk -> R.string.update_error_apk
                UpdateError.Storage -> R.string.update_error_storage
            }),
            modifier = Modifier.padding(horizontal = 20.dp),
            style = NovumType.Caption,
            color = NovumPalette.PaperMuted,
        )
    }
    SettingRow(
        label = stringResource(R.string.update_check),
        value = value,
        modifier = Modifier.semantics {
            if (state.phase == UpdatePhase.Downloading) progressBarRangeInfo = ProgressBarRangeInfo(progress, 0f..1f)
        },
        onAction = {
            when (state.phase) {
                UpdatePhase.Checking -> Unit
                UpdatePhase.Downloading -> confirmCancel = true
                UpdatePhase.Available -> confirmDownload = true
                UpdatePhase.Ready -> {
                    when (state.apk?.let { openUpdateInstaller(context, it) } ?: InstallResult.Unavailable) {
                        InstallResult.PermissionRequired -> toast.show(permissionMessage)
                        InstallResult.Unavailable -> toast.show(installError)
                        InstallResult.Opened -> Unit
                    }
                }
                UpdatePhase.Failed -> if (state.release != null) confirmDownload = true else onCheck()
                else -> onCheck()
            }
        },
    )
    if (confirmDownload && state.release != null) {
        val notes = remember(state.release.notes) { formatUpdateReleaseNotes(state.release.notes) }
        NovumConfirmDialog(
            title = stringResource(R.string.update_download_title),
            message = stringResource(R.string.update_download_message,
                state.release.version,
                String.format(Locale.US, "%.1f", state.release.size / (1024.0 * 1024)),
                notes.ifBlank { stringResource(R.string.update_notes_empty) }),
            confirmText = stringResource(R.string.update_download),
            cancelText = stringResource(R.string.update_later),
            onConfirm = { confirmDownload = false; onDownload() },
            onCancel = { confirmDownload = false },
        )
    }
    if (confirmCancel && state.phase == UpdatePhase.Downloading) {
        NovumConfirmDialog(
            title = stringResource(R.string.update_cancel_title),
            message = stringResource(R.string.update_cancel_message),
            confirmText = stringResource(R.string.update_cancel),
            cancelText = stringResource(R.string.update_continue),
            onConfirm = { confirmCancel = false; onCancelDownload() },
            onCancel = { confirmCancel = false },
        )
    }
}
