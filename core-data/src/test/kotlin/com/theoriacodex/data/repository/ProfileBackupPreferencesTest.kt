package com.theoriacodex.data.repository

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProfileBackupPreferencesTest {
    @get:Rule val temporary = TemporaryFolder()

    private class Preference(val id: String, val read: (AppSettings) -> Any?, val changed: (AppSettings) -> AppSettings)

    private val preferences = SettingToggles.all.map { toggle ->
        Preference(toggle.id, toggle.read) { toggle.write(it, !toggle.read(it)) }
    } + SettingChoices.all.map { it.asPreference() }

    private fun <T> SettingChoice<T>.asPreference() = Preference(id, read) { settings ->
        write(settings, options.first { it != read(settings) })
    }

    @Test fun `every global preference in Settings is restored when asked and kept otherwise (ADR 0025)`() = runTest {
        for (preference in preferences) {
            val exported = device(preference.changed(AppSettings())).service.export()

            for (applyPreferences in listOf(true, false)) {
                val restoring = device(AppSettings())
                restoring.service.restore(exported, applyPreferences = applyPreferences)

                val expected = preference.read(if (applyPreferences) preference.changed(AppSettings()) else AppSettings())
                val restored = preference.read(restoring.settings.observeSettings().first())
                assertEquals("${preference.id}, applyPreferences=$applyPreferences", expected, restored)
            }
        }
    }

    private suspend fun device(initial: AppSettings) = Device().also { it.settings.updateSettings { initial } }

    private inner class Device {
        private val directory = temporary.newFolder()
        val settings = InMemorySettingsRepository()
        val service = ProfileBackupService(settings, FakeBackupStore(), InMemorySavedSearchRepository(),
            FileBackedReadingPositionRepository(directory), directory.resolve("restore.json"), clock = { 100L })
    }
}
