package com.theoriacodex.app.update

import java.io.File

interface ApkInstaller {
    fun canPresent(): Boolean
    fun hasInstallPermission(): Boolean
    fun prepareInstaller(apkFile: File): () -> Unit
    fun openPermissionSettings()
}
