package com.theoriacodex.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.theoriacodex.app.viewer.ViewerOpenWarmup
import com.theoriacodex.app.viewer.warmVideoConnection
import com.theoriacodex.domain.model.Post
import kotlinx.coroutines.flow.first

@Composable
internal fun rememberFeedCardPress(shell: TheoriaShell): (Post) -> Unit = remember(shell) {
    ViewerOpenWarmup(
        resolutions = shell.sources.postResolutions,
        resolve = { id -> shell.sources.registry.adapterFor(id.source)?.resolvePost(id) },
        quality = { shell.data.settingsRepository.observeSettings().first().viewer.videoQuality },
        warm = shell.appContext::warmVideoConnection,
        scope = shell.scope,
    )::onPress
}
