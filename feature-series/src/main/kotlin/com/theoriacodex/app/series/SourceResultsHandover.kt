package com.theoriacodex.app.series

import com.theoriacodex.domain.model.SourceKey

class SourceResultsHandover {
    private var held: Held? = null

    @Synchronized
    internal fun hand(key: SourceKey, query: String, listing: SeriesListing.Loaded?) {
        held = listing?.let { Held(key, query, it.copy(loadingMore = false, moreFailed = false)) }
    }

    @Synchronized
    internal fun take(key: SourceKey, query: String): SeriesListing.Loaded? =
        held?.takeIf { it.key == key && it.query == query }?.listing.also { held = null }

    private class Held(val key: SourceKey, val query: String, val listing: SeriesListing.Loaded)
}
