package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.CommentOrder
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.ViewerOrientation
import com.theoriacodex.domain.model.ViewerPlaybackMode
import java.lang.reflect.Modifier
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProfileBackupPreferencesTest {
    @get:Rule val temporary = TemporaryFolder()

    private class Preference(val id: String, val changed: (AppSettings) -> AppSettings)

    private val preferences = SettingToggles.all.map { toggle ->
        Preference(toggle.id) { toggle.write(it, !toggle.read(it)) }
    } + SettingChoices.all.map { it.asPreference() } + listOf(
        Preference("library-sort") { it.copy(codexLibrarySort = CodexLibrarySort.NEWEST) },
        Preference("enabled-sources") { it.copy(runtime = it.runtime.copy(enabledSources = it.runtime.enabledSources.drop(1).toSet())) },
        Preference("source-weights") { settings ->
            val runtime = settings.runtime
            val weights = SourceWeightSettings.redistribute(runtime.sourceWeights, SourceKey.PIXIV, 0.5)
            settings.copy(runtime = SourceWeightSettings.updateWeights(runtime, runtime.enabledSources, weights))
        },
        Preference("playback-mode") { it.viewer { copy(playbackMode = ViewerPlaybackMode.entries.first { mode -> mode != playbackMode }) } },
        Preference("orientation-lock") { it.viewer { copy(orientationLock = ViewerOrientation.entries.first()) } },
        Preference("comment-order") { it.viewer { copy(commentOrder = CommentOrder.entries.first { order -> order != commentOrder }) } },
        Preference("subtitle-size") { it.viewer { copy(subtitleSizePercent = subtitleSizePercent + 50) } },
    )

    private val notPreferences = setOf(
        "followedCreators", "creatorAliases", "recommendationProfiles", "activeProfileId",
        "forYouBlacklistByProfile", "hiddenCreatorsByProfile", "favoriteTagsByProfile", "providerHealth",
    )

    private val defaults = RepositoryPolicies.normalizeSettings(AppSettings())

    @Test fun `every global preference is restored when asked and kept otherwise (ADR 0025)`() = runTest {
        for (preference in preferences) {
            val changed = RepositoryPolicies.normalizeSettings(preference.changed(defaults))
            for ((backedUp, local) in listOf(changed to defaults, defaults to changed)) {
                val exported = device(backedUp).service.export()

                for (applyPreferences in listOf(true, false)) {
                    val restoring = device(local)
                    restoring.service.restore(exported, applyPreferences = applyPreferences)

                    val expected = preferenceValues(if (applyPreferences) backedUp else local)
                    val restored = preferenceValues(restoring.settings.observeSettings().first())
                    assertEquals("${preference.id}, backed up ${backedUp == changed}, applyPreferences=$applyPreferences", expected, restored)
                }
            }
        }
    }

    @Test fun `every settings field is either profile data or a preference the restore test changes (ADR 0025)`() {
        val changedFields = preferences.flatMap { preference ->
            val before = leaves(defaults)
            val after = leaves(RepositoryPolicies.normalizeSettings(preference.changed(defaults)))
            before.keys.filter { before[it] != after[it] }.also { assertNotEquals(preference.id, emptyList<String>(), it) }
        }.toSet()

        assertTrue(leaves(defaults).keys.containsAll(notPreferences))
        assertEquals(leaves(defaults).keys - notPreferences, changedFields)
    }

    private fun preferenceValues(settings: AppSettings) = leaves(settings) - notPreferences

    private fun leaves(value: Any?, path: String = ""): Map<String, Any?> {
        if (value == null || value is Enum<*> || !value.javaClass.packageName.startsWith("com.theoriacodex")) {
            return mapOf(path to value)
        }
        return value.javaClass.declaredFields.filterNot { Modifier.isStatic(it.modifiers) }.flatMap { field ->
            field.isAccessible = true
            leaves(field.get(value), if (path.isEmpty()) field.name else "$path.${field.name}").entries
        }.associate { it.toPair() }.ifEmpty { mapOf(path to value) }
    }

    private fun <T> SettingChoice<T>.asPreference() = Preference(id) { settings -> write(settings, options.first { it != read(settings) }) }

    private fun AppSettings.viewer(change: ViewerSettings.() -> ViewerSettings) = copy(viewer = viewer.change())

    private suspend fun device(initial: AppSettings) = Device().also { it.settings.updateSettings { initial } }

    private inner class Device {
        private val directory = temporary.newFolder()
        val settings = InMemorySettingsRepository()
        val service = ProfileBackupService(settings, FakeBackupStore(), InMemorySavedSearchRepository(),
            InMemoryReadingPositionRepository(), directory.resolve("restore.json"), clock = { 100L })
    }
}
