package com.theoriacodex.app.creator

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.theoriacodex.app.ui.undo.UndoAnchor
import com.theoriacodex.app.ui.undo.UndoOffer
import com.theoriacodex.app.ui.undo.UndoSlot
import com.theoriacodex.data.repository.CheckLanes
import com.theoriacodex.data.repository.CreatorChecks
import com.theoriacodex.data.repository.CreatorFollowsRepository
import com.theoriacodex.data.repository.FollowedCreator
import com.theoriacodex.data.repository.RemovedFollows
import com.theoriacodex.data.repository.GroupFollowChange
import com.theoriacodex.data.repository.linkCreators
import com.theoriacodex.data.repository.toggleFollow
import com.theoriacodex.data.repository.unfollowGroup
import com.theoriacodex.data.repository.unlinkCreator
import com.theoriacodex.data.repository.SettingsRepository
import com.theoriacodex.data.repository.followKey
import com.theoriacodex.data.repository.newPostsCheckDue
import com.theoriacodex.domain.adapter.SourceAdapterRegistry
import com.theoriacodex.domain.coroutines.runCatchingExceptionsPreservingCancellation
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class CreatorFollowsViewModel(
    private val settings: SettingsRepository,
    private val registry: SourceAdapterRegistry,
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    private val repository = CreatorFollowsRepository(settings)
    private val checks = CreatorChecks(repository, registry, clock)
    val follows = repository.observe().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val aliases = settings.observeSettings().map { it.creatorAliases }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    private val mutableRefreshing = MutableStateFlow(false)
    val refreshing = mutableRefreshing.asStateFlow()
    private val mutableErrors = MutableStateFlow<Map<String, String>>(emptyMap())
    val errors = mutableErrors.asStateFlow()
    private val mutableUnfollowed = MutableStateFlow<GroupFollowChange?>(null)

    val unfollowed = mutableUnfollowed.asStateFlow()
    private val messageChannel = Channel<String>(Channel.BUFFERED)
    val messages = messageChannel.receiveAsFlow()
    private var refreshJob: Job? = null
    private var refreshIsAutomatic = false

    fun toggle(creator: CreatorProfile, posts: List<Post>, undo: UndoSlot) {
        viewModelScope.launch {
            runCatchingExceptionsPreservingCancellation {
                offerUndo(repository.toggleFollow(creator, posts), undo, CreatorFollowAnchors::page)
            }.onFailure { error -> messageChannel.send(error.message ?: "Could not update followed creator") }
        }
    }

    fun link(base: CreatorProfile, other: CreatorProfile) {
        viewModelScope.launch {
            runCatchingExceptionsPreservingCancellation { repository.linkCreators(base, other) }
                .onFailure { error -> messageChannel.send(error.message ?: "Could not link profiles") }
        }
    }

    fun unlink(member: CreatorProfile) {
        viewModelScope.launch {
            runCatchingExceptionsPreservingCancellation { repository.unlinkCreator(member) }
                .onFailure { messageChannel.send("Could not unlink profile") }
        }
    }

    fun unfollow(creator: CreatorProfile, undo: UndoSlot) {
        viewModelScope.launch {
            runCatchingExceptionsPreservingCancellation {
                offerUndo(repository.unfollowGroup(creator), undo, CreatorFollowAnchors::sheetRow)
            }.onFailure { messageChannel.send("Could not unfollow creator") }
        }
    }

    private fun offerUndo(change: GroupFollowChange, undo: UndoSlot, anchor: (List<CreatorProfile>) -> UndoAnchor) {
        val removed = change.removed ?: return
        mutableUnfollowed.value = change
        val offer = UndoOffer("Unfollowed ${change.members.first().displayName}", anchor(change.members), onExpire = { mutableUnfollowed.compareAndSet(change, null) }) {
            try { repository.restore(removed) }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { messageChannel.send("Could not follow creator again") }
            finally { mutableUnfollowed.compareAndSet(change, null) }
        }
        undo.offer(viewModelScope, offer)
    }

    fun cancelAutomaticRefresh() { if (refreshIsAutomatic) refreshJob?.cancel() }

    suspend fun refreshIfStale(nowEpochMs: Long) {
        if (repository.observe().first().none { it.checkDue(nowEpochMs) }) return
        startRefresh(automatic = true, at = nowEpochMs)
    }

    fun refresh() = startRefresh(automatic = false, at = clock())

    private fun startRefresh(automatic: Boolean, at: Long) {
        val running = refreshJob?.takeIf { it.isActive }
        if (running != null && (automatic || !refreshIsAutomatic)) return
        refreshIsAutomatic = automatic
        refreshJob = viewModelScope.launch {
            running?.cancelAndJoin()
            mutableRefreshing.value = true
            mutableErrors.value = emptyMap()
            try {
                val due = { follow: FollowedCreator -> !automatic || follow.checkDue(at) }
                checks.run(at, due, CheckLanes(perSource = 2, overall = 2)) { follow, message ->
                    mutableErrors.update { it + (follow.creator.followKey() to message) }
                }
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { messageChannel.send("Could not load followed creators") }
            finally { mutableRefreshing.value = false }
        }
    }

    private fun FollowedCreator.checkDue(nowEpochMs: Long) = newPostsCheckDue(listOf(marks.checkedAtEpochMs, attemptedAtEpochMs), nowEpochMs)

    companion object {
        fun factory(settings: SettingsRepository, registry: SourceAdapterRegistry) = viewModelFactory {
            initializer { CreatorFollowsViewModel(settings, registry) }
        }
    }
}
