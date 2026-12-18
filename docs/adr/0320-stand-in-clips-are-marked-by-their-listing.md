# 0320. A stand-in clip is marked by the listing that lists it

Status: Accepted

## Context

Some listings show a short preview clip where the post's video will be until its detail lookup returns the real file (a stand-in). The Viewer's stand-in hold and the touch-down warm-up skip ([0229](0229-video-start-warm-up-tail-and-stand-in-hold.md)) recognised one by a convention: no `full`, one remote video in `media`, and a source whose adapter declares links that expire or that omits pages ([0105](0105-feed-media-delivery.md)). A source that lists a clip without declaring either was silently missed, which the cross-source parity rule in `AGENTS.md` forbids: decide from what the post's media offers.

## Decision

- `ImageRef.isStandIn` says a ref is a listing's stand-in for the real file. The adapter that lists the clip sets it (today only the KVS search card, `KvsVideoSourceAdapter.searchPost`); a detail lookup returns unmarked media.
- The mark is read only on `post.media`; preview and full refs never carry it in a row. Readers decide from the mark alone: `Post.listsStandIn` (any marked media ref) and `ImageRef.isStandInVideo` (a marked remote video, for the hold, so a clip that gained a saved copy is not held), the Viewer's hold (`rememberStandInClipHold` reads the ref it is about to bind), the touch-down warm-up, `requiresLazyMediaResolution` (a marked clip always needs the lookup, whatever its source declares), and a download picked from the Viewer, which looks the post up and saves the real file instead of the clip.
- Readers that ignore the mark on purpose: feed card autoplay (`postMotion`, `postPlaybackMediaCandidate`), where playing the clip is the point; picture tagging's frame sampling (`AppPictures.plays`), which samples the clip of a saved listing row; offline saves (`OfflineMediaAcquisition`), which always look the post up first; `postMediaIsPreviewStandIn`, a different idea (the preview image standing in for a post with no media). Neighbour prefetch and `Post.fileUrls` still include marked clips; skipping them is follow-up work.
- The mark is stored: `ImageRefStorageRecord.isStandIn`, written only when true ([0038](0038-stored-record-compatibility.md)), so a listing post saved from a card or into Recents keeps its hold when it is opened later from the Library. Backups, offline manifests and the cached first page reuse the same record and carry it, and Codex share files carry it the same way (`CodexShareImageRef.isStandIn`).
- A sparse save of a listing never puts its stand-in over media the stored post already has from a detail lookup (`mergeSparsePost` keeps the whole stored media list when the stored post has `full` and the incoming one lists any stand-in), and a resolved post with `full` replaces a stored stand-in's media whole, even an empty list, so no clip or its fallback addresses survive next to the real file, in either merge direction (`upsert`, `restore`); that assumes a listing marks all of a post's media or none, as every source does today, and a listing that mixed real pages with clips would lose its real pages to that rule. Share files carry the mark only on `media`; a mark on their preview or full is dropped on import. The known limit is that rule's shape: a detail lookup that left `full` empty would still be overwritten by a listing's clip; no source does that today. A guard keyed on the mark instead (keep stored media that holds an unmarked address) would lift that limit but stop a re-listed old unmarked row from picking up the mark, so the `full` guard stays while old rows are not migrated. Within a ref, the mark belongs to its URL: a ref without the mark keeps a stored mark only when it names the same clip or no address, so an old backup or share file cannot unmark a stored clip.
- Rows saved before this record carry no mark and are not upgraded: no Room migration and no decode-time inference. Facts behind that choice, checked 2026-12-18: such rows come from liking or adding a KVS card from a feed and from every Viewer open recorded in Recents, so they are common for anyone who watches KVS sources. Without the mark, the first open of such a row from the Library or Recents warms the clip it will throw away, plays the clip until the lookup returns and then rebinds on the real video (the behaviour before 0229); the lookup's result is then written back over the row (`persistResolvedPost`, `updatePost`), so each old row misses the hold once. Before this record, re-listing a resolved row could also overwrite its media with the clip, leaving `full` real and `media` an unmarked clip, and importing a share file or backup written before this record can still do the same, since its clip carries no mark; the merge guard keeps such rows as they are, and they heal the same way, by their first lookup. Inferring the mark while decoding cannot be scoped to old rows, because an unmarked new row looks the same, and the shape alone (no `full`, one remote video) would mark any future source that lists its real video that way; scoping it to the sources that list stand-ins today would name sources in shared code. A one-time miss per old row does not justify either.

## Consequences

A new source or Custom Site family that lists a preview clip gets the hold, the warm-up skip, the lookup and the right download by marking the clip, with no list to update. A source that lists a clip without marking it plays the clip and rebinds, as every source did before 0229. `authoritativeDurationProbeRef` still trusts only `full`, and `fileComesFromDetails` (no `full` and a video post) is a separate convention about where the file comes from, not about stand-ins; neither changed.

## Applies to

- `core-domain/src/main/kotlin/com/theoriacodex/domain/model/Post.kt`: `ImageRef.isStandIn`, `listsStandIn`
- `core-data/src/main/kotlin/com/theoriacodex/data/storage/PostStorageRecords.kt`: `ImageRefStorageRecord.isStandIn`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/PostMergePolicy.kt`: `mergeSparsePost`, `mergeImageRef`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexShareModels.kt`: `CodexShareImageRef.isStandIn`
- `core-sources/src/main/kotlin/com/theoriacodex/sources/rule34/KvsVideoSourceAdapter.kt`: `searchPost`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/LazyMediaResolution.kt`: `isStandInVideo`, `requiresLazyMediaResolution`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/ViewerOpenWarmup.kt`: `onPress`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/PostDownloads.kt`: `AndroidPostDownloadBackend.prepare`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerMediaContent.kt`: `rememberStandInClipHold`

## Guarded by

- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/StandInClipHoldTest.kt`: `a clip its listing marks as a stand-in is held whatever its source declares (ADR 0320)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/StandInClipHoldTest.kt`: `a lone video with no full file is not a stand-in unless its listing says so (ADR 0320)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/LazyMediaResolutionTest.kt`: `a listing's stand-in clip resolves whatever its source, and only a clip it marks is one (ADR 0320)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/PostDownloadsTest.kt`: `saving a stand-in clip from the Viewer looks the post up and saves its real video (ADR 0320)`
- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomPayloadGoldenTest.kt`: `a stand-in clip keeps its mark through the row, and a record without the key reads as the real file (ADR 0320)`
- `core-data/src/test/kotlin/com/theoriacodex/data/storage/PostStorageRecordsTest.kt`: `a listing's stand-in clip never replaces a stored real file, and a real file replaces a stored clip (ADR 0320)`
- `core-data/src/test/kotlin/com/theoriacodex/data/storage/PostStorageRecordsTest.kt`: `a looked-up post that names only its full file leaves no stand-in clip behind, in either merge direction (ADR 0320)`
- `core-data/src/test/kotlin/com/theoriacodex/data/storage/PostStorageRecordsTest.kt`: `a ref without the mark keeps a stored clip's mark only while it names the same clip (ADR 0320)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/CodexShareModelsTest.kt`: `a shared listing's stand-in clip keeps its mark, and only a marked ref writes the key (ADR 0320)`
- `core-sources/src/test/kotlin/com/theoriacodex/sources/rule34/Rule34VideoSourceAdapterTest.kt`: `a search card marks its preview clip as a stand-in and a resolved post carries no mark (ADR 0320)`
- Left to prose: that old unmarked rows miss the hold once and are healed by their first lookup; it depends on the Viewer's write-back, which other records own.
