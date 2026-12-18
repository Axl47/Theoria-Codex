package com.theoriacodex.app.di

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.domain.series.ExtensionChoices
import com.theoriacodex.domain.series.ExtensionRepo
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DeviceExtensionChoicesTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun `nothing is on until it is turned on here and choices are kept in the device file (ADR 0189)`() = runTest {
        val file = File(folder.root, "extension_choices.json")
        val choices = DeviceExtensionChoices(file)
        assertEquals(ExtensionChoices(), choices.choices())

        choices.update { it.copy(trusted = mapOf("extension.b" to "cd34"), languages = mapOf("extension.b" to setOf("en"))) }

        val reopened = DeviceExtensionChoices(file)
        assertEquals(ExtensionChoices(mapOf("extension.b" to "cd34"), mapOf("extension.b" to setOf("en"))), reopened.choices())
    }

    @Test fun `a file written before reading languages were saved keeps every choice and reads none (ADR 0310)`() = runTest {
        val file = File(folder.root, "extension_choices.json")
        file.writeText(
            """{"trusted":{"extension.b":"cd34"},"languages":{"extension.b":["en"]},"owners":{"custom_mihon_1":"extension.b"},""" +
                """"repos":[{"url":"https://repo.example","name":"Repo","signingKey":"key"}]}""",
        )

        val choices = DeviceExtensionChoices(file)

        val old = ExtensionChoices(
            mapOf("extension.b" to "cd34"),
            mapOf("extension.b" to setOf("en")),
            mapOf("custom_mihon_1" to "extension.b"),
            listOf(ExtensionRepo("https://repo.example", "Repo", "key")),
        )
        assertEquals(old, choices.choices())
        choices.update { it.copy(readingLanguages = setOf("es", "en"), defaultsFrom = mapOf("a" to setOf("ko", "en"))) }
        assertEquals(old.copy(readingLanguages = setOf("en", "es"), defaultsFrom = mapOf("a" to setOf("en", "ko"))), DeviceExtensionChoices(file).choices())
    }

    @Test fun `source names are kept in the device file and a file from before them reads none (ADR 0063)`() = runTest {
        val file = File(folder.root, "extension_choices.json")
        file.writeText("""{"owners":{"custom_mihon_1":"extension.b"}}""")
        assertEquals(emptyMap<String, String>(), DeviceExtensionChoices(file).choices().names)

        DeviceExtensionChoices(file).update { it.copy(names = mapOf("custom_mihon_1" to "Site B")) }

        assertEquals(
            ExtensionChoices(owners = mapOf("custom_mihon_1" to "extension.b"), names = mapOf("custom_mihon_1" to "Site B")),
            DeviceExtensionChoices(file).choices(),
        )
    }

    @Test fun `extension choices live where Android neither backs them up nor transfers them (ADR 0007)`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()

        DeviceExtensionChoices.on(context).update { it.copy(trusted = mapOf("extension.b" to "cd34")) }

        assertTrue(File(context.noBackupFilesDir, "extension_choices.json").isFile)
    }
}
