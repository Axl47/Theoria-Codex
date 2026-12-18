package com.theoriacodex.app.developercopy

import android.content.Context
import com.theoriacodex.app.di.DeviceExtensionChoices
import com.theoriacodex.data.android.room.RoomProfileBackupStore
import com.theoriacodex.data.android.room.TheoriaRoomDatabase
import com.theoriacodex.data.android.room.openProfileLibrary
import com.theoriacodex.data.repository.DataStoreSettingsRepository
import com.theoriacodex.data.repository.DataStoreSiteProfileRepository
import com.theoriacodex.data.repository.DataStoreStatisticsRepository
import com.theoriacodex.data.repository.FileBackedReadingPositionRepository
import com.theoriacodex.data.repository.FileBackedSavedSearchRepository
import com.theoriacodex.data.repository.ProfileBackupService
import com.theoriacodex.data.repository.ReadOnlyProfileBackupFiles
import com.theoriacodex.data.storage.withDataStoreScope
import com.theoriacodex.extensionhost.StoredExtensionRepoList
import java.io.File

internal suspend fun readProductionBackup(context: Context, staging: File): ByteArray {
    val files = ReadOnlyProfileBackupFiles.capture(storageDirectory(context))
    val repos = DeviceExtensionChoices.on(context).choices().repos
    val databaseFile = File(staging, "snapshot.db")
    stageReadOnlyLibrary(context.getDatabasePath(TheoriaRoomDatabase.DEFAULT_DATABASE_NAME), databaseFile)
    val database = TheoriaRoomDatabase.create(context, databaseFile.path)
    val library = try { RoomProfileBackupStore(database).snapshot(true) } finally { database.close() }
    files.requireUnchanged()
    require(repos == DeviceExtensionChoices.on(context).choices().repos) { "Extension repositories changed during export" }
    return files.backup(library, repos)
}

internal suspend fun restoreDeveloperCopy(context: Context, bytes: ByteArray) {
    val storage = storageDirectory(context)
    val database = TheoriaRoomDatabase.create(context)
    try {
        withDataStoreScope { storesScope ->
            val settings = DataStoreSettingsRepository(storage, storesScope)
            settings.awaitReady()
            openProfileLibrary(database)
            val statistics = DataStoreStatisticsRepository(storage, storesScope)
            val siteProfiles = DataStoreSiteProfileRepository(storage, storesScope)
            statistics.awaitReady()
            siteProfiles.awaitReady()
            val backup = ProfileBackupService(
                settings, RoomProfileBackupStore(database), FileBackedSavedSearchRepository(storage),
                FileBackedReadingPositionRepository(storage), File(storage, "pending_profile_restore.json"),
                statistics = statistics,
                siteProfiles = siteProfiles,
                extensionRepos = StoredExtensionRepoList(DeviceExtensionChoices.on(context)),
            )
            backup.recoverPendingRestore()
            backup.restore(bytes, applyPreferences = true, selectImportedProfile = true)
        }
    } finally {
        database.close()
    }
}

private fun storageDirectory(context: Context) = File(context.filesDir, "theoria_codex")
