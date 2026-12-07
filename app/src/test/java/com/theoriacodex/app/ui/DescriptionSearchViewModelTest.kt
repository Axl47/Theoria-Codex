package com.theoriacodex.app.ui

import androidx.lifecycle.SavedStateHandle
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.vision.DescriptionSearch
import com.theoriacodex.domain.vision.LibraryScope
import com.theoriacodex.domain.vision.PhraseRank
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DescriptionSearchViewModelTest {
    private class Gated : DescriptionSearch {
        override val ready = MutableStateFlow(true)
        val asked = mutableListOf<String>()
        val answers = mutableMapOf<String, CompletableDeferred<PhraseRank>>()

        override suspend fun rank(phrase: String, scope: LibraryScope): PhraseRank {
            asked += phrase
            return answers.getOrPut(phrase) { CompletableDeferred() }.await()
        }

        fun answer(phrase: String, rank: PhraseRank) = answers.getOrPut(phrase) { CompletableDeferred() }.complete(rank)
    }

    private val search = Gated()
    private val owner by lazy { DescriptionSearchViewModel(SavedStateHandle(), search) { LibraryScope("p", setOf("c")) } }

    @Before fun main() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After fun reset() = Dispatchers.resetMain()

    @Test
    fun `a phrase replaced while ranking never shows the old result (ADR 0261)`() = runTest {
        owner.apply("red dress")
        owner.apply("blue sky")
        search.answer("red dress", ranked("old"))

        assertNull(owner.phrase.value.result)
        search.answer("blue sky", ranked("new"))
        assertEquals(ranked("new"), owner.phrase.value.result)
        assertEquals("blue sky", owner.phrase.value.phrase)
    }

    @Test
    fun `deleting the model while ranking shows not downloaded at once (ADR 0261)`() = runTest {
        owner.apply("red dress")

        search.ready.value = false

        assertEquals(PhraseRank.Unavailable, owner.phrase.value.result)
        search.answer("red dress", ranked("late"))
        assertEquals(PhraseRank.Unavailable, owner.phrase.value.result)
    }

    @Test
    fun `applying the same phrase again ranks it again as a new result (ADR 0261)`() = runTest {
        owner.apply("red dress")
        search.answer("red dress", ranked("first"))
        val first = owner.phrase.value.revision
        search.answers.clear()

        owner.apply("red dress")
        assertNull(owner.phrase.value.result)
        search.answer("red dress", ranked("second"))

        assertEquals(ranked("second"), owner.phrase.value.result)
        assertEquals(first + 1, owner.phrase.value.revision)
        assertEquals(listOf("red dress", "red dress"), search.asked)
    }

    @Test
    fun `a phrase restored after the process ended ranks again under its old revision, so the list keeps its place (ADR 0261)`() = runTest {
        val restored = DescriptionSearchViewModel(SavedStateHandle(mapOf("phrase" to "red dress", "phrase-revision" to 3)), search) {
            LibraryScope("p", setOf("c"))
        }

        search.answer("red dress", ranked("again"))

        assertEquals(ranked("again"), restored.phrase.value.result)
        assertEquals(3, restored.phrase.value.revision)
    }

    @Test
    fun `a ranking that throws shows search failed (ADR 0261)`() = runTest {
        val previous = Diagnostics.install { _, _, _ -> }
        val failing = object : DescriptionSearch by search {
            override suspend fun rank(phrase: String, scope: LibraryScope): PhraseRank = error("index unreadable")
        }
        val failed = DescriptionSearchViewModel(SavedStateHandle(), failing) { LibraryScope("p", setOf("c")) }

        failed.apply("red dress")

        assertEquals(PhraseRank.Failed, failed.phrase.value.result)
        previous?.let(Diagnostics::install)
    }

    private fun ranked(id: String) = PhraseRank.Ranked(mapOf(PostId(SourceKey.PIXIV, id) to 1f), shown = 1, notSearched = 0)
}
