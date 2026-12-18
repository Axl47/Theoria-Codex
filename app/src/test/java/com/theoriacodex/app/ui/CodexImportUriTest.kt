package com.theoriacodex.app.ui

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Looper
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CodexImportUriTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `the sharing app is asked for a file's type off the main thread (ADR 0243)`() = runBlocking {
        val provider = Robolectric.setupContentProvider(TypeProvider::class.java, AUTHORITY)

        assertTrue(isCodexImportUri(app, "content://$AUTHORITY/codex".toUri()))

        assertEquals(listOf(false), provider.askedOnMain)
    }

    class TypeProvider : ContentProvider() {
        val askedOnMain = mutableListOf<Boolean>()

        override fun getType(uri: Uri): String {
            askedOnMain += Looper.myLooper() == Looper.getMainLooper()
            return "application/json"
        }

        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    }

    private companion object {
        const val AUTHORITY = "codex.type.test"
    }
}
