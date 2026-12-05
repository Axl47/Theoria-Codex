package com.theoriacodex.sources.nhentai

import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.PostTaxonomyTerm
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.nhentaiArtistCreatorProfile

internal fun List<PostTaxonomyTerm>.nhentaiCreatorProfiles(): List<CreatorProfile> = asSequence()
    .filter { it.facet == SearchFacet.ARTIST && it.sourceNamespace == NHENTAI_ARTIST_NAMESPACE }
    .mapNotNull { term -> nhentaiArtistCreatorProfile(term.value) }
    .distinctBy(CreatorProfile::profileId)
    .toList()
