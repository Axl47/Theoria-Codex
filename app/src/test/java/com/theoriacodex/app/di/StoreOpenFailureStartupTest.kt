package com.theoriacodex.app.di

import android.app.Application
import com.theoriacodex.data.repository.DATASTORE_SETTINGS_FILE_NAME
import com.theoriacodex.data.repository.DATASTORE_STATISTICS_FILE_NAME
import com.theoriacodex.data.repository.DATASTORE_UI_RESTORE_FILE_NAME
import com.theoriacodex.data.repository.SITE_PROFILES_FILE_NAME
import com.theoriacodex.data.storage.UnsupportedStoreSchemaException
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class StoreOpenFailureStartupTest {
    @Test fun `settings from a newer build fail startup without crashing the app, and Retry opens them (ADR 0032)`() =
        failsThenRetries(DATASTORE_SETTINGS_FILE_NAME)

    @Test fun `UI state from a newer build fails startup without crashing the app, and Retry opens it (ADR 0032)`() =
        failsThenRetries(DATASTORE_UI_RESTORE_FILE_NAME)

    @Test fun `statistics from a newer build fail startup without crashing the app, and Retry opens them (ADR 0032)`() =
        failsThenRetries(DATASTORE_STATISTICS_FILE_NAME)

    @Test fun `sites from a newer build fail startup without crashing the app, and Retry opens them (ADR 0032)`() =
        failsThenRetries(SITE_PROFILES_FILE_NAME)

    private fun failsThenRetries(name: String) = runTest {
        withContext(Dispatchers.IO) {
            val directory = RuntimeEnvironment.getApplication().filesDir.resolve("theoria_codex").apply(File::mkdirs)
            directory.resolve(SITE_PROFILES_FILE_NAME).writeText(SITES)
            val stored = directory.resolve(name)
            val readable = stored.takeIf(File::exists)?.readText()
            stored.writeText("""{"schemaVersion":999}""")
            withAppContainer { container ->
                val failure = runCatching { container.awaitDurableStores() }.exceptionOrNull()
                assertTrue("$failure", generateSequence(failure) { it.cause }.any { it is UnsupportedStoreSchemaException })

                if (readable == null) stored.delete() else stored.writeText(readable)
                container.awaitDurableStores()
                assertEquals("Safe", container.customSites.sites.first { it.isNotEmpty() }.single().label)
            }
        }
    }

    private companion object {
        const val SITES = """{"schemaVersion":1,"sites":[{"sourceId":"custom_safebooru_org","baseUrl":"https://safebooru.org",""" +
            """"label":"Safe","family":"GELBOORU_02","credentialsRequired":false,"addedAt":1}]}"""
    }
}
