package com.novum.tv.update

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import java.io.File

enum class InstallResult { Opened, PermissionRequired, Unavailable }

/** User confirms installation in Android's system UI; downloaded files stay in app-private storage. */
fun openUpdateInstaller(context: Context, apk: File): InstallResult {
    if (!apk.isFile) return InstallResult.Unavailable
    return try {
        if (Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
            context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                "package:${context.packageName}".toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            InstallResult.PermissionRequired
        } else {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", apk)
            context.startActivity(Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
            InstallResult.Opened
        }
    } catch (_: Exception) {
        InstallResult.Unavailable
    }
}
