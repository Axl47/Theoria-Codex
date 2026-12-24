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
  state leaves Ready first, the installation's folder is moved aside so a restart cannot find it, then
  `onDeleted` clears the model's rows, then the moved files go (start-up sweeps any left behind). Once
  started, a removal finishes even if its caller is cancelled. A process that dies before the folder moves
  restarts with the model installed and its rows intact, as if no removal began; damaged files are caught
  again by the next load failure. One that dies after the move restarts with the model absent, and start-up
  clears that model's rows (the tagger's and the description vectors alike). That cleanup runs under the store's lock and decides from the folder on disk, so it never runs inside a removal. Commits
  check Ready under their own lock, so a batch finishing after a delete writes nothing. They do not check
  which installation started the batch: rows carry the model id, and every installation of one id holds the
  same pinned bytes, so a batch from an earlier installation writes what the current one would. A load failure
  re-hashes the installed files once per installation: files that no longer match their pins are removed
  along with their rows (Failed, mismatch); files that still match are kept, and the job tries again later with
  its backoff. A check that cannot read the files keeps them and checks again on the next load failure.
- **Failures.** A failure is classified by where it is thrown, not by when. Preparing the input (decoding,
  scaling and normalising a picture, or tokenising a phrase) runs before the model and throws
  `InputUnreadable`: that picture is stored as unreadable and that phrase answers Failed. Any throw inside
  the model run, out-of-memory included, closes the session and is model-wide (`ModelRunFailed`): the pass
  ends with nothing written for that picture, and the job's JobScheduler backoff runs it again later, bounded
  by that backoff and the job's existing charging and idle guards. The trade: a runtime that breaks on a
  picture no longer leaves a permanent unreadable row behind; it costs a later run instead. A picture that
  made every run fail inside the model would block indexing behind it; with fixed-shape inputs the model's
  work does not depend on the picture's content, so this is assumed impossible. Previews that cannot be
  reached are stamped with the shared preview-failure time and are not counted as waiting until it expires.
- **Index.** The charging-only Library job runs the description pass before the tagger's (ADR 0094), through
  the same `PictureIndex` drain, so the Library is searchable without waiting for its tags: with the published files
  on an arm64 emulator a picture takes about 14 ms to describe and 234 ms to tag. Each pass reads a preview itself.
  The second read takes about 4 ms if the preview is still in the image cache; one shared pass would keep both models open at once
  (about 490 MB in use against 330 MB for the tagger alone). It reads stills only (a video's poster), and stores one
  int8 vector per post and model id in `post_description_vectors`, or NULL when the picture cannot be read. At start,
  rows of any other model id are cleared, and all rows go when the model is absent.
- **Ranking.** `DescriptionRanking` scores a post as the z-score of its cosine to the phrase plus
  `TAG_WEIGHT` times the mean confidence of the tagger's stored predictions over every vocabulary tag the phrase
  matches (`PhraseTags`: all of the tag's words appear, with stop words and one plural ending removed from both sides). A post below
  `FLOOR` never shows. Collection and tag filters apply to every eligible post in match order, and then at most
  `shown` posts remain (2% of the searched posts, between 50 and 300). Equal scores keep Library order.
- **UI.** Only when the model is ready does the tag sheet offer the typed text as a description search, by the
  keyboard's Search action or a chip; a blank field's Search action just closes the sheet. The applied phrase replaces the sort chip and hides Save, because a Smart
  Codex rule cannot hold a phrase. Once a result has settled, the header adds how many posts were not searched yet. The phrase lives only
  in the screen's saved state, capped at 300 characters. Applying or clearing a phrase bumps a revision kept beside it, and posts are ranked off the main thread before the feed sees them, and the feed receives only the ranked list, so the Library's own filters and tag options still read the whole Library. While a phrase is ranking, or a replaced phrase has no result yet, the grid shows loading, never the previous cards, the ranked list is kept with the feed's other retained frames (ADR 0106) so a Viewer round trip shows it at once, a post leaving the Library leaves the ranked order at once, and the header shows the Library total ("N posts") instead of a filtered count. A result under a new revision scrolls the list to its top once, only after its ranked list is ready; a restored phrase keeps its revision and its place. A result is dropped as soon as the model stops being ready, and the list says
  the model isn't downloaded.

## Consequences

The app stays whole while the release is unpublished, and publishing it needs no app change. Recall on the
owner's own Library can only be judged on the phone. `FLOOR` and `TAG_WEIGHT` are the two values that phone
check moves. Video frames are not described (stills only), so a video whose poster misleads ranks by its
poster. Pinning a new model id removes the old files and index at start; the person downloads the new model from
Settings again, and until then Library search works without description search.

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
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/PhraseSearch.kt`: `PhraseSearch`, `rememberRankedPosts`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexDetailScreen.kt`: `CodexPostFilter`
- `app/src/main/java/com/theoriacodex/app/settings/PictureTagsEntry.kt`: `ModelGroup`
- `app/src/main/java/com/theoriacodex/app/ui/DescriptionSearchViewModel.kt`: `DescriptionSearchViewModel`

## Guarded by

- `app/src/test/java/com/theoriacodex/app/settings/DescriptionModelUnpublishedTest.kt`: `while the model is unpublished nothing is asked for until a tap, and each tap asks once and says it is not available yet (ADR 0261)`
- `app/src/test/java/com/theoriacodex/app/settings/DescriptionModelUnpublishedTest.kt`: `a phrase restored without the model shows as not downloaded and never reaches the index (ADR 0261)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/PhraseSearchTest.kt`: `without the model the field and list are today's (ADR 0261)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/PhraseSearchTest.kt`: `returning from the Viewer shows the ranked grid on the first frame (ADR 0261, 0106)`, `a restored phrase never shows no matches before the Library loads, and a removed post leaves the order at once (ADR 0261)`, `the cap applies to every filtered match in ranked order, ties keeping Library order (ADR 0261)`, `a new phrase never shows the previous phrase's cards while it ranks (ADR 0261)`, `the header shows the Library total, never 0 of N, until the ranking is ready (ADR 0261)`, `the animated-duration reveal follows the ranked order (ADR 0261)`, `a post saved again under the same phrase shows its new data in its ranked place (ADR 0261)`
- `vision-kit/src/test/kotlin/com/theoriacodex/app/vision/DescriptionRankingTest.kt`: `posts below the floor never show, a matching tag outranks a closer picture, and equal pictures score only by tags (ADR 0261)`
- `vision-kit/src/test/kotlin/com/theoriacodex/app/vision/DescriptionIndexTest.kt`: `a batch finishing after the model was deleted writes nothing, and the rows are gone (ADR 0261)`, `reconcile keeps only the installed model's rows, and none when no model is installed (ADR 0261)`
- `vision-kit/src/test/kotlin/com/theoriacodex/app/vision/PictureTaggerTest.kt`: `installed files that no longer match their pins are removed with the model's rows instead of retried (ADR 0261)`, `a removal ended by process death keeps model and rows before the rename, and start-up removes both after it (ADR 0261)`, `start-up cleanup waits for a removal under way instead of reading readiness inside it (ADR 0261)`
- `vision-kit/src/test/kotlin/com/theoriacodex/app/vision/LibraryVisionBackfillTest.kt`: `a picture the model cannot read is Unanalysable, and a failure inside the model run stores nothing for a later run (ADR 0097, 0261)`
- `vision-kit/src/test/kotlin/com/theoriacodex/app/vision/VisualModelStoreTest.kt`: `files that cannot be read for the check are kept and checked again on the next failure (ADR 0261)`
- `vision-kit/src/test/kotlin/com/theoriacodex/app/vision/ModelHolderTest.kt`: `any failure inside the model run closes it and is model-wide, and the next use opens a fresh one (ADR 0261)`, `an input that cannot be prepared reaches the caller as unreadable and keeps the model open (ADR 0261)`
- `vision-kit/src/test/kotlin/com/theoriacodex/app/vision/PicturePreprocessorTest.kt`: `a transparent picture reads the same whatever was drawn before it (ADR 0261)`
- `app/src/test/java/com/theoriacodex/app/ui/DescriptionSearchViewModelTest.kt`: `a phrase replaced while ranking never shows the old result (ADR 0261)`, `deleting the model while ranking shows not downloaded at once (ADR 0261)`, `applying the same phrase again ranks it again as a new result (ADR 0261)`, `a phrase restored after the process ended ranks again under its old revision, so the list keeps its place (ADR 0261)`, `a ranking that throws shows search failed (ADR 0261)`
- `app/src/androidTest/java/com/theoriacodex/app/vision/DescriptionSearchDeviceTest.kt`: `aDownloadedModelIndexesStillsAndRanksAPhraseOfflineInLibrarySearch_adr_0261`
- Left to prose: recall on real Libraries, which only the owner's phone check can judge, and that the phrase never leaves the screen's saved state.
