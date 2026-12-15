package com.theoriacodex.app.vision

import com.theoriacodex.domain.vision.LibraryScope
import com.theoriacodex.data.repository.StoredSignature
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.isSamePicture
import com.theoriacodex.domain.vision.LikenessSearch
import kotlin.math.sqrt
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryLikenessRankingTest {
    @Test fun `similar matches a double-precision oracle over the stored bytes for any paging (ADR 0245)`() = runTest {
        repeat(ROUNDS) { round ->
            val random = Random(round)
            val signatures = FakeLibrarySignatures()
            val hashes = List(8) { random.nextLong() }
            val rows = List(random.nextInt(1, 120)) { index ->
                val embedding = when (random.nextInt(10)) {
                    0 -> null
                    1 -> ByteArray(DIMENSIONS + 4)
                    else -> PictureEmbedding.encode(FloatArray(DIMENSIONS) { random.nextFloat() * 2f - 1f })
                }
                val flip = if (random.nextBoolean()) 1L shl random.nextInt(64) else 0L
                val hash = if (random.nextInt(4) == 0) null else hashes.random(random) xor flip
                Triple("p$index", hash, embedding)
            }
            rows.forEach { (name, hash, embedding) -> signatures.library(name, hash, embedding) }
            val seed = PictureEmbedding.encode(FloatArray(DIMENSIONS) { random.nextFloat() * 2f - 1f })
            val seedHash = hashes.random(random).takeIf { random.nextBoolean() }
            signatures.stored[id("seed")] = StoredSignature(seedHash, analysed = true, embedding = seed)
            val excluded = rows.filter { random.nextInt(8) == 0 }.mapTo(HashSet()) { id(it.first) }
            val limit = random.nextInt(1, 40)
            val engine = LibraryLikeness(
                signatures, MutableStateFlow(true), MutableStateFlow(0L), { "m" }, { null }, { error("stored seeds need no analysis") },
                { LibraryScope("profile-main", emptySet()) }, Dispatchers.Unconfined, pageSize = random.nextInt(1, 50),
            )

            val found = (engine.similar(post("seed"), LibraryScope("main", emptySet()), limit, analyse = false, exclude = excluded) as LikenessSearch.Found).matches

            val expected = oracle(seed, seedHash, rows.filter { id(it.first) !in excluded }, limit)
            assertEquals("round $round", expected.map { it.first }, found.map { it.postId.sourcePostId })
            expected.zip(found).forEach { (want, got) -> assertEquals("round $round", want.second, got.likeness.toDouble(), 1e-5) }
        }
    }

    private fun oracle(seed: ByteArray, seedHash: Long?, rows: List<Triple<String, Long?, ByteArray?>>, limit: Int): List<Pair<String, Double>> {
        val scored = rows.mapNotNull { (name, hash, embedding) -> embedding?.let { cosine(seed, it) }?.let { Triple(name, hash, it) } }
            .sortedWith(compareByDescending<Triple<String, Long?, Double>> { it.third }.thenBy { it.first })
        val kept = mutableListOf<Pair<String, Double>>()
        val keptHashes = listOfNotNull(seedHash).toMutableList()
        for ((name, hash, likeness) in scored) {
            if (hash != null && keptHashes.any { isSamePicture(it, hash) }) continue
            hash?.let(keptHashes::add)
            kept += name to likeness
            if (kept.size == limit) break
        }
        return kept
    }

    private fun cosine(a: ByteArray, b: ByteArray): Double? {
        val x = PictureEmbedding.decode(a)
        val y = PictureEmbedding.decode(b)
        val dot = x.indices.sumOf { x[it].toDouble() * y[it] }
        val norms = sqrt(x.sumOf { it.toDouble() * it } * y.sumOf { it.toDouble() * it })
        return if (norms == 0.0 || norms.isNaN()) null else (dot / norms).coerceIn(-1.0, 1.0)
    }

    private fun post(value: String) = Post(
        id = id(value), preview = ImageRef("https://cdn.example/$value.jpg", null, "image/jpeg"), full = null, pageUrl = null,
        width = null, height = null, canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = null,
    )

    private companion object {
        const val ROUNDS = 60
        const val DIMENSIONS = 24
    }
}
