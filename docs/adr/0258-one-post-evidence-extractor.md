# 0258. Every feature reads a post's match words from one extractor

Status: Accepted

## Context

For You, the Codex tag chips, Smart Codex rules, save-target relevance, auto-save, triage, Wrapped and the post sheet's tag actions all turn a post into words to match on: its source tags, creator, series, characters and predicted Picture Tags. Each had its own copy of that code, and the copies had drifted: they disagreed on whether supplied tags win over raw ones, how a creator is keyed, and which words count as noise. A Smart Codex rule built from Codex chips would then match differently from what the chips showed.

## Decision

- `core-domain/.../tags/PostEvidence.kt` is the only place that turns a post into match words. Each use reads its own lens there: `libraryEvidence` and `libraryPictureEvidence` for Codex chips and Smart rules, `providedTags` for supplied-over-raw tags, `tasteTags` and `tasteTaxonomy` for For You, `PredictedTagIndex.evidence` for picture tags as weights, `autoSaveTags` for auto-save, and `postTagTerms` for the post sheet.
- A lens may differ from another on purpose (auto-save keeps each source's own spelling, For You drops image-text and file tags), but the difference lives in the lens, never in the caller.
- A creator is keyed by `creator:<follow key>`, using the primary member of an alias group. A creator with no id, query or link is keyed by its source and normalized name, so two such creators with different names stay apart.
- A translated tag counts once, as the source's own tag (`nativeTagsByTranslation`): triage hides and For You scores the native tag, which searches can exclude.
- Pin tests hold For You's learned and scored words, post tag terms and auto-save spelling on a mixed Library.

## Consequences

A new feature that matches posts picks a lens or adds one beside the others, and a fix to tag handling reaches every feature that reads that lens. Changing a lens changes every caller of it, which the pin tests make visible.

## Applies to

- `core-domain/src/main/kotlin/com/theoriacodex/domain/tags/PostEvidence.kt`: `libraryEvidence`, `libraryPictureEvidence`, `providedTags`, `nativeTagsByTranslation`, `tasteTags`, `tasteTaxonomy`, `evidence`, `autoSaveTags`, `postTagTerms`
- `app-logic/src/main/kotlin/com/theoriacodex/app/recommend/TagAffinity.kt`: `providedTags`, `evidence`
- `app-logic/src/main/kotlin/com/theoriacodex/app/recommend/TrainingTags.kt`: `tasteTags`, `tasteTaxonomy`
- `app-logic/src/main/kotlin/com/theoriacodex/app/codex/CodexSaveRelevance.kt`: `providedTags`
- `app-logic/src/main/kotlin/com/theoriacodex/app/triage/TriageRules.kt`: `providedTags`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/CodexLikesPolicy.kt`: `autoSaveTags`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexSearchSourceOptions.kt`: `autoSaveTags`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexTagFilter.kt`: `libraryEvidence`, `libraryPictureEvidence`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexCreatorKeys.kt`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/tags/PostTagActionTerms.kt`: `postTagTerms`

## Guarded by

- `app-logic/src/test/kotlin/com/theoriacodex/app/recommend/ForYouEvidencePinTest.kt`: `For You learns and scores the same words from a mixed Library (ADR 0258)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/tags/PostActionTermsPinTest.kt`: `post tag terms and their groups keep their words and order (ADR 0258)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/AutoSaveMatchingPinTest.kt`: `auto-save keeps each source's own tag spelling rules (ADR 0258)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/CodexCreatorKeysTest.kt`: `linked creators collapse to one chip named after the primary and match every linked profile (ADR 0258)`, `creators without a profile stay apart by name within their source (ADR 0258)`
- Left to prose: that no new feature grows its own copy of the extraction; review catches that, since no check can tell a new extractor from ordinary tag code.
