package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.DurableJson
import com.theoriacodex.data.storage.withoutRetiredKeys
import com.theoriacodex.domain.model.Codex
import com.theoriacodex.domain.model.CodexAutomaticTag
import com.theoriacodex.domain.model.CodexItem
import com.theoriacodex.domain.model.CodexLanguageFilter
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SmartCodexRule
import com.theoriacodex.domain.model.SmartRule
import com.theoriacodex.domain.model.SourceKey
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartCodexBackupTest {
    private val codec = ProfileBackupCodec()
    private val rule = SmartCodexRule(
        tags = listOf("cat"), animatedOnly = true, source = SourceKey.PIXIV,
        language = CodexLanguageFilter.ENGLISH, fullColorOnly = true, lookAlike = PostId(SourceKey.GELBOORU, "42"),
    )

    @Test fun `a v9 backup holding a Smart Codex decodes to it and round trips (ADR 0034)`() {
        val golden = golden("backup-v9-smart-codices.json")
        val expected = smartBackup()
        assertEquals(expected, codec.decode(golden))
        assertEquals(DurableJson.parseToJsonElement(golden.decodeToString()).jsonObject.withoutRetiredKeys(), DurableJson.parseToJsonElement(codec.encode(expected).decodeToString()))
    }

    @Test fun `only a backup holding a Smart Codex is written as version 9`() {
        assertEquals(9, version(smartBackup()))
        assertEquals(2, version(goldenBackup()))
    }

    @Test fun `an unreadable rule is written back unchanged and stays unreadable`() {
        val raws = listOf("{broken", """{"tags":["cat"],"unknown":1}""", "[]", "\"text\"")
        raws.forEach { raw ->
            val backup = smartBackup(SmartRule.Unreadable(raw))
            val decoded = codec.decode(codec.encode(backup))
            val stored = decoded.library.codices.single { ProfileLibraryIds.isSmartCodex(it.codexId) }.smartRule
            assertEquals(raw, SmartRuleCodec.stored(checkNotNull(stored)))
            assertTrue(raw, stored is SmartRule.Unreadable)
        }
    }

    @Test fun `a smartRule key below version 9 is refused`() {
        val older = rewrite { it.with("version", JsonPrimitive(8)) }
        assertEquals("Invalid backup field: smartRule", runCatching { codec.decode(older) }.exceptionOrNull()?.message)
    }

    @Test fun `a Smart id needs a rule and a rule needs a Smart id`() {
        val smart = smartBackup().library.codices.last()
        val withoutRule = smartBackup().let { it.copy(library = it.library.copy(codices = it.library.codices.dropLast(1) + smart.copy(smartRule = null))) }
        val ruleOnPlain = smartBackup().let {
            it.copy(library = it.library.copy(codices = it.library.codices.dropLast(1) + smart.copy(codexId = "plain", smartRule = SmartRule.Readable(rule))))
        }
        listOf(withoutRule, ruleOnPlain).forEach { assertTrue(runCatching { codec.encode(it) }.exceptionOrNull() is IllegalArgumentException) }
        val strippedDocument = rewrite { root -> root.withLibrary { library -> library.withCodices { codices -> codices.map { JsonObject(it - "smartRule") } } } }
        assertTrue(runCatching { codec.decode(strippedDocument) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun `a Smart Codex takes neither automatic tags nor items (ADR 0257)`() {
        val backup = smartBackup()
        val smart = backup.library.codices.last()
        val tagged = backup.copy(library = backup.library.copy(
            codices = backup.library.codices.dropLast(1) + smart.copy(automaticTags = listOf(CodexAutomaticTag(SourceKey.PIXIV, "cat"))),
        ))
        val itemised = backup.copy(library = backup.library.copy(
            items = backup.library.items + CodexItem(smart.codexId, backup.library.posts.first().id, 9L),
        ))
        listOf(tagged, itemised).forEach { assertTrue(runCatching { codec.encode(it) }.exceptionOrNull() is IllegalArgumentException) }
    }

    private fun smartBackup(stored: SmartRule = SmartRule.Readable(rule)): ProfileBackup {
        val base = goldenBackup()
        val smart = Codex(ProfileLibraryIds.smartCodex("profile-main", "0b1c"), "Smart", 7L, smartRule = stored)
        return base.copy(library = base.library.copy(codices = base.library.codices + smart))
    }

    private fun version(backup: ProfileBackup): Int =
        DurableJson.parseToJsonElement(codec.encode(backup).decodeToString()).jsonObject.getValue("version").jsonPrimitive.int

    private fun rewrite(change: (JsonObject) -> JsonObject): ByteArray =
        change(DurableJson.parseToJsonElement(codec.encode(smartBackup()).decodeToString()).jsonObject).toString().toByteArray()

    private fun JsonObject.with(key: String, value: JsonElement) = JsonObject(this + (key to value))

    private fun JsonObject.withLibrary(change: (JsonObject) -> JsonObject) = with("library", change(getValue("library").jsonObject))

    private fun JsonObject.withCodices(change: (List<JsonObject>) -> List<JsonObject>) =
        with("codices", buildJsonArray { change(getValue("codices").jsonArray.map { it.jsonObject }).forEach { add(it) } })

    private fun golden(name: String): ByteArray =
        checkNotNull(javaClass.classLoader.getResource("golden/backup/$name")) { "Missing golden $name" }.readBytes()
}
