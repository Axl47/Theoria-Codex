package com.theoriacodex.app.codex

import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId

fun unfiledLikes(likes: List<Post>, filed: Set<PostId>): List<Post> = likes.filter { it.id !in filed }

fun leftUnfiledKey(likesCodexId: String, postId: PostId): String = "$likesCodexId/${postId.source.id}:${postId.sourcePostId}"

fun unfiledOffer(unfiled: List<Post>, likesCodexId: String, left: Set<String>): List<Post> =
    unfiled.filterNot { leftUnfiledKey(likesCodexId, it.id) in left }.ifEmpty { unfiled }
