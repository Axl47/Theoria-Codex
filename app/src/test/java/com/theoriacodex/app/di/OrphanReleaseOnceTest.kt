package com.theoriacodex.app.di

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.fixtures.JourneyAppContainer
import com.theoriacodex.data.repository.CodexRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class OrphanReleaseOnceTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun `the startup release runs once however often the shell is composed (ADR 0016)`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        runBlocking(Dispatchers.IO) {
            val graph = JourneyAppContainer(ApplicationProvider.getApplicationContext(), temporary.newFolder(), emptyMap(), scope)
            graph.awaitReady()
            var releases = 0
            val data = graph.data.copy(codexRepository = object : CodexRepository by graph.data.codexRepository {
                override suspend fun releaseOrphanedPosts() {
                    releases++
                }
            })

            repeat(3) { data.releaseOrphanedPostsOnce() }

            assertEquals(1, releases)
            graph.shutdown()
        }
        scope.cancel()
    }
}
