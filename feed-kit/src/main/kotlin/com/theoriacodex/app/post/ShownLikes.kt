package com.theoriacodex.app.post

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.theoriacodex.domain.model.PostId
import kotlinx.coroutines.flow.filterNotNull

data class StoredLikes(val profileId: String, val liked: Set<PostId>)

@Composable
fun rememberShownLikes(stored: State<StoredLikes?>, mutations: PostMutationViewModel): State<Set<PostId>> {
    val targets = mutations.likeTargets.collectAsStateWithLifecycle()
    LaunchedEffect(stored, mutations) {
        snapshotFlow { stored.value }.filterNotNull().collect { mutations.settleLikes(it.profileId, it.liked) }
    }
    return remember(stored, targets) {
        derivedStateOf(structuralEqualityPolicy()) {
            val current = stored.value ?: return@derivedStateOf emptySet()
            current.liked.withLikeTargets(targets.value[current.profileId].orEmpty())
        }
    }
}
