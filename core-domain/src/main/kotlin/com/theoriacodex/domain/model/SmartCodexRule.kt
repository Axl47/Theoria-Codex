package com.theoriacodex.domain.model

enum class CodexLanguageFilter(val tag: String?) {
    ANY(null),
    ENGLISH("english"),
    CHINESE("chinese"),
    JAPANESE("japanese"),
}

data class SmartCodexRule(
    val tags: List<String> = emptyList(),
    val animatedOnly: Boolean = false,
    val source: SourceKey? = null,
    val language: CodexLanguageFilter = CodexLanguageFilter.ANY,
    val fullColorOnly: Boolean = false,
    val lookAlike: PostId? = null,
)

sealed interface SmartRule {
    data class Readable(val rule: SmartCodexRule) : SmartRule
    data class Unreadable(val json: String) : SmartRule
}

sealed interface SmartRuleEdit {
    data class AddTag(val key: String) : SmartRuleEdit
    data class RemoveTag(val key: String) : SmartRuleEdit
    data class SetFilters(
        val animatedOnly: Boolean,
        val source: SourceKey?,
        val language: CodexLanguageFilter,
        val fullColorOnly: Boolean,
    ) : SmartRuleEdit
    data object RemoveLookAlike : SmartRuleEdit
}

fun SmartCodexRule.apply(edit: SmartRuleEdit): SmartCodexRule = when (edit) {
    is SmartRuleEdit.AddTag -> if (edit.key in tags) this else copy(tags = tags + edit.key)
    is SmartRuleEdit.RemoveTag -> copy(tags = tags - edit.key)
    is SmartRuleEdit.SetFilters -> copy(
        animatedOnly = edit.animatedOnly,
        source = edit.source,
        language = edit.language,
        fullColorOnly = edit.fullColorOnly,
    )
    SmartRuleEdit.RemoveLookAlike -> copy(lookAlike = null)
}
