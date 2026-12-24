package com.theoriacodex.sources.hitomi

import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.sources.http.SourceHttpClient
import com.theoriacodex.sources.media.mimeFromFileExt
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class HitomiMediaFormat {
    AVIF,
    WEBP,
    ORIGINAL,
}

data class HitomiMediaFile(
    val hash: String,
    val name: String,
    val hasAvif: Boolean,
)

data class HitomiCdnConfiguration(
    val basePath: String,
    val version: String,
    val shardCaseKeys: Set<Int>,
    val caseShard: Int,
)

data class HitomiMediaCandidate(
    val url: String,
    val mime: String,
    val format: HitomiMediaFormat,
    val shard: Int,
    val isAlternateShard: Boolean,
    val configurationVersion: String,
)

class HitomiMediaUrlResolver(
    private val httpClient: SourceHttpClient,
    failureVersionCacheMaxBytes: Long = DEFAULT_FAILURE_VERSION_CACHE_BYTES,
) {
    private data class CachedConfiguration(
        val configuration: HitomiCdnConfiguration,
        val loadedAtMillis: Long,
    )

    private val configurationMutex = Mutex()
    private val cachedConfiguration = AtomicReference<CachedConfiguration?>(null)
    private val refreshedFailureVersions = HitomiByteBudgetCache<String, Unit>(
        maxBytes = failureVersionCacheMaxBytes,
        weigh = { version, _ -> version.hitomiUtf8ByteWeight() },
    )

    suspend fun candidates(file: HitomiMediaFile): List<HitomiMediaCandidate> = buildCandidates(file, configuration())

    suspend fun refresh(): HitomiCdnConfiguration = configurationMutex.withLock { fetchAndCacheConfiguration() }

    suspend fun refreshCandidates(
        file: HitomiMediaFile,
        failedConfigurationVersion: String,
    ): List<HitomiMediaCandidate> {
        val normalizedFailedVersion = failedConfigurationVersion.trim()
        if (normalizedFailedVersion.isEmpty()) {
            throw HitomiProtocolException("Failed Hitomi CDN configuration version must not be blank")
        }

        val configuration = configurationMutex.withLock {
            val current = cachedConfiguration.get()?.configuration
            if (current != null && current.version != normalizedFailedVersion) {
                return@withLock current
            }
            if (refreshedFailureVersions.putIfAbsent(normalizedFailedVersion, Unit) != null) {
                return@withLock current ?: throw HitomiProtocolException(
                    "Hitomi CDN configuration refresh was already attempted for version " +
                        normalizedFailedVersion,
                )
            }

            var finished = false
            try {
                runCatchingPreservingCancellation { fetchAndCacheConfiguration() }
                    .also { finished = true }
                    .getOrThrow()
            } finally {
                if (!finished) refreshedFailureVersions.remove(normalizedFailedVersion)
            }
        }
        return buildCandidates(file, configuration)
    }

    internal fun failureVersionCacheSnapshot(): HitomiByteBudgetCacheSnapshot<String> {
        return refreshedFailureVersions.snapshot()
    }

    private suspend fun configuration(): HitomiCdnConfiguration =
        freshCachedConfiguration() ?: configurationMutex.withLock { freshCachedConfiguration() ?: fetchAndCacheConfiguration() }

    private fun freshCachedConfiguration(): HitomiCdnConfiguration? {
        val cached = cachedConfiguration.get() ?: return null
        val ageMillis = System.currentTimeMillis() - cached.loadedAtMillis
        return cached.configuration.takeIf { ageMillis in 0 until CONFIGURATION_TTL_MILLIS }
    }

    private suspend fun fetchAndCacheConfiguration(): HitomiCdnConfiguration {
        val response = httpClient.get(
            url = GG_CONFIGURATION_URL,
            headers = GG_REQUEST_HEADERS,
        )
        if (response.statusCode !in 200..299) {
            throw HitomiProtocolException(
                "Hitomi CDN configuration request failed ($GG_CONFIGURATION_URL, HTTP ${response.statusCode})",
            )
        }
        val parsed = parseConfiguration(response.body)
        cachedConfiguration.set(CachedConfiguration(parsed, System.currentTimeMillis()))
        return parsed
    }

    companion object {
        const val GG_CONFIGURATION_URL: String = "${HitomiProtocol.DATA_BASE_URL}/gg.js"
        private const val CONFIGURATION_TTL_MILLIS: Long = 30L * 60L * 1_000L
        const val MAX_CONFIGURATION_RESPONSE_CHARS: Int = 512 * 1_024
        const val DEFAULT_FAILURE_VERSION_CACHE_BYTES: Long = 64L * 1024L

        private val GG_REQUEST_HEADERS = HitomiProtocol.requestHeaders +
            ("Accept" to "application/javascript, text/javascript, */*;q=0.8")
        private val BASE_PATH_ASSIGNMENT = Regex("""\bb\s*:\s*['\"]([^'\"]+)['\"]""")
        private val SHARD_FUNCTION = Regex(
            pattern = """\bm\s*:\s*function\s*\([^)]*\)\s*\{(.*?)\}\s*,\s*s\s*:""",
            option = RegexOption.DOT_MATCHES_ALL,
        )
        private val SHARD_CASE = Regex("""\bcase\s+(\d+)\s*:""")
        private val DEFAULT_SHARD_ASSIGNMENT = Regex("""\bvar\s+o\s*=\s*([01])\s*;""")
        private val CASE_SHARD_ASSIGNMENT = Regex("""\bo\s*=\s*([01])\s*;\s*break\s*;?""")
        private val SAFE_BASE_PATH = Regex("""(?:[A-Za-z0-9][A-Za-z0-9._-]*/)+""")

        fun parseConfiguration(script: String): HitomiCdnConfiguration {
            if (script.length > MAX_CONFIGURATION_RESPONSE_CHARS) {
                throw HitomiProtocolException("Hitomi gg.js response exceeded the size limit")
            }
            val basePath = BASE_PATH_ASSIGNMENT.find(script)?.groupValues?.get(1)?.trim()
                ?: throw HitomiProtocolException("Hitomi gg.js did not declare a CDN base path")
            if (!SAFE_BASE_PATH.matches(basePath) || ".." in basePath) {
                throw HitomiProtocolException("Hitomi gg.js declared an unsafe CDN base path")
            }

            val shardBody = SHARD_FUNCTION.find(script)?.groupValues?.get(1)
                ?: throw HitomiProtocolException("Hitomi gg.js did not declare the shard function")
            val defaultShard = DEFAULT_SHARD_ASSIGNMENT.find(shardBody)
                ?.groupValues
                ?.get(1)
                ?.toIntOrNull()
                ?.plus(1)
                ?: throw HitomiProtocolException("Hitomi gg.js did not declare a supported default shard")
            val caseAssignments = CASE_SHARD_ASSIGNMENT.findAll(shardBody).toList()
            if (caseAssignments.size != 1) {
                throw HitomiProtocolException("Hitomi gg.js shard function used an unsupported shape")
            }
            val caseShard = caseAssignments.single().groupValues[1].toIntOrNull()?.plus(1)
                ?: throw HitomiProtocolException("Hitomi gg.js contained an invalid case shard")
            if (defaultShard !in 1..2 || caseShard !in 1..2 || defaultShard == caseShard) {
                throw HitomiProtocolException("Hitomi gg.js shard branches did not select opposite shards")
            }
            val shardCaseKeys = SHARD_CASE.findAll(shardBody)
                .map { match ->
                    match.groupValues[1].toIntOrNull()
                        ?: throw HitomiProtocolException("Hitomi gg.js contained an invalid shard key")
                }
                .toSet()
            if (shardCaseKeys.isEmpty()) {
                throw HitomiProtocolException("Hitomi gg.js did not contain any shard routing keys")
            }

            return HitomiCdnConfiguration(
                basePath = basePath,
                version = basePath.removeSuffix("/"),
                shardCaseKeys = shardCaseKeys,
                caseShard = caseShard,
            )
        }

        private fun buildCandidates(
            file: HitomiMediaFile,
            configuration: HitomiCdnConfiguration,
        ): List<HitomiMediaCandidate> {
            val hash = file.hash.trim().lowercase(Locale.ROOT)
            if (!HITOMI_FILE_HASH.matches(hash)) {
                throw HitomiProtocolException("Hitomi media file hash must contain 64 hexadecimal characters")
            }
            val extension = file.name
                .substringAfterLast('.', missingDelimiterValue = "")
                .trim()
                .lowercase(Locale.ROOT)
            if (!HITOMI_FILE_EXTENSION.matches(extension)) {
                throw HitomiProtocolException("Hitomi media file name did not contain a safe extension")
            }

            val routingKey = hashRoutingKey(hash)
            val primaryShard = if (routingKey in configuration.shardCaseKeys) {
                configuration.caseShard
            } else {
                3 - configuration.caseShard
            }
            val shards = listOf(primaryShard, 3 - primaryShard)
            val formats = buildList {
                if (file.hasAvif) add(HitomiMediaFormat.AVIF)
                add(HitomiMediaFormat.WEBP)
                add(HitomiMediaFormat.ORIGINAL)
            }

            return formats.flatMap { format ->
                shards.mapIndexed { index, shard ->
                    val location = HitomiMediaLocation(
                        format = format,
                        shard = shard,
                        version = configuration.version,
                        pathNumber = routingKey,
                        hash = hash,
                        extension = when (format) {
                            HitomiMediaFormat.AVIF -> "avif"
                            HitomiMediaFormat.WEBP -> "webp"
                            HitomiMediaFormat.ORIGINAL -> extension
                        },
                    )
                    HitomiMediaCandidate(
                        url = location.url,
                        mime = when (format) {
                            HitomiMediaFormat.AVIF -> "image/avif"
                            HitomiMediaFormat.WEBP -> "image/webp"
                            HitomiMediaFormat.ORIGINAL -> mimeFromFileExt(extension) ?: "application/octet-stream"
                        },
                        format = format,
                        shard = shard,
                        isAlternateShard = index == 1,
                        configurationVersion = configuration.version,
                    )
                }
            }
        }

        private fun hashRoutingKey(hash: String): Int {
            val trailing = hash.takeLast(3)
            return (trailing.takeLast(1) + trailing.take(2)).toInt(radix = 16)
        }
    }
}
