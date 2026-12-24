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
    data class SetAnimatedOnly(val enabled: Boolean) : SmartRuleEdit
    data class SetSource(val source: SourceKey?) : SmartRuleEdit
    data class SetLanguage(val language: CodexLanguageFilter) : SmartRuleEdit
    data class SetFullColorOnly(val enabled: Boolean) : SmartRuleEdit
    data class SetLookAlike(val anchor: PostId?) : SmartRuleEdit
}

fun SmartCodexRule.apply(edit: SmartRuleEdit): SmartCodexRule = when (edit) {
    is SmartRuleEdit.AddTag -> if (edit.key in tags) this else copy(tags = tags + edit.key)
    is SmartRuleEdit.RemoveTag -> copy(tags = tags - edit.key)
    is SmartRuleEdit.SetAnimatedOnly -> copy(animatedOnly = edit.enabled)
    is SmartRuleEdit.SetSource -> copy(source = edit.source)
    is SmartRuleEdit.SetLanguage -> copy(language = edit.language)
    is SmartRuleEdit.SetFullColorOnly -> copy(fullColorOnly = edit.enabled)
    is SmartRuleEdit.SetLookAlike -> copy(lookAlike = edit.anchor)
}
