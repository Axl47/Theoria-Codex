package com.theoriacodex.app.di

import android.app.Application
import kotlin.coroutines.ContinuationInterceptor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AppStoreDispatchTest {
    @Test
    fun `the app's store scope runs on IO, so the stores opened on it write on IO (ADR 0032)`() = runBlocking(Dispatchers.IO) {
        withAppContainer { container ->
            assertSame(Dispatchers.IO, container.applicationScope.coroutineContext[ContinuationInterceptor])
        }
    }
}
