# 0326. A source marks the tags that name a series without changing their type

Status: Accepted

## Context

"Find in Series" appears in a tag's long-press menu only for tags that name a series. Hitomi and nhentai type those tags as `SearchFacet.SERIES`. Danbooru sends its copyright tags as a separate list (`tag_string_copyright`) but they are ordinary tags. Retyping them as `SERIES` would take away what general tags can do: start or join a trail, be saved by long press, teach For You taste, cross sites in unified search, and sit in the info sheet's Tags group. The owner decided (#843) that series and character tags stay ordinary tags and only gain the action.

## Decision

- `PostTaxonomyTerm.namesSeries` marks a tag that names a series. Danbooru, Aibooru and Danbooru-style Custom Sites set it from `tag_string_copyright`; the tag keeps its facet, namespace and value.
- `toSearchTerm()` drops the flag, so search, trails, taste, keys, grouping and saved tags see the same term as before.
- `seriesTitleTerms` alone decides which of a post's tags name a series: facet `SERIES`, the flag, or a tag its source's count answer typed as a series (`typedSeries`), never the value `original`, which Danbooru uses for work with no series.
- A tag chip that offers "Find in Series" opens a menu on long press, so on a chip that could be saved by long press, Save moves into that menu and stays among its accessibility actions.
- Stored posts write the flag only when it is set, so records without it keep their bytes. The merge takes the incoming copy's flag: posts saved before this change gain it when the source returns them again, and a copy without it (a Codex share link, which leaves it out) clears it until then. Backups carry it.
- Gelbooru-family posts carry no tag types, but their tag-count answer does: Gelbooru is a `TypedTagCountLookupSourceAdapter`, whose `fetchTagCountsWithKinds` gives each tag its `TagKind`, `SERIES` for copyright (`3`). The tag store keeps that kind beside the count, and `seriesTitleTerms` takes `SERIES` tags as `typedSeries`. Only the info sheet and Similar (`withKinds`) ask once more for a cached count whose kind is unknown, through the same lookup, 4 s timeout and host hold; For You and sources without typed answers never do. An answer without a type is stored as `GENERAL`, unless a typed answer already said otherwise. The flag older builds stored instead of a kind is ignored, so those tags are asked about once more. A long press during the lookup saves the tag; once its type arrives it opens the menu. An open menu keeps the items it opened with. The autocomplete fallback sends no type, so tags counted that way get no Find.
- Pixiv, Iwara, Paheal and KVS send no work category and never set the flag. Character tags get no flag, since nothing reads one.

## Consequences

A new source that knows which tags name a series sets `namesSeries` and keeps the tag's own type. A feature that needs to know whether a tag names a series asks `seriesTitleTerms`, not the facet.

## Applies to

- `core-domain/src/main/kotlin/com/theoriacodex/domain/model/Post.kt`: `PostTaxonomyTerm`
- `core-sources/src/main/kotlin/com/theoriacodex/sources/danbooru/DanbooruSourceAdapter.kt`: `parsePost`
- `core-data/src/main/kotlin/com/theoriacodex/data/storage/PostStorageRecords.kt`: `PostTaxonomyTermStorageRecord`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/tags/PostEvidence.kt`: `seriesTitleTerms`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/tags/SeriesTitleSearch.kt`: `seriesTitleActions`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/tags/PostTagActionSection.kt`: `PostTagChip`, `rememberPostTagCounts`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/adapter/SourceAdapter.kt`: `TypedTagCountLookupSourceAdapter`
- `core-sources/src/main/kotlin/com/theoriacodex/sources/gelbooru/GelbooruSourceAdapter.kt`: `fetchTagCountsWithKinds`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/tags/TagForkChip.kt`: `TagActionMenu`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/search/TagCountCoordinator.kt`: `enrichCounts`
- `feature-search/src/main/kotlin/com/theoriacodex/app/search/TagSuggestionStore.kt`: `kind`

## Guarded by

- `core-sources/src/test/kotlin/com/theoriacodex/sources/danbooru/DanbooruSourceAdapterTest.kt`: `copyright tags stay ordinary tags and are marked as naming a series (ADR 0326)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/tags/SeriesTitleSearchTest.kt`: `series facets, flagged tags and tags their source types as a series name one, the original placeholder never does (ADR 0326)`, `the series flag never reaches search, trails or taste (ADR 0326)`, `long-pressing an ordinary tag that names a series offers Find in Series and keeps Save (ADR 0326)`, `an ordinary tag the source's count answer types as a series offers Find in Series, and an untyped one does not (ADR 0326)`
- `core-sources/src/test/kotlin/com/theoriacodex/sources/gelbooru/GelbooruSourceAdapterTest.kt`: `a count answer carries the type its site gives each tag, and none for a tag with no type (ADR 0326)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/TagCountCoordinatorTest.kt`: `the tag sheet asks once more for a cached count whose type is unknown, and the answer's type is kept (ADR 0326)`, `a source whose counts carry no type is not asked again for a count it has cached (ADR 0326)`
- `feature-search/src/test/kotlin/com/theoriacodex/app/search/TagSuggestionStoreGoldenTest.kt`: `a count answer's tag kind is saved and read back, and a later suggestion without one keeps it (ADR 0034, 0326)`, `a cache with the old series flag keeps its counts and asks for the kind again (ADR 0034, 0326)`
- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomPayloadGoldenTest.kt`: `a tag that names a series is stored with its flag, and a plain tag without one (ADR 0326)`
