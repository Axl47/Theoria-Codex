package com.theoriacodex.app.checks

import com.theoriacodex.data.checks.SeriesArrival
import com.theoriacodex.data.checks.SeriesCheckInput
import com.theoriacodex.data.checks.UnitAlert
import com.theoriacodex.data.checks.seriesUnitId
import com.theoriacodex.data.repository.FollowedCreator
import com.theoriacodex.data.repository.NewPostMarks
import com.theoriacodex.data.repository.RecentSearchEntry
import com.theoriacodex.data.repository.SavedSearchEntry
import com.theoriacodex.data.repository.SavedSearchNewPosts
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.SeriesKind
import com.theoriacodex.domain.series.extensionSourceKey
import org.junit.Assert.assertEquals
import org.junit.Test

class InboxSectionsTest {
    private val day = 24L * 60 * 60 * 1000

    @Test
    fun `the Inbox groups what is new by kind and leaves out kinds with nothing new (ADR 0250)`() {
        val manga = series(SeriesKind.MANGA, "Harbor of Glass")
        val anime = series(SeriesKind.ANIME, "Skyward Post")
        val creator = FollowedCreator(CreatorProfile(SourceKey.PIXIV, "Aster Vale", "1", uploadsQuery = "user:1"), "m1", NewPostMarks(latestPostIds = listOf("9")))
        val search = SavedSearchEntry("s", "Umbrella rain", RecentSearchEntry(Query.newest(SourceKey.PIXIV), "h", 0L), 0L)
        val read = alerts(manga, anime)
        val units = buildUnits(
            listOf(anime, manga), listOf(creator), emptyList(), listOf(search),
            SavedSearchNewPosts(marks = mapOf("s" to NewPostMarks(latestPostIds = listOf("PIXIV:9")))), read,
        )

        assertEquals(
            listOf("FOLLOWED" to listOf("Aster Vale"), "SEARCHES" to listOf("Umbrella rain"), "SERIES" to listOf("Harbor of Glass"), "ANIME" to listOf("Skyward Post")),
            units.titles(now = day),
        )

        val skipped = read + (seriesUnitId(anime.id) to UnitAlert(pending = 3, since = 0L, baselineAt = 0L, witness = "0"))
        assertEquals(
            listOf("SERIES" to listOf("Harbor of Glass"), "SKIPPED" to listOf("Skyward Post")),
            buildUnits(listOf(anime, manga), emptyList(), emptyList(), emptyList(), SavedSearchNewPosts(), skipped).titles(now = 31 * day),
        )
    }

    private fun LiveUnits.titles(now: Long) = inboxSections(now).map { (section, rows) -> section.name to rows.map { it.unit.title } }

    private fun series(kind: SeriesKind, title: String) =
        SeriesCheckInput(SeriesId(kind.extensionSourceKey(7), "/$title"), title, 0, listOf(SeriesArrival(5L, read = false)))

    private fun alerts(vararg inputs: SeriesCheckInput) = inputs.associate { seriesUnitId(it.id) to UnitAlert(baselineAt = 0L, witness = "0") }
}
