package com.theoriacodex.extensionhost

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.CheckBoxPreference
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import com.theoriacodex.domain.series.ExtensionSetting
import com.theoriacodex.domain.series.ExtensionSettingOption
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class SourceSettingsTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val store: SharedPreferences = context.getSharedPreferences("source_7", Context.MODE_PRIVATE)

    @Test
    fun `a setting shows its default until a value is stored`() {
        val settings = settings { screen ->
            screen.addPreference(SwitchPreferenceCompat(screen.context).apply { key = "data"; title = "Data saver"; summary = "Smaller images"; defaultValue = true })
            screen.addPreference(EditTextPreference(screen.context).apply { key = "host"; title = "Address"; defaultValue = "https://a.test"; dialogMessage = "Without a path" })
        }

        assertEquals(
            listOf(
                ExtensionSetting.Toggle("data", "Data saver", "Smaller images", enabled = true, on = true),
                ExtensionSetting.Text("host", "Address", null, enabled = true, value = "https://a.test", dialogMessage = "Without a path"),
            ),
            settings.list(),
        )

        store.edit().putBoolean("data", false).putString("host", "https://b.test").commit()

        assertEquals(listOf(false, "https://b.test"), settings.list().map { (it as? ExtensionSetting.Toggle)?.on ?: (it as ExtensionSetting.Text).value })
    }

    @Test
    fun `a change is stored where the source reads it`() {
        val settings = settings { screen ->
            screen.addPreference(CheckBoxPreference(screen.context).apply { key = "nsfw"; defaultValue = false })
            screen.addPreference(MultiSelectListPreference(screen.context).apply { key = "ratings"; entries = arrayOf("Safe", "Adult"); entryValues = arrayOf("s", "a") })
        }
        val (nsfw, ratings) = settings.list()

        assertTrue(settings.change((nsfw as ExtensionSetting.Toggle).copy(on = true)))
        assertTrue(settings.change((ratings as ExtensionSetting.MultiChoice).copy(values = setOf("a"))))

        assertTrue(store.getBoolean("nsfw", false))
        assertEquals(setOf("a"), store.getStringSet("ratings", null))
    }

    @Test
    fun `a change the store could not write is reported and not kept (ADR 0319)`() {
        val notAFolder = File.createTempFile("not-a-folder", null)
        val unwritable = FilePreferences(File(notAFolder, "source_7.json"))
        val settings = SourceSettings(context, SettingsHook({ unwritable }) { screen -> screen.addPreference(SwitchPreferenceCompat(screen.context).apply { key = "data" }) })
        val data = settings.list().single() as ExtensionSetting.Toggle

        assertThrows(IOException::class.java) { settings.change(data.copy(on = true)) }

        assertEquals(data, settings.list().single())
    }

    @Test
    fun `a change a listener saved itself but the store could not write is reported and not kept (ADR 0319)`() {
        val savesItself = listOf<(SharedPreferences, Boolean) -> Boolean>(
            { preferences, on -> preferences.edit().putBoolean("data", on).apply(); true },
            { preferences, on -> preferences.edit().putBoolean("data", on).commit() },
        )
        savesItself.forEach { save ->
            val unwritable = FilePreferences(File(File.createTempFile("not-a-folder", null), "source_7.json"))
            val settings = SourceSettings(context, SettingsHook({ unwritable }) { screen ->
                screen.addPreference(
                    SwitchPreferenceCompat(screen.context).apply {
                        key = "data"
                        onPreferenceChangeListener = Preference.OnPreferenceChangeListener { _, value -> save(unwritable, value as Boolean) }
                    },
                )
            })
            val data = settings.list().single() as ExtensionSetting.Toggle

            assertThrows(IOException::class.java) { settings.change(data.copy(on = true)) }

            assertEquals(data, settings.list().single())
            assertFalse(unwritable.contains("data"))
        }
    }

    @Test
    fun `a listener that took a change the store could not write is told the shown value again (ADR 0319)`() {
        val seen = mutableListOf<Any?>()
        val unwritable = FilePreferences(File(File.createTempFile("not-a-folder", null), "source_7.json"))
        val settings = SourceSettings(context, SettingsHook({ unwritable }) { screen ->
            screen.addPreference(
                SwitchPreferenceCompat(screen.context).apply {
                    key = "data"
                    onPreferenceChangeListener = Preference.OnPreferenceChangeListener { _, value -> seen += value; true }
                },
            )
        })
        val data = settings.list().single() as ExtensionSetting.Toggle

        assertThrows(IOException::class.java) { settings.change(data.copy(on = true)) }

        assertEquals(listOf<Any?>(true, false), seen)
    }

    @Test
    fun `a change listener that returns false keeps the old value`() {
        val seen = mutableListOf<Any?>()
        val settings = settings { screen ->
            screen.addPreference(
                EditTextPreference(screen.context).apply {
                    key = "host"
                    defaultValue = "https://a.test"
                    onPreferenceChangeListener = Preference.OnPreferenceChangeListener { _, value -> seen += value; (value as String).startsWith("https://") }
                },
            )
        }
        val host = settings.list().single() as ExtensionSetting.Text

        assertFalse(settings.change(host.copy(value = "ftp://b.test")))
        assertEquals("https://a.test", store.getString("host", null))
        assertTrue(settings.change(host.copy(value = "https://b.test")))

        assertEquals(listOf<Any?>("ftp://b.test", "https://b.test"), seen)
        assertEquals("https://b.test", store.getString("host", null))
    }

    @Test
    fun `a default is stored only for a named key the store lacks, and only of the preference's own type (ADR 0061)`() {
        store.edit().putString("host", "https://stored.test").commit()
        val settings = settings { screen ->
            screen.addPreference(SwitchPreferenceCompat(screen.context).apply { key = ""; defaultValue = true })
            screen.addPreference(EditTextPreference(screen.context).apply { key = "typed"; defaultValue = true })
            screen.addPreference(EditTextPreference(screen.context).apply { key = "host"; defaultValue = "https://a.test" })
            screen.addPreference(SwitchPreferenceCompat(screen.context).apply { key = "data"; defaultValue = true })
            screen.addPreference(SwitchPreferenceCompat(screen.context).apply { key = "bare" })
            screen.addPreference(
                ListPreference(screen.context).apply {
                    key = "chosen"
                    entries = arrayOf("A")
                    entryValues = arrayOf("a")
                    defaultValue = true
                },
            )
        }

        settings.list()

        assertEquals(mapOf("host" to "https://stored.test", "data" to true), store.all)
    }

    @Test
    fun `a summary the source works out is worked out again for each listing (ADR 0061)`() {
        val settings = settings { screen ->
            screen.addPreference(EditTextPreference(screen.context).apply { key = "host"; title = "Address"; summary = "Using ${this@SourceSettingsTest.store.getString("host", "none")}" })
        }
        val first = settings.list().single().summary

        store.edit().putString("host", "b.test").commit()

        assertEquals(listOf("Using none", "Using b.test"), listOf(first, settings.list().single().summary))
    }

    @Test
    fun `the source reads the value its row shows`() {
        store.edit().putString("host", "https://stored.test").commit()
        val seen = mutableListOf<String?>()
        val settings = settings { screen ->
            screen.addPreference(SwitchPreferenceCompat(screen.context).apply { key = "data"; defaultValue = true })
            screen.addPreference(
                EditTextPreference(screen.context).apply {
                    key = "host"
                    defaultValue = "https://a.test"
                    text = "set up"
                    onPreferenceChangeListener = Preference.OnPreferenceChangeListener { preference, _ -> seen += (preference as EditTextPreference).text; true }
                },
            )
        }
        val (_, host) = settings.list()

        assertEquals(true, store.all["data"])
        assertEquals("https://stored.test", (host as ExtensionSetting.Text).value)

        settings.change(host.copy(value = "https://b.test"))

        assertEquals(listOf<String?>("https://stored.test"), seen)
    }

    @Test
    fun `a listener can store its own text and refuse what was typed`() {
        val settings = settings { screen ->
            screen.addPreference(
                EditTextPreference(screen.context).apply {
                    key = "host"
                    onPreferenceChangeListener = Preference.OnPreferenceChangeListener { preference, value ->
                        (preference as EditTextPreference).text = (value as String).trim()
                        false
                    }
                },
            )
        }

        settings.change((settings.list().single() as ExtensionSetting.Text).copy(value = "  b.test "))

        assertEquals("b.test", (settings.list().single() as ExtensionSetting.Text).value)
    }

    @Test
    fun `a list offers its entries and its summary names the chosen one (ADR 0061)`() {
        val settings = settings { screen ->
            screen.addPreference(
                ListPreference(screen.context).apply {
                    key = "quality"
                    summary = "%s"
                    entries = arrayOf("Original", "Data saver")
                    entryValues = arrayOf("data", "data-saver")
                    defaultValue = "data"
                },
            )
        }
        val quality = settings.list().single() as ExtensionSetting.Choice

        assertEquals(listOf(ExtensionSettingOption("data", "Original"), ExtensionSettingOption("data-saver", "Data saver")), quality.options)
        assertEquals("Original", quality.summary)

        settings.change(quality.copy(value = "data-saver"))

        assertEquals("Data saver", settings.list().single().summary)
    }

    @Test
    fun `a list's listener finds the entry that was picked and can store a value itself`() {
        val settings = settings { screen ->
            screen.addPreference(
                ListPreference(screen.context).apply {
                    key = "server"
                    entries = arrayOf("First", "Second")
                    entryValues = arrayOf("one", "two")
                    onPreferenceChangeListener = Preference.OnPreferenceChangeListener { preference, picked ->
                        val list = preference as ListPreference
                        list.value = "${list.findIndexOfValue(picked as String)}:$picked"
                        false
                    }
                },
            )
        }

        settings.change((settings.list().single() as ExtensionSetting.Choice).copy(value = "two"))

        assertEquals("1:two", store.getString("server", null))
    }

    @Test
    fun `a switch describes each state, a hidden setting is left out and a disabled one cannot change`() {
        val settings = settings { screen ->
            screen.addPreference(SwitchPreferenceCompat(screen.context).apply { key = "a"; summaryOn = "Shown"; summaryOff = "Hidden"; isEnabled = false })
            screen.addPreference(SwitchPreferenceCompat(screen.context).apply { key = "b"; isVisible = false })
        }
        val only = settings.list().single() as ExtensionSetting.Toggle

        assertEquals("Hidden", only.summary)
        assertFalse(only.enabled)
        assertFalse(settings.change(only.copy(on = true)))
        assertNull(store.all["a"])
    }

    private fun settings(setup: (PreferenceScreen) -> Unit) = SourceSettings(context, SettingsHook({ store }, setup))
}
