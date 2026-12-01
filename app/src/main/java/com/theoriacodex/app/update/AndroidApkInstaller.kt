package com.theoriacodex.app.update

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import java.io.File

class AndroidApkInstaller(
    private val context: Context,
    private val isPresentable: () -> Boolean,
    private val launchInstaller: (Intent) -> Unit,
    private val launchSettings: (Intent) -> Unit,
) : ApkInstaller {
    override fun canPresent(): Boolean = isPresentable()

    override fun hasInstallPermission(): Boolean = context.packageManager.canRequestPackageInstalls()

    override fun prepareInstaller(apkFile: File): () -> Unit {
        val contentUri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        val intent = buildApkInstallerIntent(contentUri)
        return { launchInstaller(intent) }
    }

    override fun openPermissionSettings() = launchSettings(buildUnknownSourcesIntent(context.packageName))
}

internal fun buildApkInstallerIntent(contentUri: Uri): Intent {
    return Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(contentUri, APK_MIME_TYPE)
        clipData = ClipData.newRawUri("update_apk", contentUri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

internal fun buildUnknownSourcesIntent(packageName: String): Intent =
    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:$packageName".toUri())

internal const val APK_MIME_TYPE = "application/vnd.android.package-archive"
