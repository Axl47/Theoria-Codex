package com.theoriacodex.app.settings

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import com.theoriacodex.app.testing.waitUntilSettled
import com.theoriacodex.app.ui.DescriptionSearchViewModel
import com.theoriacodex.app.vision.LibraryDescriptionSearch
import com.theoriacodex.app.vision.ModelFailure
import com.theoriacodex.app.vision.ModelState
import com.theoriacodex.app.vision.VisualModelSpec
import com.theoriacodex.app.vision.VisualModelStore
import com.theoriacodex.data.repository.DescriptionVectorRepository
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.vision.LibraryScope
import com.theoriacodex.domain.vision.PhraseRank
import com.theoriacodex.domain.vision.PredictedTagIndex
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DescriptionModelUnpublishedTest {
    @get:Rule val compose = createComposeRule()

    @get:Rule val folder = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val requests = AtomicInteger()
    private val reports = mutableListOf<String>()
    private val previousSink = Diagnostics.install { _, message, _ -> reports += message }

    @After
    fun tearDown() {
        scope.cancel()
        previousSink?.let(Diagnostics::install)
    }

    private val unpublished = OkHttpClient.Builder().addInterceptor(
        Interceptor { chain ->
            requests.incrementAndGet()
            Response.Builder().code(404).message("Not Found").body(ByteArray(0).toResponseBody())
                .request(chain.request()).protocol(Protocol.HTTP_1_1).build()
        },
    ).build()

    private val store by lazy { VisualModelStore(VisualModelSpec.clipB32Description("https://models.test/"), folder.root, unpublished, scope) { } }

    private val copy = ModelCopy("Search by description", "pitch", "attribution", "Delete description search?", "the Library's description index")

    @Test
    fun `while the model is unpublished nothing is asked for until a tap, and each tap asks once and says it is not available yet (ADR 0261)`() {
        compose.setContent { MaterialTheme { ModelGroup(copy, store, scope) {} } }

        compose.onNodeWithText("Download", substring = true).assertExists()
        compose.runOnIdle { assertEquals(0, requests.get()) }

        compose.onNodeWithText("Download", substring = true).performClick()
        compose.waitUntilSettled(5_000) { store.states.value == ModelState.Failed(ModelFailure.MISSING) }
        compose.onNodeWithText("Not available yet.").assertExists()
        compose.onNodeWithText("Download failed.").assertDoesNotExist()
        Thread.sleep(1_000)
        compose.runOnIdle { assertEquals(1, requests.get()) }

        compose.onNodeWithText("Check again").performClick()
        compose.waitUntilSettled(5_000) { requests.get() == 2 && store.states.value == ModelState.Failed(ModelFailure.MISSING) }
        compose.onNodeWithText("Not available yet.").assertExists()
        assertTrue(folder.root.walk().none { it.isFile })
        assertEquals(emptyList<String>(), reports)
    }

    @Test
    fun `a phrase restored without the model shows as not downloaded and never reaches the index (ADR 0261)`() {
        val untouched = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(DescriptionVectorRepository::class.java)) { _, method, _ ->
            error("the index is never read without the model: ${method.name}")
        } as DescriptionVectorRepository
        val search = LibraryDescriptionSearch(store, untouched, { PredictedTagIndex.Empty }, scope)
        val owner = DescriptionSearchViewModel(SavedStateHandle(mapOf("phrase" to "red dress")), search) { LibraryScope("p", setOf("c")) }

        compose.waitUntilSettled(5_000) { owner.phrase.value.result != null }

        assertEquals(PhraseRank.Unavailable, owner.phrase.value.result)
        assertEquals(false, owner.phrase.value.ready)
        assertEquals(0, requests.get())
    }
}
