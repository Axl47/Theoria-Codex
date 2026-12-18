package com.theoriacodex.app.media

import com.theoriacodex.domain.adapter.DurationMetadataSourceAdapter
import com.theoriacodex.domain.adapter.DurationMetadataSourceResult
import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceAdapterRegistry
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.Post
import com.theoriacodex.sources.http.HostOutageKind
import com.theoriacodex.sources.http.HostUnavailableException
import kotlinx.coroutines.withTimeoutOrNull

class MediaDurationAcquisitionEngine(
    private val hasProviderDurationResolver: (Post) -> Boolean,
    private val resolveProviderDuration: suspend (Post) -> DurationMetadataSourceResult,
    private val probeDuration: suspend (Post) -> MediaDurationState,
    private val clock: () -> Long = System::currentTimeMillis,
    private val operationTimeoutMs: Long = DEFAULT_DURATION_ACQUISITION_TIMEOUT_MS,
    private val retryDelayMs: Long = DEFAULT_DURATION_RETRY_DELAY_MS,
    private val traceRecorder: MediaDurationTraceRecorder = AndroidMediaDurationTraceRecorder,
    private val pacer: DurationRequestPacer = DurationRequestPacer(clock),
) : MediaDurationAcquirer {
    constructor(
        registry: SourceAdapterRegistry,
        probe: BoundedMediaDurationProbe,
        clock: () -> Long = System::currentTimeMillis,
        traceRecorder: MediaDurationTraceRecorder = AndroidMediaDurationTraceRecorder,
    ) : this(
        hasProviderDurationResolver = { post ->
            registry.adapterFor(post.id.source) is DurationMetadataSourceAdapter
        },
        resolveProviderDuration = { post ->
            val adapter = registry.adapterFor(post.id.source) as? DurationMetadataSourceAdapter
            adapter?.resolveDurationMetadata(post) ?: DurationMetadataSourceResult.Unsupported
        },
        probeDuration = probe::probe,
        clock = clock,
        traceRecorder = traceRecorder,
    )

    init {
        require(operationTimeoutMs > 0L) { "Duration acquisition timeout must be positive" }
        require(retryDelayMs > 0L) { "Duration acquisition retry delay must be positive" }
    }

    override fun settleWithoutWork(post: Post): MediaDurationState? {
        return when (plan(post)) {
            is DurationAcquisitionPlan.Unsupported -> MediaDurationState.Unsupported(
                MediaDurationUnsupportedReason.NO_AUTHORITATIVE_MEDIA,
            )
            else -> null
        }
    }

    override suspend fun acquire(post: Post): MediaDurationState {
        settleWithoutWork(post)?.let { return it }
        var result: MediaDurationState = retryable(MediaDurationFailureReason.RATE_LIMITED)
        repeat(MAX_THROTTLED_ATTEMPTS) {
            pacer.awaitTurn(post.id.source)
            val attempt = withTimeoutOrNull(operationTimeoutMs) {
                acquireWithinTimeout(post)
            } ?: Attempt(retryable(MediaDurationFailureReason.TIMEOUT))
            result = attempt.state
            val throttled = result as? MediaDurationState.RetryableFailure
            if (throttled?.reason != MediaDurationFailureReason.RATE_LIMITED) return result
            pacer.onThrottled(post.id.source)
            if (attempt.held) return result
        }
        return result
    }

    private fun plan(post: Post): DurationAcquisitionPlan {
        return planDurationAcquisition(
            DurationAcquisitionFacts(
                hasAuthoritativeFullVideo = authoritativeDurationProbeRef(post) != null,
                hasProviderDurationResolver = hasProviderDurationResolver(post),
            ),
        )
    }

    private suspend fun acquireWithinTimeout(post: Post): Attempt {
        return when (plan(post)) {
            DurationAcquisitionPlan.ProbeAuthoritativeMedia -> probe(post)
            DurationAcquisitionPlan.AskProvider -> acquireFromProvider(post)
            is DurationAcquisitionPlan.Unsupported,
            -> error("Settled before any acquisition starts")
        }
    }

    private suspend fun acquireFromProvider(post: Post): Attempt {
        traceRecorder.record(DurationTraceEvent.ProviderResolve)
        val result = runCatchingPreservingCancellation { resolveProviderDuration(post) }
            .getOrElse { error ->
                return if ((error as? SourceAdapterException)?.reason == SourceFailureReason.RATE_LIMITED) {
                    Attempt(retryable(MediaDurationFailureReason.RATE_LIMITED), held = true)
                } else {
                    Attempt(retryable(MediaDurationFailureReason.PROVIDER_FAILURE))
                }
            }
        return when (result) {
            is DurationMetadataSourceResult.Known -> Attempt(
                MediaDurationState.Known(durationMs = result.durationMs, provenance = MediaDurationProvenance.PROVIDER),
            )
            is DurationMetadataSourceResult.AuthoritativeMedia -> {
                val probePost = post.copy(full = result.media, media = listOf(result.media))
                if (authoritativeDurationProbeRef(probePost) == null) {
                    Attempt(MediaDurationState.Unsupported(MediaDurationUnsupportedReason.PROVIDER_UNSUPPORTED))
                } else {
                    probe(probePost)
                }
            }
            DurationMetadataSourceResult.Unsupported -> Attempt(
                MediaDurationState.Unsupported(MediaDurationUnsupportedReason.PROVIDER_UNSUPPORTED),
            )
            DurationMetadataSourceResult.RetryableFailure -> Attempt(retryable(MediaDurationFailureReason.PROVIDER_FAILURE))
        }
    }

    private suspend fun probe(post: Post): Attempt {
        traceRecorder.record(DurationTraceEvent.Probe)
        return runCatchingPreservingCancellation { Attempt(probeDuration(post)) }
            .getOrElse { error ->
                if (error is HostUnavailableException && error.kind == HostOutageKind.RATE_LIMITED) {
                    Attempt(retryable(MediaDurationFailureReason.RATE_LIMITED), held = true)
                } else {
                    Attempt(retryable(MediaDurationFailureReason.TRANSPORT_FAILURE))
                }
            }
    }

    private fun retryable(reason: MediaDurationFailureReason): MediaDurationState.RetryableFailure {
        return MediaDurationState.RetryableFailure(
            retryAtEpochMs = clock() + retryDelayMs,
            reason = reason,
        )
    }
}

private class Attempt(val state: MediaDurationState, val held: Boolean = false)

internal const val DEFAULT_DURATION_ACQUISITION_TIMEOUT_MS = 12_000L
private const val MAX_THROTTLED_ATTEMPTS = 3
