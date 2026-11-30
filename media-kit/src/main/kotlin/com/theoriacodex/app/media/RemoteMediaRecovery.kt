package com.theoriacodex.app.media

import coil.network.HttpException
import com.theoriacodex.app.media.spool.SpoolFailure
import com.theoriacodex.domain.adapter.MediaRecoverySourceAdapter
import com.theoriacodex.domain.adapter.SourceAdapterRegistry
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post

fun isHttpNotFound(error: Throwable): Boolean {
    val seen = mutableSetOf<Throwable>()
    var current: Throwable? = error
    while (current != null && seen.add(current)) {
        if (current is HttpException && current.response.code == 404 || current is SpoolFailure.Http && current.code == 404) return true
        current = current.cause
    }
    return false
}

suspend fun recoverRemoteMedia(
    registry: SourceAdapterRegistry,
    post: Post,
    failedMedia: ImageRef,
): Post? {
    val adapter = registry.adapterFor(post.id.source) ?: return null
    return if (adapter is MediaRecoverySourceAdapter) {
        adapter.recoverPostMedia(post, failedMedia)
    } else {
        adapter.resolvePost(post.id)
    }
}
