package dev.livelydesk.ferric.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.runtime.Immutable
import androidx.core.content.FileProvider
import dev.livelydesk.ferric.BuildConfig
import java.io.File

@Immutable
sealed interface ApkInstallStatus {
    data object Idle : ApkInstallStatus

    data class Downloading(val tag: String, val percent: Int?) : ApkInstallStatus

    data class ReadyToInstall(val tag: String, val apkPath: String) : ApkInstallStatus

    data class NeedsInstallPermission(val tag: String, val apkPath: String) : ApkInstallStatus

    data class Installing(val tag: String, val apkPath: String) : ApkInstallStatus

    data class Failed(val tag: String, val message: String) : ApkInstallStatus
}

sealed interface ApkInstallLaunchResult {
    data object Launched : ApkInstallLaunchResult

    data object NeedsPermission : ApkInstallLaunchResult

    data class Error(val message: String) : ApkInstallLaunchResult
}

object InAppApkInstaller {
    private const val APK_MIME_TYPE = "application/vnd.android.package-archive"

    fun normalizeAppVersion(raw: String): String =
        raw.substringBefore('-').trim().ifEmpty { raw.trim() }

    fun canRequestPackageInstalls(context: Context): Boolean =
        runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(false)

    fun buildUnknownSourcesSettingsIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        )

    fun buildInstallApkIntent(context: Context, apkFile: File): Intent {
        val uri = FileProvider.getUriForFile(
            context,
            "${BuildConfig.APPLICATION_ID}.fileprovider",
            apkFile,
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, APK_MIME_TYPE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun launchApkInstaller(context: Context, apkFile: File): ApkInstallLaunchResult {
        if (!apkFile.isFile || apkFile.length() <= 0L) {
            return ApkInstallLaunchResult.Error("Downloaded update package is missing or empty")
        }
        if (!canRequestPackageInstalls(context)) {
            return ApkInstallLaunchResult.NeedsPermission
        }
        return runCatching {
            val intent = buildInstallApkIntent(context, apkFile)
            context.startActivity(intent)
            ApkInstallLaunchResult.Launched
        }.getOrElse { err ->
            ApkInstallLaunchResult.Error(err.message ?: "Unable to launch package installer")
        }
    }
}
