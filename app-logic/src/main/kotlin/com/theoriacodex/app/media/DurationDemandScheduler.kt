package com.theoriacodex.app.media

import com.theoriacodex.domain.model.SourceKey
import java.util.TreeSet

data class DurationExecutionGate(
    val lifecycleStarted: Boolean,
    val scrollIdle: Boolean,
) {
    fun allows(priority: DurationDemandPriority): Boolean {
        return lifecycleStarted && (scrollIdle || priority == DurationDemandPriority.ACTIVE_FILTER)
    }
}

data class ScheduledDurationWork(
    val key: MediaDurationKey,
    val priority: DurationDemandPriority,
    val demands: List<DurationDemand>,
    val sequence: Long,
)

class DurationDemandScheduler {
    private val entries = mutableMapOf<MediaDurationKey, QueueEntry>()
    private val lanes = DurationDemandPriority.entries.associateWith { mutableMapOf<SourceKey, TreeSet<Place>>() }
    private var sequence = 0L

    fun submit(demand: DurationDemand, sequence: Long = nextSequence()) {
        val entry = entries.getOrPut(demand.key) { QueueEntry() }
        entry.tickets[demand.identity] = Ticket(demand, sequence)
        place(demand.key, entry)
    }

    fun takeNext(
        gate: DurationExecutionGate,
        isSourceSaturated: (SourceKey) -> Boolean = { false },
    ): ScheduledDurationWork? {
        val next = lanes.entries.firstNotNullOfOrNull { (priority, sources) ->
            if (!gate.allows(priority)) return@firstNotNullOfOrNull null
            sources.filterKeys { source -> !isSourceSaturated(source) }.values.map(TreeSet<Place>::first).minWithOrNull(PLACE_ORDER)
        } ?: return null
        val demands = entries.getValue(next.key).tickets.values.map(Ticket::demand)
        remove(next.key)
        return ScheduledDurationWork(next.key, next.priority, demands, next.sequence)
    }

    fun removeIdentities(identities: Set<String>): Set<MediaDurationKey> {
        val affected = entries.filterValues { entry -> entry.tickets.keys.removeAll(identities) }
        affected.forEach { (key, entry) -> if (entry.tickets.isEmpty()) remove(key) else place(key, entry) }
        return affected.keys
    }

    fun remove(key: MediaDurationKey) {
        entries.remove(key)?.place?.let(::leave)
    }

    fun contains(key: MediaDurationKey): Boolean = key in entries

    fun isEmpty(): Boolean = entries.isEmpty()

    private fun nextSequence(): Long {
        sequence += 1L
        return sequence
    }

    private fun place(key: MediaDurationKey, entry: QueueEntry) {
        val priority = entry.tickets.values.minOf { it.demand.priority }
        val first = entry.tickets.values.filter { it.demand.priority == priority }.minOf(Ticket::sequence)
        entry.place?.let(::leave)
        val place = Place(key, priority, first)
        lanes.getValue(priority).getOrPut(key.postId.source) { TreeSet(PLACE_ORDER) }.add(place)
        entry.place = place
    }

    private fun leave(place: Place) {
        val sources = lanes.getValue(place.priority)
        val source = place.key.postId.source
        val queued = sources.getValue(source)
        queued.remove(place)
        if (queued.isEmpty()) sources.remove(source)
    }

    private data class Ticket(val demand: DurationDemand, val sequence: Long)

    private data class Place(val key: MediaDurationKey, val priority: DurationDemandPriority, val sequence: Long)

    private class QueueEntry(
        val tickets: LinkedHashMap<String, Ticket> = linkedMapOf(),
        var place: Place? = null,
    )

    private companion object {
        val PLACE_ORDER = compareBy<Place>(
            Place::sequence,
            { place -> place.key.postId.source },
            { place -> place.key.postId.sourcePostId },
            { place -> place.key.mediaFingerprint },
        )
    }
}
