package com.theoriacodex.app.developercopy

import android.app.Application
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.BackupLibrary
import com.theoriacodex.data.repository.BackupSeries
import com.theoriacodex.data.repository.DataStoreStatisticsRepository
import com.theoriacodex.data.repository.ProfileBackup
import com.theoriacodex.data.repository.ProfileBackupCodec
import com.theoriacodex.data.repository.StoredSeries
import com.theoriacodex.data.repository.StoredSeriesEntry
import com.theoriacodex.data.storage.withDataStoreScope
import com.theoriacodex.domain.series.ExtensionRepo
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.source.SiteAddress
import com.theoriacodex.domain.source.SiteAddressParse
import com.theoriacodex.domain.source.SiteProfile
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DeveloperCopyTransferTest {
    @get:Rule val temporary = TemporaryFolder()

    private val context = RuntimeEnvironment.getApplication()
    private val codec = ProfileBackupCodec()

    @Test fun `the copy carries series, custom sites, statistics and repositories, and only reads production (ADR 0184)`() = runTest {
        val seed = seed()
        restoreDeveloperCopy(context, codec.encode(seed))
        val production = productionBytes()

        val copied = readProductionBackup(context, temporary.newFolder())

        val after = productionBytes()
        assertEquals(emptyList<String>(), (production.keys + after.keys).filter { production[it] != after[it] })
        wipeApp()
        restoreDeveloperCopy(context, copied)
        val arrived = codec.decode(readProductionBackup(context, temporary.newFolder()))
        assertEquals(seed.library.series, arrived.library.series)
        assertEquals(seed.library.shelves, arrived.library.shelves)
        assertEquals(seed.customSources, arrived.customSources)
        assertEquals(seed.extensionRepos, arrived.extensionRepos)
        assertEquals(seed.profileStatistics, arrived.profileStatistics)
    }

    private suspend fun seed(): ProfileBackup {
        val settings = AppSettings()
        val statistics = withDataStoreScope { scope ->
            val store = DataStoreStatisticsRepository(temporary.newFolder(), scope)
            store.recordAppOpen(settings.activeProfileId)
            store.observeAllProfiles().first()
        }
        val series = BackupSeries(
            StoredSeries(Series(SeriesId(SourceKey.parseOrThrow("custom_mihon_7"), "/title/1"), "Title"), followed = true),
            listOf(StoredSeriesEntry(SeriesEntry("/chapter/1", "Ch.1"), sourceOrder = 0, firstSeenAtEpochMs = 4L, read = true)),
            shelves = listOf("Seasonal"),
        )
        val address = (SiteAddress.parse("safebooru.org") as SiteAddressParse.Valid).address
        return ProfileBackup(
            createdAtEpochMs = 0,
            settings = settings,
            library = BackupLibrary(emptyList(), emptyList(), emptyList(), emptyList(), series = listOf(series),
                shelves = listOf("Seasonal")),
            customSources = listOf(SiteProfile(address.derivedSourceId, address, "Booru", "GELBOORU_02", addedAtEpochMs = 1L)),
            extensionRepos = listOf(ExtensionRepo("https://a.example/repo", "A", "a".repeat(64))),
            profileStatistics = statistics,
        )
    }

    private fun productionBytes() = listOf(context.filesDir, context.noBackupFilesDir, databaseDirectory())
        .flatMap { root -> root.walk().filter { it.isFile && !it.isSqliteSideFile() } }
        .associate { it.path to it.readBytes().toList() }

    private fun File.isSqliteSideFile() = name.endsWith("-shm") || (name.endsWith("-wal") && length() == 0L)

    private fun wipeApp() {
        listOf(context.filesDir, context.noBackupFilesDir, databaseDirectory()).forEach { root ->
            root.listFiles().orEmpty().forEach { check(it.deleteRecursively()) }
        }
    }

    private fun databaseDirectory(): File = requireNotNull(context.getDatabasePath("probe").parentFile)
}
