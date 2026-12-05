package com.theoriacodex.app.series

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.SeriesKind
import com.theoriacodex.domain.series.extensionSourceKey
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SeriesChapterPreferencesTest {
    @Test
    fun preferencesOpenOnFirstUseNotOnConstruction() {
        var opened = 0
        val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getApplicationContext(): Context = this

            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                opened++
                return super.getSharedPreferences(name, mode)
            }
        }
        val preferences = SharedPreferencesSeriesChapterPreferences(context)
        assertEquals(0, opened)

        val id = SeriesId(SeriesKind.MANGA.extensionSourceKey(1), "/tide")
        val chosen = ChapterDisplayPreferences(descending = false)
        preferences.write(id, chosen)

        assertEquals(chosen, preferences.read(id))
        assertEquals(1, opened)
    }
}
