package com.theoriacodex.sources.rule34

import com.theoriacodex.sources.common.parseHtml
import org.junit.Assert.assertEquals
import org.junit.Test

class Rule34KvsParserTest {
    @Test(timeout = 5_000)
    fun `long, escaped and unterminated values are read without backtracking`() {
        val long = "a".repeat(200_000)
        val escaped = "\\u00e9".repeat(30_000)
        val broken = "\\".repeat(80)
        val html = "<script>var flashvars = { video_url: 'https://a.example/1.mp4', title: '$long', " +
            "note: 'it\\'s', tags: '$escaped', bad: '$broken }; kt_player('p');</script>"

        val config = parseRule34KvsConfig(parseHtml(html))

        assertEquals(long, config.string("title"))
        assertEquals("it's", config.string("note"))
        assertEquals(escaped, config.string("tags"))
        assertEquals("https://a.example/1.mp4", config.string("video_url"))
    }
}
