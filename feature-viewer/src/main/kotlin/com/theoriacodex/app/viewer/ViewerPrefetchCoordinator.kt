package com.theoriacodex.app.viewer

import com.theoriacodex.app.media.admission.AdmissionConsumer
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.MediaAdmission
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.app.viewer.state.ViewerMediaKind
import com.theoriacodex.app.viewer.state.ViewerMediaState
import com.theoriacodex.app.viewer.state.ViewerPrefetchOutcome
import com.theoriacodex.app.viewer.state.ViewerPrefetchRequest
import com.theoriacodex.app.viewer.state.ViewerPrefetchResult
import com.theoriacodex.app.viewer.state.ViewerSessionIdentity
import com.theoriacodex.app.viewer.state.ViewerUiState
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.PostId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.job

fun interface ViewerMediaPrefetcher {
    suspend fun prefetch(
        session: ViewerSessionIdentity,
        media: ViewerMediaState,
        request: ViewerPrefetchRequest,
        role: StateFlow<AdmissionRole>,
        hold: suspend () -> Unit,
    ): ViewerPrefetchResult

    fun keepsDecoded(media: ViewerMediaState, request: ViewerPrefetchRequest): Boolean = true
}

internal class ViewerPrefetchCoordinator(
    private val lock: Any,
    private val mediaPrefetcher: ViewerMediaPrefetcher,
    private val admission: MediaAdmission,
    private val workScope: CoroutineScope,
    private val state: () -> ViewerUiState,
    private val awaitFirstMediaShown: suspend () -> Unit,
    private val awaitCurrentSettled: suspend () -> Unit,
    private val onShape: (ViewerAction.DecodedShape) -> Unit,
) {
    private val prefetchJobs = mutableMapOf<ViewerPrefetchTarget, Job>()
    private val prefetchConsumers = mutableMapOf<ViewerPrefetchTarget, AdmissionConsumer>()
    private val spoolRoles = mutableMapOf<ViewerPrefetchTarget, MutableStateFlow<AdmissionRole>>()
    private var desiredPrefetchTargets = emptySet<ViewerPrefetchTarget>()
    private val downloadingSpools = mutableMapOf<ViewerMediaKey, Job>()
    private val prefetchLedger = ViewerPrefetchLedger()

    fun queuePrefetch(requests: List<ViewerPrefetchRequest>) {
        synchronized(lock) {
            val current = state()
            val session = current.session ?: return
            fun mediaFor(key: ViewerMediaKey) = current.pages.firstOrNull { page -> page.post.id == key.postId }
                ?.media?.getOrNull(key.mediaIndex)?.takeIf { media -> media.key == key }
            val wanted = requests.asSequence()
                .mapNotNull { request -> mediaFor(request.key)?.let { media -> request to media } }
                .filterNot { (request, media) ->
                    prefetchLedger.isDone(request) && !(prefetchLedger.isDecoded(request) && !mediaPrefetcher.keepsDecoded(media, request))
                }
                .distinctBy { (request, _) -> request.key }
                .toList()
            val wantedTargets = wanted.map { (request, _) -> request.target }.toSet()
            val downloadingKeys = downloadingSpools.filter { (key, job) -> key == current.currentMedia?.key && job.isActive }.keys
            val running = prefetchJobs.keys.toList()
            desiredPrefetchTargets = wantedTargets + running.filter { target -> target.key in downloadingKeys }
            val roles = wanted.associate { (request, _) -> request.target to request.role }
            admission.batch {
                running.filterNot { target -> target in desiredPrefetchTargets }.forEach(::cancelPrefetch)
                prefetchConsumers.forEach { (target, consumer) -> consumer.role = roles[target] ?: AdmissionRole.ACTIVE }
                spoolRoles.forEach { (target, role) -> role.value = roles[target] ?: AdmissionRole.ACTIVE }
                wanted.sortedByDescending { (request, _) -> request.role }.forEach { (request, media) ->
                    if (request.target !in prefetchJobs) launchPrefetch(session, request, media)
                }
            }
        }
    }

    fun forget(postId: PostId) {
        synchronized(lock) {
            val replaced = prefetchJobs.keys.filter { target -> target.key.postId == postId }
            desiredPrefetchTargets -= replaced.toSet()
            admission.batch { replaced.forEach(::cancelPrefetch) }
            prefetchLedger.forget(postId)
        }
    }

    fun cancelAll() {
        synchronized(lock) {
            desiredPrefetchTargets = emptySet()
            prefetchLedger.clear()
            prefetchConsumers.values.toList().forEach(AdmissionConsumer::close)
            prefetchConsumers.clear()
            spoolRoles.clear()
            prefetchJobs.values.toList().forEach(Job::cancel)
            prefetchJobs.clear()
        }
    }

    private fun launchPrefetch(
        session: ViewerSessionIdentity,
        request: ViewerPrefetchRequest,
        media: ViewerMediaState,
    ) {
        val target = request.target
        if (media.kind == ViewerMediaKind.IMAGE && prefetchLedger.isDownloaded(target)) {
            workScope.launchSessionJob(lock, prefetchJobs, target, undispatched = true) {
                awaitFirstMediaShown()
                runPrefetch(session, request, media, MutableStateFlow(request.role))
            }
            return
        }
        if (media.kind == ViewerMediaKind.GIF || media.kind == ViewerMediaKind.UGOIRA) {
            val role = MutableStateFlow(request.role)
            spoolRoles[target] = role
            workScope.launchSessionJob(lock, prefetchJobs, target, undispatched = true) {
                if (media.kind == ViewerMediaKind.GIF) {
                    awaitCurrentSettled()
                    runSpoolPrefetch(session, request, media, role, awaitCurrentSettled)
                } else {
                    awaitFirstMediaShown()
                    runSpoolPrefetch(session, request, media, role)
                }
            }.invokeOnCompletion {
                synchronized(lock) { spoolRoles.remove(target, role) }
            }
            return
        }
        val transfer = admission.transfer()
        val consumer = transfer.join(request.role)
        prefetchConsumers[target] = consumer
        workScope.launchSessionJob(lock, prefetchJobs, target, undispatched = true) {
            awaitFirstMediaShown()
            transfer.withTurn { runPrefetch(session, request, media, MutableStateFlow(request.role)) }
        }.invokeOnCompletion {
            consumer.close()
            synchronized(lock) { prefetchConsumers.remove(target, consumer) }
        }
    }

    private fun cancelPrefetch(target: ViewerPrefetchTarget) {
        prefetchConsumers.remove(target)?.close()
        spoolRoles -= target
        prefetchJobs.remove(target)?.cancel()
    }

    private suspend fun runSpoolPrefetch(
        session: ViewerSessionIdentity,
        request: ViewerPrefetchRequest,
        media: ViewerMediaState,
        role: StateFlow<AdmissionRole>,
        hold: suspend () -> Unit = {},
    ) {
        val job = currentCoroutineContext().job
        synchronized(lock) { downloadingSpools[request.key] = job }
        try {
            runPrefetch(session, request, media, role, hold)
        } finally {
            synchronized(lock) { downloadingSpools.remove(request.key, job) }
        }
    }

    private suspend fun runPrefetch(
        session: ViewerSessionIdentity,
        request: ViewerPrefetchRequest,
        media: ViewerMediaState,
        role: StateFlow<AdmissionRole>,
        hold: suspend () -> Unit = {},
    ) {
        currentCoroutineContext().ensureActive()
        synchronized(lock) {
            if (request.target !in desiredPrefetchTargets) throw CancellationException("Prefetch superseded")
        }
        val result = runCatchingPreservingCancellation {
            mediaPrefetcher.prefetch(session, media, request, role, hold).also { currentCoroutineContext().ensureActive() }
        }.getOrElse {
            ViewerPrefetchResult(ViewerPrefetchOutcome.FAILED)
        }
        synchronized(lock) {
            if (state().session == session) prefetchLedger.record(request.target, result)
        }
        result.shape?.takeIf { request.recordShape && state().isAhead(media.key) }?.let { onShape(ViewerAction.DecodedShape(session, media.key, media.loadGeneration, it)) }
    }
}

private fun ViewerUiState.isAhead(key: ViewerMediaKey): Boolean {
    val page = currentPage ?: return false
    if (page.post.id == key.postId) return key.mediaIndex > page.selectedMediaIndex
    val navigation = viewerPostNavigation(this)
    return navigation.pages.indexOfFirst { it.post.id == key.postId } > navigation.currentIndex
}

private data class ViewerPrefetchTarget(val key: ViewerMediaKey, val streamLabel: String?, val metered: Boolean)

private val ViewerPrefetchRequest.target get() = ViewerPrefetchTarget(key, streamLabel, metered)

private val ViewerPrefetchRequest.role: AdmissionRole get() = when {
    distance <= 0 -> AdmissionRole.ACTIVE
    distance <= VIEWER_NEXT_SWIPE_DISTANCE -> AdmissionRole.NEXT_SWIPE
    else -> AdmissionRole.DISTANT_PREFETCH
}

private class ViewerPrefetchLedger {
    private val downloaded = mutableSetOf<ViewerPrefetchTarget>()
    private val decoded = mutableSetOf<ViewerPrefetchTarget>()
    private val settled = mutableSetOf<ViewerPrefetchTarget>()

    fun isDownloaded(target: ViewerPrefetchTarget) = target in downloaded

    fun isDecoded(request: ViewerPrefetchRequest) = request.decode && request.target in decoded

    fun isDone(request: ViewerPrefetchRequest) = request.target.let { target ->
        target in settled || (target in downloaded && !(request.decode && target !in decoded))
    }

    fun record(key: ViewerPrefetchTarget, result: ViewerPrefetchResult) {
        when (result.outcome) {
            ViewerPrefetchOutcome.WARMED -> downloaded += key
            ViewerPrefetchOutcome.SKIPPED, ViewerPrefetchOutcome.FAILED -> settled += key
        }
        if (result.decoded) decoded += key
    }

    fun forget(postId: PostId) {
        listOf(downloaded, decoded, settled).forEach { keys -> keys.removeAll { target -> target.key.postId == postId } }
    }

    fun clear() {
        listOf(downloaded, decoded, settled).forEach(MutableSet<ViewerPrefetchTarget>::clear)
    }
}

internal const val VIEWER_NEXT_SWIPE_DISTANCE = 1
