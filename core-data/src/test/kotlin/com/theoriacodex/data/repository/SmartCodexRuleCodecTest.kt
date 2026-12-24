package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.assertStoredFormat
import com.theoriacodex.domain.model.CodexLanguageFilter
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SmartCodexRule
import com.theoriacodex.domain.model.SmartRule
import com.theoriacodex.domain.model.SmartRuleEdit
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.apply
import org.junit.Assert.assertEquals
import org.junit.Test

class SmartCodexRuleCodecTest {
    private val full = SmartCodexRule(
        tags = listOf("cat", "creator:pixiv-3"),
        animatedOnly = true,
        source = SourceKey.PIXIV,
        language = CodexLanguageFilter.ENGLISH,
        fullColorOnly = true,
        lookAlike = PostId(SourceKey.GELBOORU, "42"),
    )

    @Test fun `a rule is stored as the bytes of its golden and reads back (ADR 0034)`() {
        val golden = golden("rule-full.json")
        assertEquals(golden, SmartRuleCodec.encode(full))
        assertEquals(SmartRule.Readable(full), SmartRuleCodec.decode(golden))
        assertStoredFormat(
            SmartCodexRuleRecord.serializer(), golden to SmartCodexRuleRecord.fromDomain(full), json = SmartRuleJson,
        )
    }

    @Test fun `an empty rule keeps its required fields and leaves out the optional ones`() {
        val stored = SmartRuleCodec.encode(SmartCodexRule())
        assertEquals("""{"tags":[],"animatedOnly":false,"language":"ANY","fullColorOnly":false}""", stored)
        assertEquals(SmartRule.Readable(SmartCodexRule()), SmartRuleCodec.decode(stored))
    }

    @Test fun `anything this build did not write stays unreadable instead of widening the rule (ADR 0257)`() {
        val base = golden("rule-full.json")
        val unreadable = listOf(
            "{broken",
            "[]",
            "",
            "null",
            "$base trailing",
            base.replace("\"animatedOnly\":true", "\"animatedOnly\":true,\"extra\":1"),
            base.replace("\"ENGLISH\"", "\"KLINGON\""),
            base.replace("\"ENGLISH\"", "\"english\""),
            base.replace("\"PIXIV\"", "\"not a source\""),
            base.replace("\"PIXIV\"", "\"pixiv\""),
            base.replace("\"GELBOORU\"", "\"nowhere\""),
            base.replace("\"id\":\"42\"", "\"id\":\"\""),
            base.replace("\"tags\":[\"cat\",\"creator:pixiv-3\"]", "\"tags\":null"),
            base.replace("\"language\":\"ENGLISH\"", "\"language\":null"),
            base.replace("\"animatedOnly\":true", "\"animatedOnly\":\"true\""),
            base.replace("\"fullColorOnly\":true", "\"fullColorOnly\":null"),
            base.replace("\"tags\":[\"cat\",\"creator:pixiv-3\"],", ""),
            base.replace("\"language\":\"ENGLISH\",", ""),
            base.replace("\"lookAlike\":{\"source\":\"GELBOORU\",\"id\":\"42\"}", "\"lookAlike\":{\"source\":\"GELBOORU\"}"),
        )
        unreadable.forEach { raw -> assertEquals(raw, SmartRule.Unreadable(raw), SmartRuleCodec.decode(raw)) }
    }

    @Test fun `an optional source or anchor may be null`() {
        val raw = """{"tags":[],"animatedOnly":false,"source":null,"language":"ANY","fullColorOnly":false,"lookAlike":null}"""
        assertEquals(SmartRule.Readable(SmartCodexRule()), SmartRuleCodec.decode(raw))
    }

    @Test fun `edits change one field and leave the rest`() {
        val rule = SmartCodexRule(tags = listOf("cat"), lookAlike = PostId(SourceKey.PIXIV, "7"))
        assertEquals(listOf("cat", "dog"), rule.apply(SmartRuleEdit.AddTag("dog")).tags)
        assertEquals(rule, rule.apply(SmartRuleEdit.AddTag("cat")))
        assertEquals(emptyList<String>(), rule.apply(SmartRuleEdit.RemoveTag("cat")).tags)
        assertEquals(null, rule.apply(SmartRuleEdit.SetLookAlike(null)).lookAlike)
        val filtered = listOf(
            SmartRuleEdit.SetAnimatedOnly(true), SmartRuleEdit.SetSource(SourceKey.PIXIV),
            SmartRuleEdit.SetLanguage(CodexLanguageFilter.JAPANESE), SmartRuleEdit.SetFullColorOnly(true),
        ).fold(rule, SmartCodexRule::apply)
        assertEquals(rule.copy(animatedOnly = true, source = SourceKey.PIXIV, language = CodexLanguageFilter.JAPANESE, fullColorOnly = true), filtered)
    }

    private fun golden(name: String): String =
        checkNotNull(javaClass.classLoader.getResource("golden/smart-codex-rule/$name")) { "Missing golden $name" }.readText()
}
