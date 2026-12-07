package com.theoriacodex.app.codex

import com.theoriacodex.app.testing.testPost
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostTaxonomyTerm
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.vision.PredictedTag
import com.theoriacodex.domain.vision.PredictedTagIndex
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

class CodexTagIndexModelTest {
    private val sources = listOf(SourceKey.PIXIV, SourceKey.DANBOORU, SourceKey.IWARA, requireNotNull(SourceKey.parse("custom_example_org")))
    private val words = listOf("Long_Hair", "long hair", "LONG  HAIR", "rain", "Rain", "傘", "umbrella", "smile", "-excluded", "solo", " ", "sea_side")

    @Test fun `the index agrees with a per-post reference on random libraries (ADR 0244)`() {
        repeat(CASES) { case ->
            val random = Random(case)
            val posts = List(random.nextInt(1, 12)) { post(random, it) }
            val predicted = PredictedTagIndex(posts.filter { random.nextBoolean() }.associate { it.id to predictions(random) })
            val index = CodexTagIndex(CodexSourceTags(posts), predicted)
            val reference = posts.associateWith { keysOf(it, predicted) }

            assertEquals("case $case tags", counts(posts) { reference.getValue(it) }, index.tags.associate { it.key to it.count })
            val chips = counts(posts) { sourceKeysOf(it) }.filterValues { it in 1 until posts.size }
            assertEquals("case $case chips", chips, index.chipTags.associate { it.key to it.count })

            val candidates = candidates(random, posts)
            repeat(SELECTIONS) {
                val selected = (reference.values.flatten() + "ghost").shuffled(random).take(random.nextInt(0, 3)).distinct()
                val expected = candidates.filter { keysOf(it, predicted).containsAll(selected) }
                assertEquals("case $case $selected", expected.map(Post::id), index.filter(candidates, selected).map(Post::id))
            }
        }
    }

    private fun candidates(random: Random, posts: List<Post>): List<Post> {
        val kept = posts.filter { random.nextInt(4) > 0 }.map { post ->
            if (random.nextInt(5) == 0) post.copy(taxonomy = listOf(PostTaxonomyTerm(words.random(random)))) else post
        }
        val added = List(random.nextInt(0, 3)) { post(random, 100 + it) }
        return (kept + added).shuffled(random)
    }

    private fun post(random: Random, number: Int): Post {
        val source = sources.random(random)
        val taxonomy = List(random.nextInt(0, 5)) {
            PostTaxonomyTerm(words.random(random), translation = words.random(random).takeIf { random.nextInt(4) == 0 })
        }
        val creators = List(random.nextInt(0, 2)) { CreatorProfile(source, words.random(random), profileId = "p${random.nextInt(3)}") }
        val author = words.random(random).takeIf { random.nextBoolean() }
        return testPost(source = source, sourcePostId = "${number % 7}", canonicalTags = emptyList(), taxonomy = taxonomy, authorName = author)
            .copy(creatorProfiles = creators)
    }

    private fun predictions(random: Random): List<PredictedTag> = List(random.nextInt(0, 5)) {
        val kind = if (random.nextBoolean()) PredictedTag.Kind.GENERAL else PredictedTag.Kind.CHARACTER
        PredictedTag(words.random(random), listOf(0.35f, 0.49f, 0.5f, 0.69f, 0.7f, 0.95f).random(random), kind)
    }

    private fun counts(posts: List<Post>, keys: (Post) -> Set<String>): Map<String, Int> =
        posts.flatMap(keys).groupingBy { it }.eachCount()

    private fun keysOf(post: Post, predicted: PredictedTagIndex): Set<String> =
        sourceKeysOf(post) + predicted[post.id].orEmpty().filter { tag ->
            tag.score >= if (tag.kind == PredictedTag.Kind.GENERAL) 0.5f else 0.7f
        }.map { normalize(it.tag) }.filter(String::isNotEmpty)

    private fun sourceKeysOf(post: Post): Set<String> = (
        post.taxonomy.map { it.value }.filterNot { it.trim().startsWith("-") } +
            post.taxonomy.filterNot { it.value.trim().startsWith("-") }.mapNotNull { it.translation } +
            if (post.creatorProfiles.isEmpty()) listOfNotNull(post.authorName) else emptyList()
        ).map(::normalize).filter(String::isNotEmpty).toSet() +
        post.creatorProfiles.filter { it.displayName.isNotBlank() }.map { "creator:${it.source.id}:${it.profileId}" }

    private fun normalize(value: String): String = value.lowercase().replace('_', ' ').trim().split(Regex("\\s+")).filter(String::isNotEmpty).joinToString(" ")

    private companion object {
        const val CASES = 300
        const val SELECTIONS = 6
    }
}
