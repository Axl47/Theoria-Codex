package com.theoriacodex.app.vision

import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import kotlinx.coroutines.flow.StateFlow

interface PictureIndex {
    val ready: StateFlow<Boolean>

    suspend fun pending(limit: Int, skip: Int): List<Post>

    suspend fun analyzeStill(post: Post): PictureResult

    suspend fun unreachable(posts: List<PostId>): Boolean

    suspend fun store(results: Map<Post, PictureResult>): Boolean
}
