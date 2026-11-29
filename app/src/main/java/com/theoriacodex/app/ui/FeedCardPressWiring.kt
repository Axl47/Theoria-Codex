package com.theoriacodex.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.theoriacodex.app.viewer.ViewerOpenWarmup
import com.theoriacodex.app.viewer.videoPlaybackInfrastructure
import com.theoriacodex.domain.model.Post

@Composable
internal fun rememberFeedCardPress(shell: TheoriaShell): (Post) -> Unit = remember(shell) {
    val videos = shell.appContext.videoPlaybackInfrastructure()
    ViewerOpenWarmup(
        resolutions = shell.sources.postResolutions,
        resolve = { id -> shell.sources.registry.adapterFor(id.source)?.resolvePost(id) },
        warm = { request -> videos.warm(request) },
        scope = shell.scope,
    )::onPress
}
