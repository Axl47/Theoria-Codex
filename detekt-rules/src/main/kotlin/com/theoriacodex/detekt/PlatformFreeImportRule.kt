package com.theoriacodex.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import org.jetbrains.kotlin.psi.KtImportDirective

abstract class ForbiddenImportRule(
    config: Config,
    description: String,
    private val forbiddenPackages: List<String>,
    private val scope: String,
) : Rule(config, description) {
    override fun visitImportDirective(importDirective: KtImportDirective) {
        super.visitImportDirective(importDirective)
        val imported = importDirective.importedFqName?.asString() ?: return
        val forbidden = forbiddenPackages.firstOrNull { imported == it || imported.startsWith("$it.") } ?: return
        report(Finding(Entity.from(importDirective), "Keep $forbidden out of $scope."))
    }
}

class PlatformFreeImportRule(config: Config) : ForbiddenImportRule(
    config,
    "Platform-free code imports no Android, Compose, lifecycle, Room, Media3, Coil or source adapter types.",
    listOf("android", "androidx.compose", "androidx.lifecycle", "androidx.room", "androidx.media3", "coil", "coil3", "com.theoriacodex.sources"),
    "platform-free code",
)

class OnDeviceImageImportRule(config: Config) : ForbiddenImportRule(
    config,
    "Code holding a shared picture imports no network client, image loader, app container or source adapter types.",
    listOf("okhttp3", "java.net", "javax.net", "android.net.http", "io.ktor", "retrofit2", "coil", "coil3", "com.theoriacodex.app.network", "com.theoriacodex.app.di", "com.theoriacodex.sources"),
    "code that holds a shared picture",
)

class WindowClipboardImportRule(config: Config) : Rule(
    config,
    "Dialogs and bottom sheets open through ui-kit's windows, which pass App Lock's clipboard into the new window.",
) {
    override fun visitImportDirective(importDirective: KtImportDirective) {
        super.visitImportDirective(importDirective)
        val imported = importDirective.importedFqName?.asString() ?: return
        val raw = if (importDirective.isAllUnder) imported in WINDOW_PACKAGES else imported in RAW_WINDOWS
        if (raw) report(Finding(Entity.from(importDirective), "Open dialogs and sheets through ui-kit's Theoria windows, not $imported."))
    }

    private companion object {
        val RAW_WINDOWS = setOf(
            "androidx.compose.ui.window.Dialog",
            "androidx.compose.material3.AlertDialog",
            "androidx.compose.material3.BasicAlertDialog",
            "androidx.compose.material3.DatePickerDialog",
            "androidx.compose.material3.TimePickerDialog",
            "androidx.compose.material3.ModalBottomSheet",
        )
        val WINDOW_PACKAGES = setOf("androidx.compose.ui.window", "androidx.compose.material3")
    }
}
