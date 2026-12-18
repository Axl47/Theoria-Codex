package com.theoriacodex.sources.hitomi

import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.domain.coroutines.SharedFlights
import com.theoriacodex.sources.common.classifyHttpFailure
import com.theoriacodex.sources.common.networkFailure
import com.theoriacodex.sources.http.SourceByteResponse
import com.theoriacodex.sources.http.SourceHttpBodyTooLargeException
import com.theoriacodex.sources.http.SourceHttpClient
import java.io.IOException
import kotlin.math.max

internal class HitomiNozomiReader(
    private val httpClient: SourceHttpClient,
    knownSizeCacheMaxBytes: Long,
    membershipCacheMaxBytes: Long,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    private val knownNozomiSizes = HitomiByteBudgetCache<String, Long>(
        maxBytes = knownSizeCacheMaxBytes,
        weigh = { key, _ -> key.hitomiUtf8ByteWeight() + Long.SIZE_BYTES },
    )
    private val membershipCache = HitomiByteBudgetCache<String, Membership>(
        maxBytes = membershipCacheMaxBytes,
        weigh = { key, membership -> key.hitomiUtf8ByteWeight() + membership.ids.hitomiByteWeight() + Long.SIZE_BYTES },
    )
    private val membershipFlights = SharedFlights<String, IntArray>()

    suspend fun knownSizeSnapshot() = knownNozomiSizes.snapshot()
    suspend fun membershipSnapshot() = membershipCache.snapshot()

    suspend fun scanMatchingIds(
        primary: CompiledIndex,
        initialOffset: Long,
        pageSize: Int,
        secondaryIncludes: List<IntArray>,
        exclusions: List<IntArray>,
    ): HitomiIndexScan {
        var primaryOffset = initialOffset
        val survivingIds = HitomiIntArrayBuilder(pageSize)
        var exhausted = false
        var scannedIds = 0
        while (
            survivingIds.size < pageSize &&
            !exhausted &&
            scannedIds < MAX_PRIMARY_SCAN_IDS_PER_PAGE
        ) {
            val needed = pageSize - survivingIds.size
            val requestedIds = max(needed, PRIMARY_SCAN_CHUNK_IDS)
                .coerceAtMost(MAX_PRIMARY_SCAN_IDS_PER_PAGE - scannedIds)

            val range = readPrimaryRange(
                index = primary,
                firstIdIndex = primaryOffset,
                idCount = requestedIds,
            )
            if (range.ids.isEmpty()) {
                exhausted = true
                break
            }

            val consumedFromRange = collectMatches(range.ids, survivingIds, pageSize, secondaryIncludes, exclusions)
            scannedIds += consumedFromRange
            primaryOffset += consumedFromRange
            exhausted = range.exhausted && consumedFromRange >= range.ids.size
        }

        return HitomiIndexScan(survivingIds.toIntArray(), primaryOffset, scannedIds, exhausted)
    }

    private fun collectMatches(
        ids: IntArray,
        survivingIds: HitomiIntArrayBuilder,
        pageSize: Int,
        secondaryIncludes: List<IntArray>,
        exclusions: List<IntArray>,
    ): Int {
        var consumedFromRange = 0
        for (galleryId in ids) {
            consumedFromRange += 1
            if (matchesHitomiMemberships(galleryId, secondaryIncludes, exclusions)) {
                survivingIds.add(galleryId)
            }
            if (survivingIds.size >= pageSize) break
        }

        return consumedFromRange
    }

    suspend fun readCompleteNozomi(
        index: CompiledIndex,
        maxGalleryIds: Int,
    ): HitomiNozomiSnapshot {
        val ids = index.inlineIds?.let { ordered ->
            if (ordered.size > maxGalleryIds) {
                throw hitomiParseFailure("Hitomi global index exceeded the bounded gallery limit")
            }
            ordered.sortedDistinctCopy()
        } ?: readWholeNozomi(index.url, maxGalleryIds, WholeIndex.RANDOM)
        return HitomiNozomiSnapshot(ids = ids, fingerprint = ids.hitomiSha256Hex())
    }

    suspend fun nozomiSize(url: String): Long {
        knownNozomiSizes.get(url)?.let { return it }
        val response = requestNozomi(
            url = url,
            firstIdIndex = 0L,
            idCount = 1,
        )
        val size = when (response.statusCode) {
            404, 416 -> 0L
            200 -> HitomiNozomi.decodeGalleryIds(response.body).size.toLong()
            206 -> {
                validateNozomiBody(response.body)
                response.validatedContentRange()
                    ?.totalBytes
                    ?.let(::bytesToIdCount)
                    ?: throw hitomiParseFailure("Hitomi Nozomi size probe omitted its total length")
            }
            else -> throw hitomiHttpFailure("Nozomi size probe", response.statusCode)
        }
        knownNozomiSizes.put(url, size)
        return size
    }

    suspend fun membershipFor(index: CompiledIndex, startsSearch: Boolean): IntArray {
        val url = index.url
        usableMembership(url, startsSearch)?.let { return it }
        return membershipFlights.share(url) {
            usableMembership(url, startsSearch) ?: run {
                val ids = index.inlineIds?.sortedDistinctCopy()
                    ?: readWholeNozomi(url, HitomiNozomi.MAX_GALLERY_IDS, WholeIndex.SECONDARY)
                membershipCache.put(url, Membership(ids, nowMillis()))
                ids
            }
        }
    }

    private fun usableMembership(url: String, startsSearch: Boolean): IntArray? = membershipCache.get(url)
        ?.takeIf { !startsSearch || nowMillis() - it.loadedAtMillis in 0 until MEMBERSHIP_REUSE_MILLIS }
        ?.ids

    private suspend fun readWholeNozomi(url: String, maxIds: Int, index: WholeIndex): IntArray {
        val response = requestNozomi(
            url = url,
            firstIdIndex = 0L,
            idCount = maxIds,
            maxBodyBytes = Math.multiplyExact(maxIds, Int.SIZE_BYTES),
        )
        val body = when (response.statusCode) {
            404, 416 -> return IntArray(0)
            200 -> response.body
            206 -> {
                val contentRange = response.validatedContentRange()
                    ?: throw hitomiParseFailure(index.rangeMissing)
                if (contentRange.startByte != 0L) {
                    throw hitomiParseFailure(index.notFromZero)
                }
                val totalBytes = contentRange.totalBytes
                    ?: throw hitomiParseFailure(index.totalMissing)
                if (bytesToIdCount(totalBytes) > maxIds) {
                    throw hitomiParseFailure(index.overLimit)
                }
                if (response.body.size.toLong() != totalBytes) {
                    throw hitomiParseFailure(index.incomplete)
                }
                response.body
            }
            else -> throw hitomiHttpFailure(index.httpStep, response.statusCode)
        }
        return HitomiNozomi.decodeGalleryIds(body, maxIds).sortDistinctOwned()
    }

    suspend fun readPrimaryRange(
        index: CompiledIndex,
        firstIdIndex: Long,
        idCount: Int,
    ): PrimaryRange {
        val url = index.url
        index.inlineIds?.let { ids -> return ids.primaryRange(firstIdIndex, idCount) }
        val response = requestNozomi(url, firstIdIndex, idCount)
        return when (response.statusCode) {
            404, 416 -> PrimaryRange(IntArray(0), exhausted = true)
            200 -> HitomiNozomi.decodeGalleryIds(response.body).primaryRange(firstIdIndex, idCount)
            206 -> {
                val contentRange = response.validatedContentRange()
                    ?: throw hitomiParseFailure("Hitomi Nozomi page omitted its byte range")
                val expectedStartByte = Math.multiplyExact(firstIdIndex, Int.SIZE_BYTES.toLong())
                if (contentRange.startByte != expectedStartByte) {
                    throw hitomiParseFailure("Hitomi Nozomi response started at an unexpected byte")
                }
                val ids = HitomiNozomi.decodeGalleryIds(response.body)
                val totalIds = contentRange.totalBytes?.let(::bytesToIdCount)
                if (totalIds != null) knownNozomiSizes.put(url, totalIds)
                PrimaryRange(
                    ids = ids,
                    exhausted = when {
                        totalIds != null -> firstIdIndex + ids.size >= totalIds
                        else -> ids.size < idCount
                    },
                )
            }
            else -> throw hitomiHttpFailure("Nozomi page", response.statusCode)
        }
    }

    private fun SourceByteResponse.validatedContentRange(): ParsedContentRange? {
        val parsed = contentRange() ?: return null
        val bodyLength = parsed.endByte - parsed.startByte + 1L
        if (
            parsed.startByte < 0L ||
            parsed.endByte < parsed.startByte ||
            parsed.startByte % Int.SIZE_BYTES != 0L ||
            (parsed.endByte + 1L) % Int.SIZE_BYTES != 0L ||
            bodyLength != body.size.toLong() ||
            (parsed.totalBytes != null && parsed.totalBytes < parsed.endByte + 1L)
        ) {
            throw hitomiParseFailure("Hitomi Nozomi response reported an invalid byte range")
        }
        parsed.totalBytes?.let(::bytesToIdCount)
        return parsed
    }

    private suspend fun requestNozomi(
        url: String,
        firstIdIndex: Long,
        idCount: Int,
        maxBodyBytes: Int = MAX_NOZOMI_RESPONSE_BYTES,
    ): SourceByteResponse {
        return try {
            httpClient.getBytes(
                url = url,
                headers = HitomiProtocol.requestHeaders,
                range = HitomiNozomi.byteRangeForIds(firstIdIndex, idCount),
                maxBodyBytes = maxBodyBytes,
            )
        } catch (error: SourceHttpBodyTooLargeException) {
            throw SourceAdapterException(
                reason = SourceFailureReason.PARSE,
                message = "Hitomi Nozomi response ignored or exceeded its bounded byte range ($url)",
                cause = error,
            )
        } catch (error: IOException) {
            networkFailure("Hitomi Nozomi request failed ($url)", error)
        }
    }

    private companion object {
        private const val PRIMARY_SCAN_CHUNK_IDS = 2_048
        private const val MAX_PRIMARY_SCAN_IDS_PER_PAGE = 10_000
        private const val MAX_NOZOMI_RESPONSE_BYTES = 8 * 1024 * 1024
        private const val MEMBERSHIP_REUSE_MILLIS = 5 * 60 * 1_000L
        private val CONTENT_RANGE_PATTERN = Regex("""bytes\s+(\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE)
        private fun bytesToIdCount(bytes: Long): Long {
            if (bytes < 0L || bytes % Int.SIZE_BYTES != 0L) {
                throw HitomiProtocolException("Hitomi Nozomi byte length was not ID-aligned")
            }
            return bytes / Int.SIZE_BYTES
        }

        private fun IntArray.primaryRange(firstIdIndex: Long, idCount: Int): PrimaryRange {
            val from = firstIdIndex.coerceAtMost(size.toLong()).toInt()
            val until = (firstIdIndex + idCount).coerceAtMost(size.toLong()).toInt()
            return PrimaryRange(primitiveSlice(from, until), exhausted = until >= size)
        }

        private fun validateNozomiBody(body: ByteArray) {
            HitomiNozomi.decodeGalleryIds(body)
        }

        private fun SourceByteResponse.contentRange(): ParsedContentRange? {
            val raw = headers.entries
                .firstOrNull { (name, _) -> name.equals("Content-Range", ignoreCase = true) }
                ?.value
                ?.firstOrNull()
                ?: return null
            val match = CONTENT_RANGE_PATTERN.matchEntire(raw.trim()) ?: return null
            return ParsedContentRange(
                startByte = match.groupValues[1].toLong(),
                endByte = match.groupValues[2].toLong(),
                totalBytes = match.groupValues[3].takeUnless { value -> value == "*" }?.toLong(),
            )
        }
    }
}

private class Membership(val ids: IntArray, val loadedAtMillis: Long)

internal data class PrimaryRange(
    val ids: IntArray,
    val exhausted: Boolean,
)

private data class ParsedContentRange(
    val startByte: Long,
    val endByte: Long,
    val totalBytes: Long?,
)


internal data class HitomiIndexScan(
    val ids: IntArray,
    val nextOffset: Long,
    val scannedIds: Int,
    val exhausted: Boolean,
)

internal fun matchesHitomiMemberships(id: Int, includes: List<IntArray>, exclusions: List<IntArray>): Boolean =
    includes.all { it.binarySearch(id) >= 0 } && exclusions.none { it.binarySearch(id) >= 0 }

private enum class WholeIndex(
    val rangeMissing: String,
    val notFromZero: String,
    val totalMissing: String,
    val overLimit: String,
    val incomplete: String,
    val httpStep: String,
) {
    RANDOM(
        rangeMissing = "Hitomi random index omitted its byte range",
        notFromZero = "Hitomi random index returned only part of its declared snapshot",
        totalMissing = "Hitomi random index omitted its total size",
        overLimit = "Hitomi random index exceeded the bounded gallery limit",
        incomplete = "Hitomi random index returned only part of its declared snapshot",
        httpStep = "random Nozomi",
    ),
    SECONDARY(
        rangeMissing = "Hitomi secondary index did not report a complete byte range",
        notFromZero = "Hitomi secondary index did not start at byte zero",
        totalMissing = "Hitomi secondary index omitted its total length",
        overLimit = "A tag in this search is too common to filter by. Remove your broadest tag and try again.",
        incomplete = "Hitomi secondary index response was incomplete",
        httpStep = "Nozomi membership",
    ),
}
