package com.theoriacodex.app.post

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.theoriacodex.app.recommend.trainingTagsFor
import com.theoriacodex.app.related.LikeToggleOutcome
import com.theoriacodex.app.ui.state.MutationFeedback
import com.theoriacodex.data.repository.RecommendationProfile
import com.theoriacodex.data.repository.SettingsRepository
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class PostMutationViewModel(
    private val settings: SettingsRepository,
    private val toggle: suspend (RecommendationProfile, Post, List<String>) -> LikeToggleOutcome,
    scopeOverride: CoroutineScope? = null,
    private val computationDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {
    private val scope = scopeOverride ?: viewModelScope
    private val commands = Mutex()
    val feedback = MutationFeedback()
    private val targets = LikeTargets(scope)
    val likeTargets = targets.state

    fun like(profile: RecommendationProfile, post: Post, onCommitted: (LikeToggleOutcome) -> Unit = {}) {
        val request = targets.request(profile.profileId, post.id)
        scope.launch {
            var outcome: LikeToggleOutcome? = null
            try {
                commands.withLock {
                    val result = runCatchingPreservingCancellation {
                        val tags = withContext(computationDispatcher) { trainingTagsFor(post) }
                        toggle(profile, post, tags)
                    }
                    result.fold(onSuccess = { written ->
                        outcome = written
                        onCommitted(written)
                    }, onFailure = {
                        feedback.add("Could not update Likes. Please try again.")
                    })
                }
            } finally {
                val written = outcome
                if (written == null) targets.failed(profile.profileId, post.id, request)
                else targets.committed(profile.profileId, post.id, request, liked = written == LikeToggleOutcome.LIKED)
            }
        }
    }

    fun settleLikes(profileId: String, liked: Set<PostId>) = targets.settle(profileId, liked)

    fun favorite(profileId: String, source: SourceKey, tags: List<String>, add: Boolean, name: String? = null) {
        updateFavorites {
            if (add) {
                val added = settings.addFavoriteTag(profileId, source, tags, name)
                feedback.add(if (added) "Added to saved tags" else "Already in saved tags")
            } else {
                settings.removeFavoriteTag(profileId, source, tags)
                feedback.add("Removed from saved tags")
            }
        }
    }

    fun renameFavorite(profileId: String, source: SourceKey, tags: List<String>, name: String) {
        updateFavorites { settings.renameFavoriteTag(profileId, source, tags, name) }
    }

    private fun updateFavorites(change: suspend () -> Unit) {
        scope.launch {
            commands.withLock {
                val result = runCatchingPreservingCancellation { change() }
                if (result.isFailure) feedback.add("Could not update saved tags. Please try again.")
            }
        }
    }
}
