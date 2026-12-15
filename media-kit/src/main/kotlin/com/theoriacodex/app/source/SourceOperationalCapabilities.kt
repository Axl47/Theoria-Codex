package com.theoriacodex.app.source

import com.theoriacodex.app.viewer.MediaLookupSources
import com.theoriacodex.domain.adapter.CreatorBrowsing
import com.theoriacodex.domain.adapter.CreatorPostsSourceAdapter
import com.theoriacodex.domain.adapter.SourceAdapterRegistry
import com.theoriacodex.domain.model.SourceKey

fun SourceAdapterRegistry.creatorBrowsing(available: Set<SourceKey>): CreatorBrowsing {
    val registered = availableSources()
    return CreatorBrowsing(
        available.filter { it in registered }
            .mapNotNull { source -> (adapterFor(source) as? CreatorPostsSourceAdapter)?.let { source to it } }
            .toMap(),
    )
}

fun SourceAdapterRegistry.mediaLookupSources(): MediaLookupSources {
    val declared = availableSources().mapNotNull { source -> adapterFor(source)?.let { source to it.capabilities } }.toMap()
    return MediaLookupSources(
        expiringLinks = declared.filterValues { it.mediaLinksExpire }.keys,
        omittedPages = declared.filterValues { it.listingOmitsPages }.keys,
    )
}
