package com.theoriacodex.domain.tags

import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceTagNormalizationTest {
    @Test
    fun `hitomi tags match across provider underscores and display spaces`() {
        assertEquals("full color", sourceTagKey(SourceKey.HITOMI, " Full_Color "))
        assertTrue(sourceTagsMatch(SourceKey.HITOMI, "full_color", "Full Color"))
    }

    @Test
    fun `html entities decode once and escaped booru tags match their real names (ADR 0010)`() {
        assertEquals("jojo's_bizarre_adventure", decodeHtmlEntities("jojo&#039;s_bizarre_adventure"))
        assertEquals("a&b <c> \"d\" 'e'", decodeHtmlEntities("a&amp;b &lt;c&gt; &quot;d&quot; &#x27;e&apos;"))
        assertEquals("&#039; &unknown; & plain", decodeHtmlEntities("&amp;#039; &unknown; & plain"))
        assertEquals("\uD83D\uDE00 \uD83D\uDE00", decodeHtmlEntities("&#128512; &#x1F600;"))
        assertTrue(sourceTagsMatch(SourceKey.GELBOORU, "jojo&#039;s_bizarre_adventure", "jojo's bizarre adventure"))
        assertEquals("jojo's_bizarre_adventure", sourceTagKey(SourceKey.RULE34XXX, "jojo&#039;s_bizarre_adventure"))
    }

    @Test
    fun `a tag saved under one spelling is saved under every spelling of it on that source (ADR 0279)`() {
        val keys = savedTagKeys(listOf(SourceKey.GELBOORU to "cat_ears", SourceKey.PIXIV to "VOCALOID"))

        assertTrue(isSavedTag(keys, SourceKey.GELBOORU, "Cat Ears"))
        assertTrue(isSavedTag(keys, SourceKey.PIXIV, "vocaloid"))
        assertFalse(isSavedTag(keys, SourceKey.DANBOORU, "cat_ears"))
        assertFalse(isSavedTag(keys, SourceKey.GELBOORU, "cat"))
    }

    @Test
    fun `custom sources spell tags the booru way (ADR 0004, 0010)`() {
        val custom = requireNotNull(SourceKey.parse("custom_safebooru_org"))

        assertEquals(TagDialect.UNDERSCORE, custom.tagDialect)
        assertEquals("cat_ears", sourceTagKey(custom, " Cat Ears "))
        assertEquals("cat_ears", sourceAutocompletePrefix(custom, "Cat Ears"))
        assertEquals("cat_ears", normalizeFavoriteTagForStorage(custom, "Cat Ears"))
        assertTrue(sourceTagsMatch(custom, "cat ears", "CAT_EARS"))
    }

    @Test
    fun `the whitespace regex is skipped only when no unicode space would change the tag (ADR 0010)`() {
        val unicodeSpaces = Regex("(?U)\\s+")
        for (code in Char.MIN_VALUE.code..Char.MAX_VALUE.code) {
            val character = code.toChar()
            for (tag in listOf("a${character}b", "a ${character}b", "a$character b")) {
                for (replacement in listOf(" ", "_")) {
                    if (tag.isAlreadyCollapsed(replacement)) {
                        assertEquals("U+%04X".format(code), tag, tag.replace(unicodeSpaces, replacement))
                    }
                }
            }
        }
    }

    @Test
    fun `every built-in source keeps its tag dialect (ADR 0010)`() {
        assertEquals(
            mapOf(
                "PIXIV" to TagDialect.SPACED,
                "GELBOORU" to TagDialect.UNDERSCORE,
                "AIBOORU" to TagDialect.UNDERSCORE,
                "DANBOORU" to TagDialect.UNDERSCORE,
                "NHENTAI" to TagDialect.SPACED,
                "HITOMI" to TagDialect.SPACED,
                "IWARA" to TagDialect.UNDERSCORE,
                "RULE34XXX" to TagDialect.UNDERSCORE,
                "RULE34PAHEAL" to TagDialect.SPACED,
                "RULE34VIDEO" to TagDialect.SPACED,
                "RULE34GEN" to TagDialect.SPACED,
            ),
            SourceKey.builtIns.associate { it.id to it.tagDialect },
        )
    }
}
