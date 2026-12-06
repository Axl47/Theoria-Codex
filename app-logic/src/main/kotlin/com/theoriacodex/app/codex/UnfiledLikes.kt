package com.theoriacodex.app.codex

import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId

fun unfiledLikes(likes: List<Post>, filed: Set<PostId>): List<Post> = likes.filter { it.id !in filed }
