package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.FileStateCell
import com.theoriacodex.data.storage.FileStoreRecoveryRegistry
import com.theoriacodex.data.storage.UnsupportedStoreSchemaException
import com.theoriacodex.data.storage.assertStoredFormat
import com.theoriacodex.domain.model.SourceKey
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class ForYouLaneDialsRepositoryTest {
    @get:Rule val temporary = TemporaryFolder()

    private val sky = ForYouLaneDialKey.of(SourceKey.GELBOORU, "sky")
    private val cat = ForYouLaneDialKey.of(SourceKey.DANBOORU, "Cat_Ears")

    @Test
    fun `Show less survives reopening per profile and an emptied profile is dropped from the file (ADR 0249)`() = runTest {
        val directory = temporary.newFolder()
        val repository = FileBackedForYouLaneDialsRepository(directory, ioDispatcher = UnconfinedTestDispatcher(testScheduler))
        repository.update("main") { it.copy(showLess = setOf(cat, sky)) }
        repository.update("second") { it.copy(showLess = setOf(cat)) }

        val reopened = FileBackedForYouLaneDialsRepository(directory, ioDispatcher = UnconfinedTestDispatcher(testScheduler))
        assertEquals(ForYouLaneDials(setOf(cat, sky)), reopened.observe("main").first())
        assertEquals("cat ears", cat.tag)

        reopened.update("second") { it.copy(showLess = emptySet()) }
        assertEquals(ForYouLaneDials(), reopened.observe("second").first())
        assertTrue("second" !in directory.resolve(FOR_YOU_LANE_DIALS_FILE_NAME).readText())
    }

    @Test
    fun `a snooze alone keeps its profile in the file, and a file from before snoozes reads as none (ADR 0347)`() = runTest {
        val directory = temporary.newFolder()
        val file = directory.resolve(FOR_YOU_LANE_DIALS_FILE_NAME)
        file.writeText("""{"schemaVersion":1,"profiles":{"main":{"showLess":[{"source":"DANBOORU","tag":"cat ears"}]}}}""")
        val repository = FileBackedForYouLaneDialsRepository(directory, ioDispatcher = UnconfinedTestDispatcher(testScheduler))
        assertEquals(ForYouLaneDials(showLess = setOf(cat)), repository.observe("main").first())

        repository.update("main") { ForYouLaneDials(snoozed = mapOf(sky to 20805L)) }

        val reopened = FileBackedForYouLaneDialsRepository(directory, ioDispatcher = UnconfinedTestDispatcher(testScheduler))
        assertEquals(ForYouLaneDials(snoozed = mapOf(sky to 20805L)), reopened.observe("main").first())
        assertEquals(setOf(sky), reopened.observe("main").first().snoozedOn(20805L))
        assertEquals(emptySet<ForYouLaneDialKey>(), reopened.observe("main").first().snoozedOn(20806L))
    }

    @Test
    fun `a write that fails publishes nothing and the stored value stays`() = runTest {
        var failing = false
        val cell = FileStateCell(emptyMap<String, ForYouLaneDials>()) { if (failing) throw IOException("disk full") }
        val repository = CellForYouLaneDialsRepository(cell, { false })
        repository.update("main") { it.copy(showLess = setOf(cat)) }

        failing = true
        val failure = runCatching { repository.update("main") { it.copy(showLess = setOf(sky)) } }
        assertTrue(failure.isFailure)
        assertEquals(ForYouLaneDials(showLess = setOf(cat)), repository.observe("main").first())
    }

    @Test
    fun `a write queued for a profile that was deleted meanwhile does not bring it back`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val retired = mutableSetOf<String>()
        var writes = 0
        val cell = FileStateCell(emptyMap<String, ForYouLaneDials>()) { if (writes++ == 1) gate.await() }
        val repository = CellForYouLaneDialsRepository(cell, retired::contains)
        repository.update("gone") { it.copy(showLess = setOf(sky)) }

        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        launch(dispatcher) { repository.update("main") { it.copy(showLess = setOf(cat)) } }
        launch(dispatcher) { repository.deleteProfile("gone") }
        launch(dispatcher) { repository.update("gone") { it.copy(showLess = setOf(cat)) } }
        retired += "gone"
        gate.complete(Unit)
        testScheduler.advanceUntilIdle()

        assertEquals(ForYouLaneDials(), repository.observe("gone").first())
        assertEquals(ForYouLaneDials(showLess = setOf(cat)), repository.observe("main").first())
    }

    @Test
    fun `an unreadable file is set aside and reads as no dials (ADR 0032)`() = runTest {
        val directory = temporary.newFolder()
        directory.resolve(FOR_YOU_LANE_DIALS_FILE_NAME).writeText("{not json")
        val registry = FileStoreRecoveryRegistry()
        val repository = FileBackedForYouLaneDialsRepository(
            directory, ioDispatcher = UnconfinedTestDispatcher(testScheduler), recoveryRegistry = registry,
        )

        assertEquals(ForYouLaneDials(), repository.observe("main").first())
        assertEquals(listOf("For You lane dials"), registry.recoveries.value.map { it.logicalStore })
        assertTrue(directory.listFiles().orEmpty().any { it.name.startsWith("$FOR_YOU_LANE_DIALS_FILE_NAME.corrupt-") })
    }

    @Test
    fun `a failed first read keeps the observation alive so a later write still reaches the same screen (ADR 0249)`() = runTest {
        var failing = true
        val cell = FileStateCell(load = { if (failing) throw IOException("busy") else emptyMap<String, ForYouLaneDials>() }, write = {})
        val repository = CellForYouLaneDialsRepository(cell, { false })
        val seen = mutableListOf<ForYouLaneDials>()
        val watching = launch(UnconfinedTestDispatcher(testScheduler)) { repository.observe("main").collect { seen += it } }
        assertEquals(listOf(ForYouLaneDials()), seen)

        failing = false
        repository.update("main") { it.copy(showLess = setOf(cat)) }

        assertEquals(ForYouLaneDials(showLess = setOf(cat)), seen.last())
        watching.cancel()
    }

    @Test
    fun `a well-shaped file with a schema version below the first is set aside, so a retry reads it as no dials (ADR 0249)`() = runTest {
        val directory = temporary.newFolder()
        val file = directory.resolve(FOR_YOU_LANE_DIALS_FILE_NAME)
        file.writeText("""{"schemaVersion":0,"profiles":{}}""")
        val registry = FileStoreRecoveryRegistry()
        val repository = FileBackedForYouLaneDialsRepository(
            directory, ioDispatcher = UnconfinedTestDispatcher(testScheduler), recoveryRegistry = registry,
        )

        repository.awaitReady()

        assertEquals(ForYouLaneDials(), repository.observe("main").first())
        assertEquals(listOf("For You lane dials"), registry.recoveries.value.map { it.logicalStore })
    }

    @Test
    fun `an observer that saw a failed read recovers when the store opens, without waiting for a write (ADR 0249)`() = runTest {
        var failing = true
        val stored = mapOf("main" to ForYouLaneDials(showLess = setOf(cat)))
        val cell = FileStateCell(load = { if (failing) throw IOException("busy") else stored }, write = {})
        val repository = CellForYouLaneDialsRepository(cell, { false })
        val seen = mutableListOf<ForYouLaneDials>()
        val watching = launch(UnconfinedTestDispatcher(testScheduler)) { repository.observe("main").collect { seen += it } }
        assertEquals(listOf(ForYouLaneDials()), seen)

        failing = false
        repository.awaitReady()

        assertEquals(ForYouLaneDials(showLess = setOf(cat)), seen.last())
        watching.cancel()
    }

    @Test
    fun `a file a newer build wrote in a shape this build cannot read is refused and left as it was (ADR 0032)`() = runTest {
        val directory = temporary.newFolder()
        val file = directory.resolve(FOR_YOU_LANE_DIALS_FILE_NAME)
        val newer = """{"schemaVersion":2,"profiles":[{"profile":"main","dials":{}}]}"""
        file.writeText(newer)
        val registry = FileStoreRecoveryRegistry()
        val repository = FileBackedForYouLaneDialsRepository(
            directory, ioDispatcher = UnconfinedTestDispatcher(testScheduler), recoveryRegistry = registry,
        )

        assertTrue(runCatching { repository.awaitReady() }.exceptionOrNull() is UnsupportedStoreSchemaException)
        assertTrue(runCatching { repository.update("main") { it.copy(showLess = setOf(cat)) } }.isFailure)

        assertEquals(newer, file.readText())
        assertTrue(registry.recoveries.value.isEmpty())
        assertEquals(listOf(FOR_YOU_LANE_DIALS_FILE_NAME), directory.list().orEmpty().toList())
    }

    @Test
    fun `the same dials are written byte for byte whatever order they were made in`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        suspend fun written(vararg profiles: String, keys: List<ForYouLaneDialKey>): String {
            val directory = temporary.newFolder()
            val repository = FileBackedForYouLaneDialsRepository(directory, ioDispatcher = dispatcher)
            profiles.forEach { profile ->
                repository.update(profile) { ForYouLaneDials(keys.toSet()) }
            }
            return directory.resolve(FOR_YOU_LANE_DIALS_FILE_NAME).readText()
        }

        assertEquals(written("alpha", "zeta", keys = listOf(cat, sky)), written("zeta", "alpha", keys = listOf(sky, cat)))
    }

    @Test
    fun `the golden is what the store writes and pins every key (ADR 0034)`() = runTest {
        val golden = checkNotNull(javaClass.getResource("/golden/for-you-lane-dials/written.json")).readText()
        val dials = ForYouLaneDials(setOf(cat), snoozed = mapOf(sky to 20805L))
        assertStoredFormat(
            golden to ForYouLaneDialsFile(
                profiles = mapOf(
                    "main" to ForYouLaneDialsRecord(
                        showLess = listOf(ForYouLaneDialRecord("DANBOORU", "cat ears")),
                        snoozed = listOf(ForYouLaneSnoozeRecord("GELBOORU", "sky", 20805L)),
                    ),
                ),
            ),
        )

        val directory = temporary.newFolder()
        val repository = FileBackedForYouLaneDialsRepository(directory, ioDispatcher = UnconfinedTestDispatcher(testScheduler))
        repository.update("main") { dials }
        assertEquals(golden, directory.resolve(FOR_YOU_LANE_DIALS_FILE_NAME).readText())

        directory.resolve(FOR_YOU_LANE_DIALS_FILE_NAME).writeText(golden)
        val reopened = FileBackedForYouLaneDialsRepository(directory, ioDispatcher = UnconfinedTestDispatcher(testScheduler))
        assertEquals(dials, reopened.observe("main").first())
    }
}
