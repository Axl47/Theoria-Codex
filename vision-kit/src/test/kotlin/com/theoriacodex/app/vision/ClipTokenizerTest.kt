package com.theoriacodex.app.vision

import java.util.zip.GZIPInputStream
import org.json.JSONArray
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ClipTokenizerTest {
    private fun resource(name: String) = checkNotNull(javaClass.classLoader).getResourceAsStream(name)

    @Test
    fun `phrases tokenize to the ids OpenCLIP gives them, including entities, other scripts and a phrase longer than the context`() {
        val tokenizer = GZIPInputStream(resource("clip-bpe-merges.txt.gz")).reader().use(::ClipTokenizer)
        val goldens = JSONArray(resource("clip-token-goldens.json").reader().readText())

        for (i in 0 until goldens.length()) {
            val golden = goldens.getJSONObject(i)
            val ids = golden.getJSONArray("ids").let { array -> IntArray(array.length(), array::getInt) }
            assertArrayEquals(golden.getString("text"), ids, tokenizer.encode(golden.getString("text")))
        }
    }
}
