package com.theoriacodex.data.android.room

import java.util.WeakHashMap

internal class PostChangeJournal(private val capacity: Int = JOURNAL_KEYS) {
    private val latest = LinkedHashMap<Pair<String, String>, Long>()
    private var position = 0L
    private var dropped = 0L

    @Synchronized
    fun record(source: String, sourcePostId: String) {
        val key = source to sourcePostId
        latest.remove(key)
        latest[key] = ++position
        if (latest.size > capacity) {
            val eldest = latest.entries.first()
            dropped = eldest.value
            latest.remove(eldest.key)
        }
    }

    @Synchronized
    fun since(applied: Long): Entries = Entries(
        position = position,
        keys = if (applied < dropped) null else latest.filterValues { it > applied }.keys,
    )

    class Entries(val position: Long, val keys: Set<Pair<String, String>>?)

    companion object {
        internal const val JOURNAL_KEYS = 4_096
        private val journals = WeakHashMap<TheoriaRoomDatabase, PostChangeJournal>()

        fun of(database: TheoriaRoomDatabase): PostChangeJournal =
            synchronized(journals) { journals.getOrPut(database) { PostChangeJournal() } }
    }
}
