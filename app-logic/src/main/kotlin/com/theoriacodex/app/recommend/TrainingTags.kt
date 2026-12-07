package com.theoriacodex.app.recommend

import com.theoriacodex.domain.adapter.TagSuggestion
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostTaxonomyTerm
import com.theoriacodex.domain.tags.isLegacyFacetType
import com.theoriacodex.domain.tags.tasteTags
import com.theoriacodex.domain.tags.tasteTaxonomy

fun trainingTagsFor(post: Post): List<String> = tasteTags(post)

fun recommendationTaxonomyFor(post: Post): List<PostTaxonomyTerm> = tasteTaxonomy(post)

fun TagSuggestion.isRecommendationTagSuggestion(): Boolean {
    return !isLegacyFacetType(type)
}
