# 0261. Search the Library by a described phrase with an optional on-device CLIP model

Status: Accepted

## Context

Library search (ADR 0244) finds posts by source tags, creator names and the tagger's confident predicted tags. It
cannot find a picture by what it shows when no tag spells it. A CLIP-style model maps pictures and phrases into
one space, so a phrase can rank pictures. The app already runs one optional picture model (the WD tagger, ADR
0097) downloaded from a pinned prerelease. A second one doubles the ways a model can be missing, damaged,
unpublished or replaced, and the description model ships before its release is published.

Measured on public photo and illustration sets (int8 towers, vectors quantized as stored): OpenCLIP ViT-B/32
LAION-2B gave the best recall of the candidates that fit a phone. Adding the tagger's matching tags lifted
illustration ranking (mean average precision 0.50 → 0.55 at weight 3). A cosine floor of 0.20 kept nonsense
phrases to under 2% of either set. On the emulator, ranking 20,000 stored vectors adds about 0.3–0.7 s warm to a
search, about half of it reading and scoring the vectors.

## Decision

- **Model and store.** `VisualModelSpec.clipB32Description` pins three files (BPE merges, image tower, text
  tower) by size and SHA-256 under the `models-description-1` prerelease. The release must never be edited, only
  replaced by a new N. A 404 on the first file means the release is not published (`ModelFailure.MISSING`):
  Settings says "Not available yet." with Check again. Nothing is requested until a tap, each tap makes one
  request, and nothing is retried or reported to Diagnostics. Any other failure is "Download failed.".
- **Shared lifecycle.** Both models share `VisualModelStore`. Delete and reject run under the store's lock:
  state leaves Ready first, then `onDeleted` clears the model's rows, then the files go. Commits check Ready
  under their own lock, so a batch finishing after a delete writes nothing. A load failure re-hashes the
  installed files once per installation: files that no longer match their pins are removed along with their
  rows (Failed, mismatch); files that still match are kept, and the pass ends.
- **Index.** The charging-only Library job runs the description pass after the tagger's (ADR 0094), through
  the same `PictureIndex` drain. It reads stills only (a video's poster), and stores one int8 vector per post
  and model id in `post_description_vectors`, or NULL when the picture cannot be read. At start, rows of any
  other model id are cleared, and all rows go when the model is absent.
- **Ranking.** `DescriptionRanking` scores a post as the z-score of its cosine to the phrase plus
  `TAG_WEIGHT` times the mean confidence of the tagger's stored predictions over every vocabulary tag the phrase
  matches (`PhraseTags`: all of the tag's words appear, ignoring stop words and a plural s). A post below
  `FLOOR` never shows. Collection and tag filters apply to every eligible post in match order, and then at most
  `shown` posts remain (2% of the searched posts, between 50 and 300). Equal scores keep Library order.
- **UI.** Only when the model is ready does the tag sheet offer the typed text as a description search, by the
  keyboard's Search action or a chip. The applied phrase replaces the sort chip and hides Save, because a Smart
  Codex rule cannot hold a phrase. The header adds how many posts were not searched yet. The phrase lives only
  in the screen's saved state. A result is dropped as soon as the model stops being ready, and the list says
  the model isn't downloaded.

## Consequences

The app stays whole while the release is unpublished, and publishing it needs no app change. Recall on the
owner's own Library can only be judged on the phone. `FLOOR` and `TAG_WEIGHT` are the two values that phone
check moves. Video frames are not described (stills only), so a video whose poster misleads ranks by its
poster. Pinning a new model id removes the old files and index at start and re-indexes while charging.

## Applies to

- `vision-kit/src/main/kotlin/com/theoriacodex/app/vision/VisualModelStore.kt`: `VisualModelSpec`, `clipB32Description`, `ModelFailure`, `intact`
- `vision-kit/src/main/kotlin/com/theoriacodex/app/vision/DescriptionIndex.kt`: `DescriptionIndex`, `reconcile`
- `vision-kit/src/main/kotlin/com/theoriacodex/app/vision/DescriptionRanking.kt`: `DescriptionRanking`, `FLOOR`, `TAG_WEIGHT`
- `vision-kit/src/main/kotlin/com/theoriacodex/app/vision/LibraryDescriptionSearch.kt`: `LibraryDescriptionSearch`
- `vision-kit/src/main/kotlin/com/theoriacodex/app/vision/ClipTokenizer.kt`: `ClipTokenizer`
- `vision-kit/src/main/kotlin/com/theoriacodex/app/vision/PictureIndex.kt`: `PictureIndex`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/tags/PhraseTags.kt`: `PhraseTags`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/vision/DescriptionSearch.kt`: `DescriptionSearch`, `PhraseRank`
- `core-data-android/src/main/kotlin/com/theoriacodex/data/android/room/RoomDescriptionVectorRepository.kt`: `RoomDescriptionVectorRepository`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/PhraseSearch.kt`: `PhraseSearch`, `PhraseOrder`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexDetailScreen.kt`: `CodexPostFilter`
- `app/src/main/java/com/theoriacodex/app/settings/PictureTagsEntry.kt`: `ModelGroup`
- `app/src/main/java/com/theoriacodex/app/ui/DescriptionSearchViewModel.kt`: `DescriptionSearchViewModel`

## Guarded by

- `app/src/test/java/com/theoriacodex/app/settings/DescriptionModelUnpublishedTest.kt`: `while the model is unpublished nothing is asked for until a tap, and each tap asks once and says it is not available yet (ADR 0261)`
- `app/src/test/java/com/theoriacodex/app/settings/DescriptionModelUnpublishedTest.kt`: `a phrase restored without the model shows as not downloaded and never reaches the index (ADR 0261)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/PhraseSearchTest.kt`: `without the model the field and list are today's (ADR 0261)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/PhraseSearchTest.kt`: `filters apply to every match in match order before the cap, ties keeping Library order (ADR 0261)`
- `vision-kit/src/test/kotlin/com/theoriacodex/app/vision/DescriptionRankingTest.kt`: `posts below the floor never show, a matching tag outranks a closer picture, and equal pictures score only by tags (ADR 0261)`
- `vision-kit/src/test/kotlin/com/theoriacodex/app/vision/DescriptionIndexTest.kt`: `a batch finishing after the model was deleted writes nothing, and the rows are gone (ADR 0261)`
- `vision-kit/src/test/kotlin/com/theoriacodex/app/vision/PictureTaggerTest.kt`: `installed files that no longer match their pins are removed with the model's rows instead of retried (ADR 0261)`
- `app/src/androidTest/java/com/theoriacodex/app/vision/DescriptionSearchDeviceTest.kt`: `aDownloadedModelIndexesStillsAndRanksAPhraseOfflineInLibrarySearch_adr_0261`
- Left to prose: recall on real Libraries, which only the owner's phone check can judge, and that the phrase never leaves the screen's saved state.
