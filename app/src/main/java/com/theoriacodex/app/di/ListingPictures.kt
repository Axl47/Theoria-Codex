package com.theoriacodex.app.di

import android.content.Context
import com.theoriacodex.app.media.LibraryPictureBackfill
import com.theoriacodex.app.media.PreviewPictureHasher
import com.theoriacodex.app.post.FileMirrorIndex
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.model.Post
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

class ListingPictures(
    context: Context,
    scope: CoroutineScope,
    private val mirrors: FileMirrorIndex,
    private val budgetMs: Long = PreviewPictureHasher.LISTING_BUDGET_MS,
    limited: (url: String) -> Boolean = { false },
) {
    val hasher = PreviewPictureHasher(context, scope, limited)

    suspend fun annotate(posts: List<Post>): List<Post> = hasher.annotate(posts, budgetMs).also(mirrors::learn)
}

fun CoroutineScope.hashSaved(hashes: LibraryPictureBackfill, post: Post) {
    launch {
        runCatchingPreservingCancellation { hashes.hashSaved(post) }
            .onFailure { Diagnostics.report("vision", "A saved post's picture could not be hashed", it) }
    }
}
