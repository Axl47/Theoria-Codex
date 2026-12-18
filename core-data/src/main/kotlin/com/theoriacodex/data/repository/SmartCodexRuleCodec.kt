package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.CodexLanguageFilter
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SmartCodexRule
import com.theoriacodex.domain.model.SmartRule
import com.theoriacodex.domain.model.SourceKey
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.serializer

@OptIn(ExperimentalSerializationApi::class)
@Suppress("StoredJsonUsesDurableJsonRule")
internal val SmartRuleJson: Json = Json {
    ignoreUnknownKeys = false
    encodeDefaults = true
    explicitNulls = false
    coerceInputValues = false
    isLenient = false
}

@Serializable
internal data class SmartCodexRuleRecord(
    @SerialName("tags") val tags: List<String>,
    @SerialName("animatedOnly") val animatedOnly: Boolean,
    @SerialName("source") val source: String? = null,
    @SerialName("language") val language: String,
    @SerialName("fullColorOnly") val fullColorOnly: Boolean,
    @SerialName("lookAlike") val lookAlike: SmartLookAlikeRecord? = null,
) {
    fun toDomainOrNull(): SmartCodexRule? {
        val language = CodexLanguageFilter.entries.firstOrNull { it.name == language } ?: return null
        val source = source?.let(::canonicalSource)
        if (this.source != null && source == null) return null
        val lookAlike = lookAlike?.toDomainOrNull()
        if (this.lookAlike != null && lookAlike == null) return null
        return SmartCodexRule(tags, animatedOnly, source, language, fullColorOnly, lookAlike)
    }

    companion object {
        fun fromDomain(rule: SmartCodexRule) = SmartCodexRuleRecord(
            tags = rule.tags,
            animatedOnly = rule.animatedOnly,
            source = rule.source?.id,
            language = rule.language.name,
            fullColorOnly = rule.fullColorOnly,
            lookAlike = rule.lookAlike?.let { SmartLookAlikeRecord(it.source.id, it.sourcePostId) },
        )
    }
}

@Serializable
internal data class SmartLookAlikeRecord(
    @SerialName("source") val source: String,
    @SerialName("id") val id: String,
) {
    fun toDomainOrNull(): PostId? = canonicalSource(source)?.takeIf { id.isNotBlank() }?.let { PostId(it, id) }
}

private fun canonicalSource(raw: String): SourceKey? = SourceKey.parse(raw)?.takeIf { it.id == raw }

private fun JsonElement.withoutNulls(): JsonElement =
    if (this is JsonObject) JsonObject(filterValues { it !is JsonNull }) else this

object SmartRuleCodec {
    fun encode(rule: SmartCodexRule): String =
        SmartRuleJson.encodeToString(serializer<SmartCodexRuleRecord>(), SmartCodexRuleRecord.fromDomain(rule))

    fun encodeElement(rule: SmartCodexRule): JsonElement =
        SmartRuleJson.parseToJsonElement(encode(rule))

    fun decode(raw: String): SmartRule {
        val rule = try {
            val written = SmartRuleJson.parseToJsonElement(raw)
            val rule = SmartRuleJson.decodeFromJsonElement(serializer<SmartCodexRuleRecord>(), written).toDomainOrNull()
            rule?.takeIf { written.withoutNulls() == encodeElement(it) }
        } catch (_: IllegalArgumentException) {
            null
        }
        return rule?.let(SmartRule::Readable) ?: SmartRule.Unreadable(raw)
    }

    fun decodeElement(element: JsonElement): SmartRule = when {
        element is JsonObject -> decode(element.toString())
        element is JsonPrimitive && element.isString -> SmartRule.Unreadable(element.content)
        else -> SmartRule.Unreadable(element.toString())
    }

    fun stored(rule: SmartRule): String = when (rule) {
        is SmartRule.Readable -> encode(rule.rule)
        is SmartRule.Unreadable -> rule.json
    }

    fun element(rule: SmartRule): JsonElement = when (rule) {
        is SmartRule.Readable -> encodeElement(rule.rule)
        is SmartRule.Unreadable -> runCatching { SmartRuleJson.parseToJsonElement(rule.json) }
            .getOrNull()?.takeIf { it is JsonObject } ?: JsonPrimitive(rule.json)
    }
}
