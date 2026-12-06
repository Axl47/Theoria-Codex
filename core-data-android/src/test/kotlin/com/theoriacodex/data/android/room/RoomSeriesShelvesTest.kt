package com.theoriacodex.data.android.room

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.data.repository.MAX_SHELF_NAME_LENGTH
import com.theoriacodex.data.repository.RemovedShelf
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesId
import kotlin.random.Random
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RoomSeriesShelvesTest {
    private val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), TheoriaRoomDatabase::class.java)
        .allowMainThreadQueries().build()
    private val shelves = RoomSeriesShelves(database)
    private val series = RoomSeriesRepository(database) { 100L }
    private val ids = listOf("/a", "/b", "/c").map { SeriesId(SourceKey.parseOrThrow("custom_mihon_1"), it) }

    @After fun close() = database.close()

    @Test
    fun `shelf names are trimmed, never blank, never too long and never shared (ADR 0252)`() = runTest {
        val weekly = shelves.create("  Weekly ")!!
        assertEquals("Weekly", weekly.name)
        assertNull(shelves.create("Weekly"))
        assertNull(shelves.create("   "))
        assertNull(shelves.create("x".repeat(MAX_SHELF_NAME_LENGTH + 1)))
        assertEquals(MAX_SHELF_NAME_LENGTH, shelves.create(" " + "x".repeat(MAX_SHELF_NAME_LENGTH) + " ")?.name?.length)
        val done = shelves.create("Done")!!

        assertFalse(shelves.rename(done.id, " Weekly"))
        assertFalse(shelves.rename(done.id, ""))
        assertTrue(shelves.rename(weekly.id, "Weekly "))
        assertTrue(shelves.rename(done.id, "Finished"))
        assertEquals(listOf("Finished", "Weekly"), shelves.observeShelves().first().map { it.name }.filter { it.length < MAX_SHELF_NAME_LENGTH }.sorted())
    }

    @Test
    fun `a removed shelf comes back with its series, and a series that is gone stays off it (ADR 0252)`() = runTest {
        ids.forEach { series.store(Series(it, it.address)) }
        val weekly = shelves.create("Weekly")!!
        ids.forEach { shelves.setMember(weekly.id, it, member = true) }

        val removed = shelves.remove(weekly.id)!!
        assertTrue(shelves.observeShelves().first().isEmpty())
        assertTrue(shelves.observeMembers().first().isEmpty())
        series.moveSeries(ids[2], Series(SeriesId(SourceKey.parseOrThrow("custom_mihon_2"), "/c"), "c"), emptyList())
        shelves.restore(removed)

        assertEquals(listOf(weekly), shelves.observeShelves().first())
        assertEquals(ids.take(2).associateWith { setOf(weekly.id) }, shelves.observeMembers().first())
    }

    @Test
    fun `a series that is not stored, or a shelf that is gone, takes no membership (ADR 0252)`() = runTest {
        series.store(Series(ids[0], "a"))
        val weekly = shelves.create("Weekly")!!
        assertEquals(mapOf(ids[0] to setOf(shelves.create("Later", member = ids[0])!!.id)), shelves.observeMembers().first())
        shelves.setMember(shelves.observeMembers().first().getValue(ids[0]).single(), ids[0], member = false)
        assertTrue(shelves.create("Never", member = ids[1]) != null)

        shelves.setMember(weekly.id, ids[1], member = true)
        shelves.setMember(Long.MAX_VALUE, ids[0], member = true)

        assertTrue(shelves.observeMembers().first().isEmpty())
    }

    @Test
    fun `any run of shelf edits leaves the shelves and members a plain model predicts (ADR 0252)`() = runTest {
        ids.forEach { series.store(Series(it, it.address)) }
        val random = Random(252)
        val names = listOf("Weekly", " Weekly", "Done", "Later", " ", "")
        val model = mutableMapOf<Long, String>()
        val members = mutableMapOf<Long, MutableSet<SeriesId>>()
        val removed = ArrayDeque<RemovedShelf>()

        repeat(400) { step ->
            val shelf = (model.keys + (model.keys.maxOrNull() ?: 0L) + 1).random(random)
            val name = names.random(random)
            val trimmed = name.trim()
            when (random.nextInt(5)) {
                0 -> {
                    val created = shelves.create(name)
                    val expected = trimmed.isNotEmpty() && trimmed !in model.values
                    assertEquals("step $step", expected, created != null)
                    created?.let { model[it.id] = it.name; members[it.id] = mutableSetOf() }
                }
                1 -> {
                    val owner = model.entries.firstOrNull { it.value == trimmed }?.key
                    val expected = trimmed.isNotEmpty() && shelf in model && (owner == null || owner == shelf)
                    assertEquals("step $step", expected, shelves.rename(shelf, name))
                    if (expected) model[shelf] = trimmed
                }
                2 -> {
                    val gone = shelves.remove(shelf)
                    assertEquals("step $step", shelf in model, gone != null)
                    gone?.let {
                        assertEquals("step $step", members.getValue(shelf), it.members.toSet())
                        model -= shelf
                        members -= shelf
                        removed.addLast(it)
                    }
                }
                3 -> removed.removeLastOrNull()?.let { gone ->
                    shelves.restore(gone)
                    val into = model.entries.firstOrNull { it.value == gone.shelf.name }?.key ?: gone.shelf.id.also { model[it] = gone.shelf.name }
                    members.getOrPut(into) { mutableSetOf() } += gone.members
                }
                else -> {
                    val target = ids.random(random)
                    val member = random.nextBoolean()
                    shelves.setMember(shelf, target, member)
                    members[shelf]?.let { if (member) it += target else it -= target }
                }
            }
            assertEquals("step $step", model, shelves.observeShelves().first().associate { it.id to it.name })
            val expectedMembers = members.flatMap { (id, set) -> set.map { it to id } }.groupBy({ it.first }, { it.second }).mapValues { it.value.toSet() }
            assertEquals("step $step", expectedMembers, shelves.observeMembers().first())
        }
    }
}
