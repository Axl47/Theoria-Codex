# 0010. Tag spelling is normalized per source dialect and provider quirks are undone at the edge

Status: Accepted

## Context

Persisted tag keys, provider searches and cross-source comparison all depend on how a tag is spelled. Gelbooru-family APIs return HTML-escaped tag names, Pixiv does not use booru underscores or qualifiers, and URL decoding must not apply form semantics.

## Decision

- `TagDialect` of a source never changes, because persisted tag keys depend on it. Every Custom Site is a booru and uses `UNDERSCORE`. An extension source uses the default `SPACED`; its posts carry no tags, so no stored key depends on it ([0293](0293-source-id-is-builtin-custom-site-or-extension.md)).
- `decodeHtmlEntities` decodes in a single pass as HTML does (`&amp;#039;` becomes literal `&#039;`); `normalizeGelbooruToken` decodes entities so escaped API tags compare equal to real names.
- `pixivSearchToken` first trims, drops a leading `-` and collapses whitespace for every token. A token that is all ASCII is then treated as booru-style: underscores become spaces and trailing parenthesized qualifiers are stripped repeatedly (`saber_(fate)` becomes `saber`). A token with any non-ASCII character is passed through with only the shared normalization, so native Japanese tags such as `ラム(リゼロ)` keep their parentheses. This is a heuristic on spelling, not recognition of native tags: an all-ASCII native Pixiv tag ending in parentheses is also stripped.
- A unified search keeps only portable general tags, then asks each enabled adapter that implements `UnifiedQueryTranslatingSourceAdapter` for its own spelling of them. The coordinator names no source: Pixiv's rewrite, which also drops an alternative that repeats an earlier one after translation, lives in its adapter. Danbooru- and Gelbooru-style spelling needs no translation, because unified tags are already written that way.
- `normalizeMatchToken` and `normalizeGelbooruToken` run their whitespace regex only when it could change the string: never for a tag with no `mayBeWhitespace` character, nor for a match token whose only ones are single U+0020 spaces. That test is deliberately wider than either runtime's `\s` (Android's covers Unicode spaces such as U+3000, the JVM's only ASCII), so each runtime keeps its own spelling. Narrowing it changes Android results that a JVM run of the regex cannot show, so a JVM test also holds it to the full Unicode whitespace set. Ranking a saved library normalizes hundreds of thousands of tags, and the regex was most of the wait for the first Save suggestion.
- `withRecoveredPixivTranslations` upgrades old Pixiv posts: the adapter always stored each translation directly after its native tag, so that order recovers the pairs, and standalone translation terms are dropped.
- `decodePercentEncodedUtf8Strict` keeps a literal `+` and returns null for malformed escapes, unpaired surrogates or malformed UTF-8 rather than a replacement character.

## Consequences

Changing a dialect or the entity pass would orphan stored tags. The Pixiv recovery depends on the historical write order and can be removed once no such posts remain.

## Applies to

- `core-domain/src/main/kotlin/com/theoriacodex/domain/tags/SourceTagNormalization.kt`: `TagDialect`, `tagDialect`, `normalizeMatchToken`, `normalizeGelbooruToken`, `isAlreadyCollapsed`, `mayBeWhitespace`, `decodeHtmlEntities`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/tags/PixivTags.kt`: `pixivSearchToken`, `withRecoveredPixivTranslations`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/encoding/StrictPercentDecoding.kt`: `decodePercentEncodedUtf8Strict`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/adapter/SourceAdapter.kt`: `UnifiedQueryTranslatingSourceAdapter`
- `core-sources/src/main/kotlin/com/theoriacodex/sources/pixiv/PixivSourceAdapter.kt`: `translateUnifiedQuery`, `distinctSearchTokens`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/search/SearchCoordinator.kt`: `buildUnifiedQueryOverrides`

## Guarded by

- `core-domain/src/test/kotlin/com/theoriacodex/domain/tags/SourceTagNormalizationTest.kt`: `every built-in source keeps its tag dialect (ADR 0010)`, `custom sources spell tags the booru way (ADR 0004, 0010)`, `the whitespace regex is skipped only when no unicode space would change the tag (ADR 0010)`, `html entities decode once and escaped booru tags match their real names (ADR 0010)`
- `core-data-android/src/sharedTest/kotlin/com/theoriacodex/data/android/TagWhitespaceRuntimeTest.kt`: `skippingTheWhitespaceRegexNeverChangesHowThisRuntimeSpellsATag_adr_0010`
- `core-domain/src/test/kotlin/com/theoriacodex/domain/tags/PixivTagsTest.kt`: `search tokens rewrite booru spellings and keep native tags (ADR 0010)`, `legacy pixiv payloads recover translation pairs from canonical order (ADR 0010)`, `posts that already carry translations or have none are unchanged (ADR 0010)`
- `core-sources/src/test/kotlin/com/theoriacodex/sources/pixiv/PixivTagsAdapterTest.kt`: `a unified query reaches pixiv in its own spelling with repeated tags dropped (ADR 0010)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/SearchCoordinatorTest.kt`: `any adapter that translates unified queries searches its own spelling of the portable tags (ADR 0010)`
- `core-domain/src/test/kotlin/com/theoriacodex/domain/encoding/StrictPercentDecodingTest.kt`: `decodes escaped utf8 and preserves literal plus (ADR 0010)`, `rejects malformed escapes and malformed utf8 (ADR 0010)`, `rejects unpaired utf16 surrogates (ADR 0010)`
