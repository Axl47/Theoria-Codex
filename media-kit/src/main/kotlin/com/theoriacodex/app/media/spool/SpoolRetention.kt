package com.theoriacodex.app.media.spool

internal data class SpoolUsage<K>(val key: K, val bytes: Long, val retained: Boolean, val lastUsed: Long) {
    constructor(key: K, state: SpoolState, current: Boolean, lastUsed: Long) :
        this(key, state.diskBytes, retained = current || state.held, lastUsed)
}

internal fun <K> spoolEvictions(entries: List<SpoolUsage<K>>, maxBytes: Long, maxFiles: Int): List<K> {
    var bytes = entries.sumOf(SpoolUsage<K>::bytes)
    var files = entries.size
    return entries.filterNot(SpoolUsage<K>::retained).sortedBy(SpoolUsage<K>::lastUsed).mapNotNull { entry ->
        if (bytes <= maxBytes && files <= maxFiles) return@mapNotNull null
        bytes -= entry.bytes
        files--
        entry.key
    }
}
