package com.theoriacodex.app.media.spool

internal data class SpoolUsage<K>(val key: K, val state: SpoolState, val current: Boolean, val lastUsed: Long) {
    val retained: Boolean get() = current || state.held
}

internal fun <K> spoolEvictions(entries: List<SpoolUsage<K>>, maxBytes: Long, maxFiles: Int): List<K> {
    var bytes = entries.sumOf { it.state.diskBytes }
    var files = entries.size
    return entries.filterNot(SpoolUsage<K>::retained).sortedBy(SpoolUsage<K>::lastUsed).mapNotNull { entry ->
        if (bytes <= maxBytes && files <= maxFiles) return@mapNotNull null
        bytes -= entry.state.diskBytes
        files--
        entry.key
    }
}
