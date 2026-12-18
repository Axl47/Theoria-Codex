package com.theoriacodex.data.storage

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

val RETIRED_STORED_SETTINGS_KEYS = setOf("scenarioPreset", "viewerAutoRotateVideos")

val RETIRED_SETTINGS_KEYS = RETIRED_STORED_SETTINGS_KEYS + "viewerAutomaticTextTranslationEnabled" + "viewerEnabledOcrLanguages"

val RETIRED_STATISTICS_KEYS = setOf("translatedPhraseCount", "translatedSourceCharacterCount")

private val RETIRED_BY_SECTION = mapOf("settings" to RETIRED_SETTINGS_KEYS, "statistics" to RETIRED_STATISTICS_KEYS)

fun JsonObject.withoutRetiredKeys(): JsonObject = JsonObject(
    mapValues { (section, value) -> RETIRED_BY_SECTION[section]?.let { JsonObject(value.jsonObject - it) } ?: value },
)
