# 0089. Hidden tags match within their own vocabulary, hidden creators by account, and the picture tagger judges only sparsely tagged posts

Status: Accepted

## Context
Hidden tags must not hide posts from sources whose vocabulary differs, and the picture tagger is weaker evidence than a richly tagged provider's tags. Many sources (Pixiv, Iwara, the video sites) name a creator who is no tag, so a hidden tag cannot stand for one.

## Decision
- `hiddenBy` meets a post's tags with hidden tags written in its vocabulary: its source's and, for booru vocabulary, every booru source's, compared with `crossSourceTagKey`. A provider tag always counts, and a Hitomi post's own tags meet only Hitomi's hidden tags, so booru hidden tags leave them alone.
- A tag predicted with HIDE confidence is in Danbooru's vocabulary and counts only when `needsPictureCheck`, matched against booru vocabulary whatever the post's source, so a confident prediction on a sparsely tagged Hitomi post can match booru hidden tags: the provider gave fewer than `WELL_TAGGED` (10; booru posts carry about 25) tags in Danbooru's words. Tags outside the tagger's vocabulary do not count, and until the vocabulary is known every post counts as sparsely tagged, so nothing slips through while it loads.
- `hideCandidates` offers the tags the profile shows least interest in first, never universal tags (hiding one would hide nearly everything); among equals a content tag comes before artist, character, series, group, type, language, meta, rating or image-text tags.
- `hideTargets` offers up to three tags, then the post's creators in the order the source credits them: its creator profiles, else its author name. A post by several artists offers the first two not hidden yet, one place each under their own name, so the choice says who it hides. Linked accounts share a place, and a tag that is the creator's name gives way to the creator. On a source that credits no artist the creator is the poster. A creator is not offered on their own feed (`TriageFeed.ofCreator`) or in a search that names them, like a tag being searched: hiding them there would page through all they ever posted to show nothing. A plain downward swipe still takes the first tag, and a creator only when there is no tag to offer.
- A hidden creator is stored per profile as its profile (`hiddenCreatorsByProfile`), told apart by `identityKey`: the account where the source gives one, else the name on that source. `HideRules` resolves linked creators ([0251](0251-linked-creators-are-local-aliases.md)) when it is read, so linking or unlinking later changes what is hidden without rewriting the list. A post is hidden when any creator it credits is.
- A booru artist is also a tag (`HideRules.artistTags`), so hiding one hides every booru post carrying that tag and the lanes that tag leads on their own source, as hiding the tag did. Pixiv shares booru vocabulary, but its creators are account ids, never tags. Artist tags are never matched against predicted tags, so a hidden creator alone starts no picture checks.
- Hidden, in Filters, lists hidden creators first, one entry per linked group, marked Creator; unhiding an entry unhides every account of it that was hidden.
- `swipeDirection` picks the axis by travel plus speed (`VELOCITY_REACH_SECONDS` per px/s), commits at a distance or fling, and a fling against the pull cancels.

## Consequences
New sources need a vocabulary decision before their hidden tags cross-match.

## Applies to
- `app-logic/src/main/kotlin/com/theoriacodex/app/triage/TriageRules.kt`: `hiddenBy`, `needsPictureCheck`, `WELL_TAGGED`, `hideCandidates`, `swipeDirection`
- `app-logic/src/main/kotlin/com/theoriacodex/app/triage/HideRules.kt`: `HideRules`, `HideTarget`, `hideTargets`, `hideRules`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/recommendation/CrossSourceTags.kt`: `artistTag`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/CreatorFollowsRepository.kt`: `identityKey`
- `feature-discover/src/main/kotlin/com/theoriacodex/app/recommend/HiddenTagsSheet.kt`: `hiddenEntries`

## Guarded by

- `app-logic/src/test/kotlin/com/theoriacodex/app/triage/TriageRulesTest.kt`: `a provider tag meets the hidden tags written in its vocabulary (ADR 0089)`, `a predicted tag hides a sparsely tagged post when confident enough, through any booru source's hidden tags (ADR 0089)`, `a sparse Hitomi post's predicted tag meets the hidden tags of every booru source (ADR 0089)`, `a post its provider tagged well is left to its own tags, whatever its picture shows (ADR 0089)`, `hide candidates start with the tags the Likes carry least, in the post's order among equals (ADR 0089)`, `among equals a content tag beats artist, character, series, group, type, language, meta and rating tags (ADR 0089)`, `among equals text on the image comes after content, even where the source gives no tag types (ADR 0089)`, `a universal tag is never offered, however little it is liked (ADR 0089)`, `a drag commits in the direction of its axis once it passes the distance (ADR 0089)`, `a short slow drag springs back (ADR 0089)`, `a fling commits a short drag (ADR 0089)`, `a fling against the pull cancels it (ADR 0089)`, `a diagonal drag follows the axis it travelled further on (ADR 0089)`, `a fast flick picks its axis by speed as well as travel (ADR 0089)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/triage/HideRulesTest.kt`: `the creator is offered after three tags, whether a profile, an uploader or only a name (ADR 0089)`, `a post by several artists offers the first two not hidden, linked accounts once (ADR 0089)`, `a creator's own feed and a search for them do not offer them, a Mix that opens on their cards does (ADR 0089)`, `an artist who is also a tag is offered once, as the artist (ADR 0089)`, `a hidden creator hides by account, through links and only on its own site when all it has is a name (ADR 0089)`, `a hidden booru artist hides every booru post tagged with them, and no other creator reads as a tag (ADR 0089)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/triage/TriageDeckTest.kt`: `hiding a creator passes over later cards from every linked account, and undo brings them back (ADR 0089)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/recommend/ForYouLaneControlsTest.kt`: `hiding a creator takes their cards out of every lane and keeps the lanes, the plan and Undo (ADR 0089)`, `hiding a booru artist takes the lane of their tag until they are unhidden (ADR 0089)`, `only a creator's trail tells its deck that every card is theirs (ADR 0089)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/recommend/HiddenEntriesTest.kt`: `linked accounts are one entry that unhides every one of them and hides them again (ADR 0089)`
