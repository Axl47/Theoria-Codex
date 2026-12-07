package com.theoriacodex.app.tags

import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.PostTaxonomyTerm
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Test

class PostActionTermsPinTest {
    @Test
    fun `post tag terms and their groups keep their words and order`() {
        val posts = listOf(
            post(
                canonical = listOf("x"), raw = emptyList(),
                taxonomy = listOf(
                    PostTaxonomyTerm(" english ", SearchFacet.LANGUAGE), PostTaxonomyTerm("big_hat"),
                    PostTaxonomyTerm("artist x", SearchFacet.ARTIST), PostTaxonomyTerm("tail", sourceNamespace = "female"),
                    PostTaxonomyTerm("beard", sourceNamespace = "male"), PostTaxonomyTerm("-sketch"), PostTaxonomyTerm(" "),
                    PostTaxonomyTerm("big_hat"), PostTaxonomyTerm("miku", SearchFacet.CHARACTER, sourceNamespace = " "),
                ),
            ),
            post(canonical = listOf(" cat ", "", "cat", "dog"), raw = listOf("raw"), taxonomy = emptyList()),
            post(canonical = emptyList(), raw = listOf("猫", "猫 "), taxonomy = emptyList()),
        )
        val rendered = posts.joinToString("\n") { post ->
            postActionTerms(post).joinToString { "${it.facet}/${it.sourceNamespace}/${it.value}" } + " | " +
                postActionTermGroups(post).joinToString { group -> "${group.label}=${group.terms.map { it.value }}" }
        }

        assertEquals(PINNED, rendered)
    }

    private fun post(canonical: List<String>, raw: List<String>, taxonomy: List<PostTaxonomyTerm>) = Post(
        id = PostId(SourceKey.GELBOORU, "1"), preview = ImageRef(null, null, null), full = null, pageUrl = null,
        width = null, height = null, canonicalTags = canonical, rawTags = raw, authorName = null, createdAtEpochMs = null,
        taxonomy = taxonomy,
    )

    private companion object {
        val PINNED = """
            |LANGUAGE/null/english, TAG/null/big_hat, ARTIST/null/artist x, TAG/female/tail, TAG/male/beard, TAG/null/-sketch, CHARACTER/null/miku | Artists=[artist x], Characters=[miku], Tags=[big_hat, -sketch], Female tags=[tail], Male tags=[beard], Languages=[english]
            |TAG/null/cat, TAG/null/dog | Tags=[cat, dog]
            |TAG/null/猫 | Tags=[猫]
        """.trimMargin()
    }
}
