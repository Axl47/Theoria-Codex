package com.theoriacodex.extensionhost

import android.content.Context
import androidx.preference.Preference
import androidx.preference.SwitchPreferenceCompat
import com.theoriacodex.domain.diagnostics.DiagnosticSink
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.series.ExtensionChoiceStore
import com.theoriacodex.domain.series.ExtensionChoices
import com.theoriacodex.domain.series.ExtensionSetting
import java.io.IOException
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class ExtensionRegistrySettingsTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val store = context.getSharedPreferences("source_7", Context.MODE_PRIVATE)
    private val screenDelays = ArrayDeque<Long>()
    private var change: () -> Unit = {}

    private val source = ConfigurableStub { screen ->
        screenDelays.removeFirstOrNull()?.let(Thread::sleep)
        screen.addPreference(
            SwitchPreferenceCompat(screen.context).apply {
                key = "data"
                onPreferenceChangeListener = Preference.OnPreferenceChangeListener { _, _ -> change(); true }
            },
        )
    }

    private val registry = ExtensionRegistry(
        packages = { listOf(extension("a", signer = "key-1")) },
        load = { extension, host -> checkNotNull(extension.kind.adapt(source, host)) },
        choices = object : ExtensionChoiceStore {
            var choices = ExtensionChoices(trusted = mapOf("a" to "key-1"))

            override suspend fun choices() = choices

            override suspend fun update(transform: (ExtensionChoices) -> ExtensionChoices) {
                choices = transform(choices)
            }
        },
        images = ExtensionImages(),
        settings = { hook -> SourceSettings(context, SettingsHook({ store }, hook.setup)) },
        deviceLanguages = { listOf("en-US") },
        limitMs = LIMIT_MS,
    )

    private val turnOn = ExtensionSetting.Toggle("data", "", null, enabled = true, on = true)

    @Test
    fun `a source setting change that runs past its time is reported as not saved (ADR 0319)`() {
        runBlocking { registry.installed() }
        val release = CountDownLatch(1)
        change = { release.await() }

        try {
            assertThrows(IOException::class.java) { runBlocking { registry.change("/a.apk", "custom_mihon_7", turnOn) } }
            assertFalse(store.getBoolean("data", false))
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `a change that used most of the time still lists the extension's settings afterwards (ADR 0319)`() {
        runBlocking { registry.settings("/a.apk") }
        screenDelays += listOf(LIMIT_MS * 55 / 100, LIMIT_MS * 55 / 100)

        val listed = runBlocking { registry.change("/a.apk", "custom_mihon_7", turnOn) }

        assertEquals(listOf(true), listed.flatMap { it.settings }.map { (it as ExtensionSetting.Toggle).on })
    }

    @Test
    fun `a failed change is left to its caller to report, and only a listing logs what it skipped (ADR 0280, 0319)`() {
        runBlocking { registry.settings("/a.apk") }
        val logged = mutableListOf<String>()
        val before = Diagnostics.install { _, message, _ -> logged += message }
        try {
            change = { error("Broken listener") }
            assertThrows(IOException::class.java) { runBlocking { registry.change("/a.apk", "custom_mihon_7", turnOn) } }
            assertEquals(emptyList<String>(), logged)

            screenDelays += LIMIT_MS + 500
            runBlocking { registry.settings("/a.apk") }
            assertEquals(listOf("Skipped ${source.name} settings"), logged)
        } finally {
            Diagnostics.install(before ?: DiagnosticSink { _, _, _ -> })
        }
    }

    private companion object {
        const val LIMIT_MS = 2_000L
    }
}
