package com.theoriacodex.sources.http

import java.io.IOException
import java.net.URI
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable

enum class HostOutageKind(val userMessage: String) {
    MAINTENANCE("Down for maintenance. Try again later."),

    CHALLENGE("Needs browser verification."),

    UNRESOLVED("Couldn't find this site. If it moved, remove it and add its new address."),

    RATE_LIMITED("Too many requests. Try again later."),
}

data class HostOutage(
    val kind: HostOutageKind,
    val untilEpochMs: Long,
    val refused: RefusedRequest? = null,
    val coversSubdomains: Boolean = true,
)

@Serializable
data class RateLimit(val untilEpochMs: Long, val coversSubdomains: Boolean)

data class RefusedRequest(val url: String, val userAgent: String)

class HostUnavailableException(val host: String, val kind: HostOutageKind, val retryAfterMs: Long? = null) : IOException(kind.userMessage)

class HostOutageTracker(
    private val clock: () -> Long = System::currentTimeMillis,
    private val isOnline: () -> Boolean = { true },
    private val outageMs: Long = DEFAULT_OUTAGE_MS,
    private val ownsSite: (host: String) -> Boolean = { true },
) {
    private val state = MutableStateFlow<Map<String, HostOutage>>(emptyMap())

    val outages: StateFlow<Map<String, HostOutage>> = state.asStateFlow()

    private val workingHosts = MutableStateFlow<Set<String>>(emptySet())

    val working: StateFlow<Set<String>> = workingHosts.asStateFlow()

    private val passed = MutableSharedFlow<String>(extraBufferCapacity = PASS_BUFFER)

    val passes: SharedFlow<String> = passed.asSharedFlow()

    private val firstDnsMiss = ConcurrentHashMap<String, Long>()

    private val longestRateLimitMs = maxOf(outageMs, MAX_RATE_LIMIT_MS)

    private val refusedMedia = object : LinkedHashMap<String, Unit>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, Unit>) = size > REFUSED_MEDIA_KEPT
    }

    fun ensureAvailable(url: String) {
        val host = hostKey(url) ?: return
        refuseIfRateLimited(host)
        val outage = state.value[host] ?: return
        if (outage.untilEpochMs > clock()) throw HostUnavailableException(host, outage.kind)
        clear(host)
    }

    fun ensureNotRateLimited(url: String) {
        hostKey(url)?.let(::refuseIfRateLimited)
    }

    private fun refuseIfRateLimited(host: String) {
        if (rateLimitedUntil(host) != null) throw HostUnavailableException(host, HostOutageKind.RATE_LIMITED)
    }

    fun isRateLimited(url: String): Boolean = hostKey(url)?.let(::rateLimitedUntil) != null

    fun isSiteRateLimited(url: String): Boolean = siteRateLimits(url).isNotEmpty()

    fun siteRateLimits(url: String): Set<String> {
        val site = hostKey(url) ?: return emptySet()
        val now = clock()
        return state.value.filter { (host, outage) ->
            outage.isActiveRateLimit(now) && (hostBelongsToSite(host, site) || outage.covers(host, site))
        }.keys
    }

    fun holdsOffChallengePass(url: String): Boolean = isChallenged(url) || isRateLimited(url)

    suspend fun awaitRateLimitLifted(host: String, whileHeld: () -> Unit = {}) {
        while (true) {
            val until = rateLimitedUntil(host) ?: return
            whileHeld()
            delay(minOf(until - clock(), LIFT_CHECK_MS))
        }
    }

    private fun rateLimitedUntil(host: String): Long? {
        val now = clock()
        var until: Long? = null
        for ((site, outage) in state.value) {
            if (outage.isActiveRateLimit(now) && outage.covers(site, host)) until = maxOf(until ?: 0L, outage.untilEpochMs)
        }
        return until
    }

    private fun HostOutage.covers(held: String, host: String): Boolean =
        hostBelongsToSite(host, held) && (coversSubdomains || normalizeHost(host) == held)

    fun recordResponse(url: String, statusCode: Int, headers: Map<String, List<String>>): HostOutageKind? =
        outageKindOf(statusCode, headers)?.also { kind ->
            if (kind != HostOutageKind.RATE_LIMITED) return@also record(url, kind)
            val owned = hostKey(url)?.let(ownsSite) != false
            val retryAfterMs = headers.retryAfterMs(clock())?.coerceIn(0L, longestRateLimitMs)
            val holdMs = when {
                retryAfterMs == null || retryAfterMs == 0L -> outageMs
                owned -> retryAfterMs
                else -> maxOf(outageMs, retryAfterMs)
            }
            record(url, kind, holdMs = holdMs, coversSubdomains = owned)
        }

    fun isFirstRefusal(mediaUrl: String): Boolean = synchronized(refusedMedia) { refusedMedia.put(mediaUrl, Unit) == null }

    fun rateLimits(): Map<String, RateLimit> {
        val now = clock()
        return state.value.filterValues { it.isActiveRateLimit(now) }.mapValues { (_, limit) -> RateLimit(limit.untilEpochMs, limit.coversSubdomains) }
    }

    fun restoreRateLimits(stored: Map<String, RateLimit>) {
        val now = clock()
        val latest = now + longestRateLimitMs
        val holds = stored.filter { (host, hold) -> hostKey("https://$host/") == host && hold.untilEpochMs > now }
        if (holds.isEmpty()) return
        workingHosts.update { it - holds.keys }
        state.update { recorded ->
            recorded + holds.mapValues { (host, hold) ->
                val limit = recorded[host]?.takeIf { it.isActiveRateLimit(now) }
                HostOutage(
                    HostOutageKind.RATE_LIMITED,
                    untilEpochMs = maxOf(minOf(hold.untilEpochMs, latest), limit?.untilEpochMs ?: 0L),
                    coversSubdomains = hold.coversSubdomains && limit?.coversSubdomains != false,
                )
            }
        }
    }

    fun recordFailure(url: String, error: IOException) {
        if (error !is UnknownHostException || !isOnline()) return
        val host = hostKey(url) ?: return
        if (confirmsDnsMiss(host)) record(url, HostOutageKind.UNRESOLVED)
    }

    private fun confirmsDnsMiss(host: String): Boolean {
        val now = clock()
        val first = firstDnsMiss[host]
        if (first == null || now - first > DNS_MISS_WINDOW_MS) {
            firstDnsMiss[host] = now
            return false
        }
        if (now - first < DNS_MISS_MIN_GAP_MS) return false
        firstDnsMiss.remove(host)
        return true
    }

    fun record(url: String, kind: HostOutageKind, refused: RefusedRequest? = null, holdMs: Long = outageMs, coversSubdomains: Boolean = true) {
        val host = hostKey(url) ?: return
        workingHosts.update { it - host }
        val now = clock()
        state.update { recorded ->
            val limit = recorded[host]?.takeIf { it.isActiveRateLimit(now) }
            when {
                limit == null -> recorded + (host to HostOutage(kind, now + holdMs, refused, coversSubdomains))
                kind == HostOutageKind.RATE_LIMITED ->
                    recorded + (host to limit.copy(untilEpochMs = maxOf(limit.untilEpochMs, now + holdMs), coversSubdomains = coversSubdomains))
                else -> recorded
            }
        }
    }

    private fun HostOutage.isActiveRateLimit(now: Long) = kind == HostOutageKind.RATE_LIMITED && untilEpochMs > now

    fun recordChallenge(url: String, refused: RefusedRequest) {
        val host = hostKey(url) ?: return
        workingHosts.update { it - host }
        val now = clock()
        state.update { recorded ->
            val current = recorded[host]?.takeIf { it.untilEpochMs > now }
            when {
                current == null -> recorded + (host to HostOutage(HostOutageKind.CHALLENGE, now + outageMs, refused))
                current.kind == HostOutageKind.CHALLENGE && current.refused == null -> recorded + (host to current.copy(refused = refused))
                current.kind == HostOutageKind.CHALLENGE || current.kind == HostOutageKind.RATE_LIMITED -> recorded
                else -> recorded + (host to HostOutage(HostOutageKind.CHALLENGE, now + outageMs, refused))
            }
        }
    }

    fun isChallenged(url: String): Boolean {
        val outage = hostKey(url)?.let(state.value::get) ?: return false
        return outage.kind == HostOutageKind.CHALLENGE && outage.untilEpochMs > clock()
    }

    fun recordAnswer(url: String, statusCode: Int) {
        when (statusCode) {
            in HTTP_SUCCESS -> setWorking(url, true)
            HTTP_UNAUTHORIZED, HTTP_FORBIDDEN -> setWorking(url, false)
        }
    }

    fun setWorking(url: String, isWorking: Boolean) {
        val host = hostKey(url) ?: return
        workingHosts.update { if (isWorking) it + host else it - host }
    }

    fun pass(host: String) {
        val key = normalizeHost(host)
        clear(key)
        passed.tryEmit(key)
    }

    fun lift(host: String, held: HostOutage) {
        state.update { recorded -> if (recorded[host] == held) recorded - host else recorded }
    }

    fun clear(host: String) {
        val key = normalizeHost(host)
        val now = clock()
        state.update { recorded ->
            val outage = recorded[key]
            if (outage == null || outage.isActiveRateLimit(now)) recorded else recorded - key
        }
    }

    companion object {
        const val DEFAULT_OUTAGE_MS = 10 * 60 * 1000L
        private const val MAX_RATE_LIMIT_MS = 60 * 60 * 1000L
        private const val DNS_MISS_MIN_GAP_MS = 5_000L
        private const val LIFT_CHECK_MS = 5_000L
        private const val DNS_MISS_WINDOW_MS = 2 * 60 * 1000L
        private const val PASS_BUFFER = 16
        private const val REFUSED_MEDIA_KEPT = 512

        fun normalizeHost(host: String): String = host.lowercase(Locale.ROOT).removePrefix("www.")

        fun hostBelongsToSite(host: String, site: String): Boolean {
            val candidate = normalizeHost(host)
            val root = normalizeHost(site)
            if (candidate == root) return true
            val dot = candidate.length - root.length - 1
            return dot >= 0 && candidate[dot] == '.' && candidate.endsWith(root)
        }

        fun hostKey(url: String): String? = runCatching { URI(url).host }.getOrNull()?.let(::normalizeHost)

        fun outageKindOf(statusCode: Int, headers: Map<String, List<String>>): HostOutageKind? = when {
            isCloudflareChallenge(statusCode, headers::header) -> HostOutageKind.CHALLENGE
            statusCode == HTTP_TOO_MANY_REQUESTS -> HostOutageKind.RATE_LIMITED
            statusCode in OUTAGE_STATUSES -> HostOutageKind.MAINTENANCE
            else -> null
        }

        private const val HTTP_UNAUTHORIZED = 401
        private const val HTTP_FORBIDDEN = 403
        private const val HTTP_TOO_MANY_REQUESTS = 429
        private val HTTP_SUCCESS = 200..299
        private val OUTAGE_STATUSES = setOf(502, 503, 504) + (520..530)
    }
}
