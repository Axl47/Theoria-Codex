package com.theoriacodex.app.ui

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CodexImportUriTest {
    @Test
    fun theSharedFileTypeIsAskedOffTheCallingThread() = runTest {
        val provider = Robolectric.setupContentProvider(TypeProvider::class.java, AUTHORITY)

        assertFalse(isCodexImportUri(RuntimeEnvironment.getApplication(), Uri.parse("content://$AUTHORITY/shared")))

        assertNotNull(provider.caller)
        assertNotSame(Thread.currentThread(), provider.caller)
    }

    class TypeProvider : ContentProvider() {
        @Volatile var caller: Thread? = null

        override fun onCreate() = true

        override fun getType(uri: Uri): String {
            caller = Thread.currentThread()
            return "image/png"
        }

        override fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?): Cursor? = null

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?) = 0

        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?) = 0
    }

    private companion object {
        const val AUTHORITY = "com.theoriacodex.test.shared"
    }
}
