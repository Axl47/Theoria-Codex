package com.theoriacodex.app.developercopy

import android.content.Context
import com.theoriacodex.app.di.DeviceExtensionChoices
import com.theoriacodex.app.network.AppHttpClients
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
import com.theoriacodex.extensionhost.ExtensionCatalog
import java.io.File
import okhttp3.CookieJar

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
            val backup = ProfileBackupService(
                settings, RoomProfileBackupStore(database), FileBackedSavedSearchRepository(storage),
                FileBackedReadingPositionRepository(storage), File(storage, "pending_profile_restore.json"),
                statistics = DataStoreStatisticsRepository(storage, storesScope),
                siteProfiles = DataStoreSiteProfileRepository(storage, storesScope),
                extensionRepos = repoList(context),
            )
            backup.recoverPendingRestore()
            backup.restore(bytes, applyPreferences = true, selectImportedProfile = true)
        }
    } finally {
        database.close()
    }
}

private fun repoList(context: Context) = ExtensionCatalog(
    choices = DeviceExtensionChoices.on(context),
    client = AppHttpClients(CookieJar.NO_COOKIES).shared,
    kinds = emptyList(),
    packages = ::emptyList,
    read = { null },
    folder = context.cacheDir,
    health = File(context.cacheDir, "developer-copy-health.json"),
)

private fun storageDirectory(context: Context) = File(context.filesDir, "theoria_codex")
