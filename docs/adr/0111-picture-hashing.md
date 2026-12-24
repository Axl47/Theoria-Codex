# 0111. Posts get a picture hash from their cached still preview, within a listing budget, so reposts on other sites show once

Status: Accepted

## Context

The same picture appears on several sites and in the Library from before hashes existed. Hashing must not delay a listing, fight the card for bandwidth or collapse a card already on screen.

## Decision

- `PreviewPictureHasher` hashes the still preview a card shows first, whatever the source, loading through the app's image loader with the card's own address, so it fills the disk cache the card then reads. Only a small first-frame bitmap is decoded (`DECODE_PX` 96, enough for a 32x32 average), off the main thread, never into the memory cache and never as an animation (`loadStill`). Coil's interceptor dispatcher is `Dispatchers.Default` because Coil starts requests on the main thread by default and this one has no view.
- `annotate` waits one shared `LISTING_BUDGET_MS` (600 ms) for the page, not per post, since previews download in parallel. Hashes keep running in the hasher's scope after the listing stopped waiting, so the next listing has them at once; a late hash is never applied to the listing that missed it, so a card on screen never collapses or hides because of it. Answers are remembered by preview address for the process (`REMEMBERED`), and flights are started only once stored so removal never runs inside `computeIfAbsent`.
- `annotate` neither loads nor waits for the cover of a gallery whose listing names more than one page (`Post.hasSeveralPages`), because neither folding nor the copies index reads a gallery's picture (ADR 0006). A gallery of unknown length is still hashed: its lookup can show it to be one picture, which does match. Measured on the API 36 emulator with covers answering in 80 to 400 ms: a gallery page's cards came 230 to 630 ms sooner, a mixed Unified page's 280 to 420 ms sooner, and with an immediate fling to the end the page's last cover came 230 to 580 ms sooner, on metered and unmetered networks. Loading the skipped covers in the background without waiting was slower than not loading them: the card asks for the same address at the same time, so covers were fetched twice.
- The listing no longer warms the disk cache with gallery covers. The feed preloads the next cards itself, except on a metered network, where a gallery's cover now loads when its card is reached.
- A post saved without a hash gets it right after the save (`onSavedUnhashed`, `LibraryPictureBackfill.hashSaved`), usually from the cover the card already put in the disk cache, because image look-ups match the stored hash of saved galleries too. Saves are hashed one at a time, so a large selection does not hold the load slots a listing waits on. A post whose picture was looked at before is not asked again, and an import asks for none, so a large one starts no downloads. A cover that fails here is not stamped; the backfill below takes it.
- `loadPreviewStill` is shared with the picture tagger; `pictureHashAt` can be `cachedOnly` to avoid the network.
- `LibraryPictureBackfill` hashes liked and saved posts that have no record yet, run by the charging-only background job, so a repost of an older Library post on another site is recognised. A preview that fails to load is stamped with its failure time (`failPreviews`, `preview_failed_at_epoch_ms`) and is not listed again for `PREVIEW_RETRY_MS` (a day), so a Library that cannot be reached costs one pass a day, not one per run. Posts whose preview host is rate limited (`reachable`) are not loaded and keep no record; each round skips past them in the query (`skip`), and a run reads each post at most once. Each batch's hashes are written in one transaction (`putHashes`), so observers of stored pictures wake once per batch, not once per post.

## Consequences

Duplicates across sites collapse without ever blocking a feed; the cost is that a repost whose preview is slow appears once as a duplicate until the next listing.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/media/PreviewPictureHasher.kt`: `PreviewPictureHasher`, `annotate`, `loadPreviewStill`, `pictureHashAt`
- `core-data-android/src/main/kotlin/com/theoriacodex/data/android/room/RoomCodexLikesRepository.kt`: `onSavedUnhashed`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/LibraryPictureBackfill.kt`: `LibraryPictureBackfill`, `drain`, `hashSaved`

## Guarded by

- `media-kit/src/test/kotlin/com/theoriacodex/app/media/PreviewPictureHasherTest.kt`: `a listing waits for its previews only as long as the budget, and the next listing has the late hashes (ADR 0006, 0111)`, `a listing waits 600 ms by default for its previews (ADR 0111)`, `a listing neither loads nor waits for a gallery's cover, unless its length is unknown (ADR 0111)`, `a preview's answer is remembered by its address, shared while loading, and an unavailable one is tried again (ADR 0111)`, `answers are keyed by preview address, not post, and a load that finishes at once is still remembered (ADR 0111)`, `the still preview is a small first frame decoded off the main thread, outside the memory cache, from the card's address (ADR 0111)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/LibraryPictureBackfillTest.kt`: `the Library is hashed until done, and a preview that fails is skipped (ADR 0111)`, `a Library that cannot be reached is read once, a batch at a time (ADR 0111)`, `a preview that failed is not asked for again until a day has passed (ADR 0111)`, `posts on a host that is holding requests off are left for a later run without a request (ADR 0111)`, `no preview load starts once its host is holding requests off (ADR 0111)`, `a post saved without a hash gets it at once, and a cover that fails is left for the backfill (ADR 0111)`, `saving many posts at once hashes them one at a time, leaving the load slots to listings (ADR 0111)`
- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomVisualSimilarityStorageTest.kt`: `a preview that failed to load waits a day before it is listed for hashing or tagging again (ADR 0094, 0111)`, `only a saved post whose picture was never looked at asks for its hash, and an import asks for none (ADR 0111)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/PictureHashParityTest.kt`: `a shared picture hashes exactly as the Library hashes the same bytes, and the Library's hash is unchanged (ADR 0111, 0246)`
- Left to prose: that the backfill runs only from the charging-only background job is wiring in `:app` that no test covers; the `REMEMBERED` bound is a size choice with no test.
