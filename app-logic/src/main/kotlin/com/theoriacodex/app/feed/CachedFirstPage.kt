package com.theoriacodex.app.feed

import com.theoriacodex.domain.model.Post

enum class CachedFirstPage {
    NONE,

    SHOWN,

    SCROLLED,
}

fun Post.withPictureHashOf(cached: Post): Post =
    if (pictureHash == null && preview == cached.preview && cached.pictureHash != null) {
        copy(pictureHash = cached.pictureHash)
    } else this
