package com.theoriacodex.app.di

import android.app.Application
import com.theoriacodex.app.customsites.SiteCookieBridge
import com.theoriacodex.app.network.AndroidBrowserCookieStore
import com.theoriacodex.app.network.AppHttpClients
import com.theoriacodex.data.android.room.RoomProfileBackupStore
import com.theoriacodex.data.android.room.TheoriaRoomDatabase
import com.theoriacodex.data.repository.BackupLibrary
import com.theoriacodex.data.repository.DATASTORE_SETTINGS_FILE_NAME
import com.theoriacodex.data.repository.DEFAULT_MAIN_PROFILE_ID
import com.theoriacodex.data.repository.LikedPost
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.data.storage.closeDataStores
import com.theoriacodex.domain.model.Codex
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.sources.http.HostOutageTracker
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class StrandedProfileStartupTest {
    @Test
    fun `profiles lost with a corrupt settings file come back with their Codices and likes (ADR 0324)`(): Unit =
        runBlocking(Dispatchers.IO) {
            val context = RuntimeEnvironment.getApplication()
            File(context.filesDir, "theoria_codex/$DATASTORE_SETTINGS_FILE_NAME").apply {
                parentFile!!.mkdirs()
                writeText("{not json")
            }
            val post = Post(id = PostId(SourceKey.PIXIV, "42"), preview = ImageRef(null, null, null), full = null,
                pageUrl = "https://www.pixiv.net/artworks/42", width = null, height = null,
                canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = null)
            val database = TheoriaRoomDatabase.create(context)
            try {
                RoomProfileBackupStore(database).merge(BackupLibrary(
                    listOf(
                        Codex(ProfileLibraryIds.codex("second", "a"), "Kept", 0),
                        Codex(ProfileLibraryIds.likes("second"), "Likes (Art)", 0),
                    ), emptyList(), listOf(post),
                    listOf(LikedPost("third", post.id, 1L, emptyList())),
                ))
                database.openHelper.writableDatabase
                    .execSQL("DELETE FROM codices WHERE codex_id = '${ProfileLibraryIds.likes("third")}'")
            } finally {
                database.close()
            }
            val cookies = SiteCookieBridge(AndroidBrowserCookieStore)
            val container = DefaultTheoriaAppContainer(
                context, cookies, AppHttpClients(cookies.cookieJar), HostOutageTracker(), MutableStateFlow(false),
            )

            try {
                withTimeout(30_000) { container.awaitDurableStores() }

                val profiles = container.data.settingsRepository.observeSettings().first().recommendationProfiles
                assertEquals(listOf("profile-main", "profile-alt", "second", "third"), profiles.map { it.profileId })
                assertEquals(listOf("Art", "Recovered profile"), profiles.drop(2).map { it.name })
                assertEquals("Kept", container.data.codexRepository.observeCodices().first()
                    .single { it.codexId == ProfileLibraryIds.codex("second", "a") }.name)
                container.workflows.profileBackup.export(includeRecents = true)
            } finally {
                container.applicationScope.closeDataStores()
            }
        }

    @Test
    fun `renamed default profiles come back under the names their Likes Codices record (ADR 0324)`(): Unit =
        runBlocking(Dispatchers.IO) {
            val context = RuntimeEnvironment.getApplication()
            File(context.filesDir, "theoria_codex/$DATASTORE_SETTINGS_FILE_NAME").apply {
                parentFile!!.mkdirs()
                writeText("{not json")
            }
            val database = TheoriaRoomDatabase.create(context)
            try {
                RoomProfileBackupStore(database).merge(BackupLibrary(
                    listOf(
                        Codex(ProfileLibraryIds.likes(DEFAULT_MAIN_PROFILE_ID), "Likes (Me)", 0),
                        Codex(ProfileLibraryIds.likes("profile-alt"), "Likes (Art)", 0),
                    ), emptyList(), emptyList(), emptyList(),
                ))
            } finally {
                database.close()
            }
            val cookies = SiteCookieBridge(AndroidBrowserCookieStore)
            val container = DefaultTheoriaAppContainer(
                context, cookies, AppHttpClients(cookies.cookieJar), HostOutageTracker(), MutableStateFlow(false),
            )

            try {
                withTimeout(30_000) { container.awaitDurableStores() }
                val profiles = container.data.settingsRepository.observeSettings().first().recommendationProfiles
                profiles.forEach { container.workflows.likesCodexSync.ensureProfileCodex(it) }

                assertEquals(listOf("Me", "Art"), profiles.map { it.name })
                assertEquals(listOf("Likes (Me)", "Likes (Art)"), container.data.codexRepository.observeCodices().first()
                    .filter { it.codexId.startsWith(ProfileLibraryIds.LIKES_PREFIX) }.map { it.name })
            } finally {
                container.applicationScope.closeDataStores()
            }
        }
}
