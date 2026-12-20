# 0135. For You vets pictures before dealing only while hidden tags could catch them, and never passes an unchecked post

Status: Accepted

## Context

Hidden tags hide posts by their provider tags, but sparsely tagged providers leave a post's picture uncaught. The opt-in picture tagger can tag the picture, but it loads a model and tags one post at a time, so For You must not spend that cost when nothing could be caught or let a post through while its check is pending.

## Decision

- Posts are vetted only while the tagger is ready and at least one hidden tag could catch what it sees (`vetsPictures`); hiding is all the tags are for here. A post waits for its picture only when its provider tagged it too sparsely for its own tags to settle it (`needsPictureCheck`, `needsLook`). While vetting runs, such a page's posts wait in `MixLane.unvetted` and join `buffer`, the posts the deal takes from, only after their pictures are tagged, so a post a hidden tag catches by its picture is never dealt. The rest join the buffer at once.
- `vet` tags pictures one at a time, from the running lane with the fewest vetted posts (ties by posts vetted so far, so lanes take turns), `VET_AHEAD` (3) posts ahead of the deal, or whatever its count once a deal came up short. A tagged post joins its buffer unless a hidden tag now catches it, and a deal that came up short deals again. A running loop belongs to the current Mix: `rebuild` cancels it before building another, and the next loop may start while the cancelled one unwinds. `vet` relies on the running loop to pick up new work, so it does nothing while one runs and every `refill` starts it again. At most one loop runs per Mix, since a second would take the same next post and only wait on the same look. The loop is a `SoleJob`, which records the job before starting it, because on the immediate main dispatcher a loop started from outside a coroutine (a refresh, a deal) runs in place, and a post it settles without suspending deals and calls back into `vet` before the loop first suspends. Looks that still overlap (an unwinding loop beside its successor, or a like's `vetted` beside the loop) share one read per post: `PictureTagger.analyze` runs through `SharedFlights` keyed on the post and owned by the tagger's scope, so a read keeps running after the loop that began it is cancelled, the loop that replaces it joins that read, and the model sees each picture once however many ask. The shared read remembers its own result before it ends, so a loop that asks after it finished finds the answer even when no one was left waiting for it. Whenever the model closes (`ModelHolder` after its idle minute or a failed run, and `PictureTagger.release` after a library index pass, on memory trim or on a model removal) and whenever it is released, loaded or not, the tagger cancels the shared reads no one waits on (`SharedFlights.cancelOrphans`) and marks the rest to stop once their last waiter leaves, so a read its loop abandoned cannot load the model again after it was let go; a read someone still waits on keeps running and loads it when it must. The library backfill, which does not remember what it sees, reads on its own, so a job Android stops stops its read too instead of leaving a download running on a connection the job no longer allows.
- A post whose preview did not load is left out, since its picture may carry a hidden tag. While the model will not load (`PictureLook.Blind`) vetting waits `BLIND_RETRY_MS` (5 s) and tries again rather than pass anything. Once vetting stops, what is left passes on what is known. A post the deal would pass over anyway is dropped untagged, so such posts neither cost a picture each nor keep their lane first in line.
- The first hidden tag turns vetting on, and what the lanes already hold is sent back to be vetted (`revet`); a tagger that becomes ready does the same. The model starts loading (`prepare`) while lanes are planned and their first pages fetched, so the first check need not wait. Deleting the tagger rebuilds the Mix (lanes planned with its tags would otherwise stay), and the opt-out check runs before the Mix check because a plan in flight may have read the tagger's evidence.
- Posts a like asks for are vetted like the lanes' posts: as many are tagged as it takes to find `INJECTED` candidates. Trails are not vetted; they leave out what is known to be hidden.
- Hiding checks the media filter and hidden tags by the tags and by what the tagger knows now of the picture (`shows`). Only the Library's stored predictions move as a flow into the level feeds; a card analysed this session was checked before it was dealt.

## Consequences

With no hidden tags or no tagger, For You pays nothing for vetting. With both, dealing waits on pictures, so a slow model slows the first cards.

## Applies to

- `feature-discover/src/main/kotlin/com/theoriacodex/app/recommend/ForYouVetting.kt`: `ForYouVetting`, `vet`, `vetOne`, `vetsPictures`, `needsLook`, `vetted`, `BLIND_RETRY_MS`, `VET_AHEAD`
- `feature-discover/src/main/kotlin/com/theoriacodex/app/recommend/ForYouDeckViewModel.kt`: `shows`
- `feature-discover/src/main/kotlin/com/theoriacodex/app/recommend/ForYouMix.kt`: `MixLane.unvetted`, `MixLane.vetted`, `nextToVet`, `revet`, `passesOver`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/coroutines/SoleJob.kt`: `SoleJob`, `launchIfIdle`
- `vision-kit/src/main/kotlin/com/theoriacodex/app/vision/PictureTagger.kt`: `analyze`, `looks`, `release`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/coroutines/SharedFlights.kt`: `cancelOrphans`, `cancelWhenLeft`
- `vision-kit/src/main/kotlin/com/theoriacodex/app/vision/ModelHolder.kt`: `onClose`

## Guarded by

- `core-domain/src/test/kotlin/com/theoriacodex/domain/coroutines/SharedFlightsTest.kt`: `cancelling orphans stops an owned request no one waits on, and one still waited on once its last waiter leaves (ADR 0135)`, `under any order of joins, leaves and orphan cancels, a waiting caller always gets its value and only abandoned requests stop (ADR 0135)`
- `vision-kit/src/test/kotlin/com/theoriacodex/app/vision/PictureTaggerTest.kt`: `releasing the model stops a look whose caller left, so it never loads the model again (ADR 0135)`
- `vision-kit/src/test/kotlin/com/theoriacodex/app/vision/ModelHolderTest.kt`: `every close tells its owner once, idle, failed or released, and a release tells it even with nothing loaded (ADR 0135)`
- `core-domain/src/test/kotlin/com/theoriacodex/domain/coroutines/SoleJobTest.kt`: `a launch from inside the running job before it first suspends starts nothing (ADR 0135)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/recommend/ForYouDeckVettingTest.kt`: `a refresh that restarts vetting runs one loop though the first post deals again before the loop suspends (ADR 0135)`, `a post whose picture carries a hidden tag is never dealt, though its provider never tagged it (ADR 0135)`, `nothing is dealt while its picture is being tagged (ADR 0135)`, `a post whose preview did not load is left out, since its picture may carry a hidden tag (ADR 0135)`, `nothing is dealt while the model will not load, and dealing resumes once it does (ADR 0135)`, `a profile that hides nothing is dealt without tagging (ADR 0135)`
- `vision-kit/src/test/kotlin/com/theoriacodex/app/vision/LibraryVisionBackfillTest.kt`: `a look that starts after the only looker left joins the read it began, so the picture is read and analysed once (ADR 0135)`, `a read that finishes after its only looker left is remembered, so the next look reads nothing (ADR 0135)`, `a backfill look that is cancelled stops reading its picture (ADR 0135)`
