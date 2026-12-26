# Discovery: For You, tag affinity, creators and the picture models

How the app learns what a profile likes and finds more of it: tag affinity read from the Library, the For You Mix
that deals cards from lanes across sources, Creator pages and linked creators, and the on-device models that tag,
compare and describe saved pictures.

## Owns

- Tag affinity: what a profile's likes, Codices, chosen tags and watch statistics say about each tag
  (`TagAffinityInputs`, `SharedTagAffinity`), and translating tags between sources (`CrossSourceTraining`).
- The For You owner and its levels (`ForYouDeckViewModel`): lane planning (`ForYouLanesLoader`), the Mix
  (`ForYouMix`), dealing and steering (`nextBatch`, `DeckSteering`), picture vetting, the verdict log
  (`ForYouVerdictLog`), the remembered deck and the lane dials (`ForYouLaneControls`).
- Creator pages (`CreatorProfileViewModel`): account feeds, the seen snapshot, the account header, the followed
  creators sheet, and linked creator groups (`normalizeCreatorAliases`, `loadMergedCreatorPage`).
- The on-device visual models: their files (`VisualModelStore`), the picture tagger (`PictureTagger`), the CLIP
  description model (`DescriptionIndex`, `LibraryDescriptionSearch`), the Library picture jobs (`LibraryJob`) and
  likeness (`LibraryLikeness`).
- Which posts a hidden tag or creator hides (`HideRules`, `hiddenBy`, `hidesSeed`).
- Not owned: the triage deck and picture hashing ([feed.md](feed.md)), trail levels ([viewer.md](viewer.md)),
  Codex cleaning and Library search ([library.md](library.md)), followed-creator checks ([series.md](series.md)),
  Room tables and statistics ([persistence.md](persistence.md)), tag counts ([sources.md](sources.md)).

## Flow

### A For You Mix

1. `ForYouDeckViewModel.synchronize` receives the profile, sources, sort, media choice, hidden tags and hidden creators. A
   change to any but the last two starts a fresh Mix (`rebuild`); hiding or unhiding only prunes or restores lanes.
2. `rebuild` reads the profile's recent skips (`readSkips`), loads the lane dials and, on the first build only,
   shows the remembered deck (`paintLastDeck`), all beside lane planning.
3. `ForYouLanesLoader.load` plans lanes: a Codex seed's lanes first, then interests per source from affinity
   (`TagAffinityInputs.agedTo`, `CrossSourceTraining`, `ForYouInterests.prepare`, `ForYouInterestPicker.pick`),
   checked against the source's tag counts, or trending tags when the profile has no history. Sources take turns,
   up to `LANE_LIMIT` lanes.
4. `settledPlan` keeps the plan only if the `PlanInputs` it was made from are still current. `install` builds the
   `ForYouMix` with the remembered cards leading, applies the lane dials and asks every lane for its first page.
5. Pages arrive through `ForYouCoordinator.loadPage`. Posts that need a picture check wait in `MixLane.unvetted`
   until `vet` has the tagger look at them; the rest join their lane's buffer.
6. `nextBatch` deals the next cards by lane weight, the first deal once every Codex lane has opened and has a card that passed its picture check, has none left to check, cannot look, or 4 s pass. Every swipe steers its lane (`DeckSteering.after`), is logged as
   a verdict, and a like or save asks for up to `INJECTED` similar posts, creator posts filling the rest (focus: on return).
7. A pill or a Mix lane pushes a trail level (`fork`, `focusLane`); `popTo` returns and resumes the level below.

### Library pictures

1. `keepLibraryPicturesScheduled` schedules both `LibraryJob` kinds at start, when a model becomes ready or absent,
   and when the Library gains or loses a post; a `PICTURES` run also wakes itself when a failed preview may retry.
2. The `PICTURES` job (`AppPictures.indexLibrary`) hashes, then `StillDrain.drain` runs the description model over
   stills, then the slower tagger over the same stills, releasing each model when its pass ends.
3. The `FRAMES` job replaces a playing post's still analysis with one that read its frames
   (`LibraryVisionBackfill.drainFrames`, `PictureTagger.analyzeFrames`).
4. Stored predictions come back as `PictureTagger.library` for affinity, vetting and hidden tags; stored vectors
   serve Similar in Library, save ranking (`LibraryLikeness`) and search by description.

### A Creator page

1. `CreatorProfileViewModel` takes the seen snapshot of the page's followed members (`snapshotSeen`).
2. `CreatorProfileCoordinator` loads the selected feed: an account's feeds from its account adapter, any other
   creator as an uploads search, a linked group by `loadMergedCreatorPage`. Account details load beside it
   (`launchDetails`), and `newSinceVisitBoundary` places the "Already seen" divider.

## Invariants

### Tag affinity

- Tags train across sources through `crossSourceTagKey`; foreign likes are capped so they never outnumber a source's
  own past a floor of 24. [0003](../adr/0003-cross-source-tags.md)
- A post teaches every tag once in its own source's vocabulary; typed taxonomy decides which tags are general.
  [0088](../adr/0088-training-tags.md)
- Affinity inputs are built once per profile; kept posts are weighed again only when the Library or the predictions
  change, and watching a post only attaches new counts. A profile switch drops the previous profile's reads, only
  predictions on kept posts count, and a liked post counts its Like row's tags as well as its stored copy's.
  [0085](../adr/0085-shared-tag-affinity-inputs.md)
- Saved searches are shared by every profile, so one counts as a profile's interest only for tags that profile searched
  or kept. [0297](../adr/0297-saved-search-interest-needs-the-profiles-own-signal.md)
- Every spelling of a searched tag adds up to one tag per source, type and token (`searchedTagTotals`).
  [0279](../adr/0279-one-tag-identity.md)
- A tag is proven on raw counts only. Recency (a 60-day half-life) reorders interests but never makes a proven one
  unproven, and with fully dated evidence a tag's score never rises as that evidence ages.
  [0087](../adr/0087-tag-affinity-scoring.md) [0249](../adr/0249-for-you-follows-recent-activity-and-the-lanes-you-tune.md)
- Universal tags are never offered as interests, even when chosen; tags about text on the image or about the file
  are offered only when the profile chose them.
  [0072](../adr/0072-image-text-and-file-tags.md) [0087](../adr/0087-tag-affinity-scoring.md)
- Interests are weighed once per source; once a source has history, a candidate leads a lane only when proven there
  or on a source sharing its vocabulary, and tags that keep appearing together stay one interest.
  [0071](../adr/0071-for-you-interest-picking.md)

### For You Mix

- A Mix takes lanes in turn across sources, at most six awake, then one for the most-kept faded interest not hidden or
  snoozed. `hidesSeed` is the one hidden-tag rule. [0133](../adr/0133-for-you-lanes-and-deals.md) [0348](../adr/0348-for-you-rediscovers-one-faded-interest.md)
- A hidden creator is an account, resolved through links when read; a booru artist is a tag too. [0089](../adr/0089-triage-hide-rules.md)
- Dealing is a deterministic weighted round-robin, and a short deal is owed to the next cards that arrive.
  [0070](../adr/0070-for-you-deck-steering.md) [0133](../adr/0133-for-you-lanes-and-deals.md)
- Steering lives in memory and follows this session's swipes only. Show less is the one lasting weight: per profile,
  it changes only the weights of deals still to come. [0070](../adr/0070-for-you-deck-steering.md)
  [0249](../adr/0249-for-you-follows-recent-activity-and-the-lanes-you-tune.md)
- A change of profile, source, sort, media choice or runnable sources starts a fresh Mix; hiding or unhiding
  prunes or restores lanes and keeps the levels and Undo. [0134](../adr/0134-for-you-mix-owner-and-levels.md)
- A plan is installed only if it was computed from the current `PlanInputs`. [0249](../adr/0249-for-you-follows-recent-activity-and-the-lanes-you-tune.md)
- A lane snoozed for today (but not the rediscovery) is planned off until the local date changes or Filters wakes it; `laneOff`
  picks the dealing lanes, dealt cards are never pulled, and a Mix whose awake lanes ran dry takes a fresh plan's. [0347](../adr/0347-for-you-lane-snooze-is-a-deal-time-exclusion.md)
- A post decided on any level, or a copy, is never dealt again this session, nor a liked or saved one. [0134](../adr/0134-for-you-mix-owner-and-levels.md)
- The Mix leaves out posts skipped in the last 30 days; trails still show them. [0209](../adr/0209-for-you-recent-skips.md)
- Verdict writes run in order under one mutex, so an Undo never lands ahead of its swipe.
  [0134](../adr/0134-for-you-mix-owner-and-levels.md)
- While the tagger is ready and a hidden tag could catch a post, a sparsely tagged post is never dealt before its
  picture is checked, and a post whose preview failed is never dealt. [0135](../adr/0135-for-you-picture-vetting.md)
- One vetting loop runs per Mix (`SoleJob`), and overlapping looks at one post share one read.
  [0135](../adr/0135-for-you-picture-vetting.md)
- The remembered deck leads only the first build, is never replaced by fresh cards, passes the same exclusions as a
  fresh deal and is ignored after 24 hours. [0214](../adr/0214-for-you-opens-on-its-last-deck.md)

### Creators

- A creator's role is derived from stored fields, never stored. [0241](../adr/0241-creator-role-is-derived.md)
- Linked creators are a local alias list that only `normalizeCreatorAliases` repairs; linking or unlinking never
  adds, removes or changes a follow. [0251](../adr/0251-linked-creators-are-local-aliases.md)
- A group counts as followed only when every member is, one Undo restores its unfollow whole, and its page lists
  every member's posts newest first. [0251](../adr/0251-linked-creators-are-local-aliases.md) [0327](../adr/0327-linked-creator-feed-in-date-order.md)
- New posts are marked against a seen snapshot taken as the page opens; opening or refreshing records nothing, and
  the page never waits on account details. [0132](../adr/0132-creator-page-seen-marks-and-account-header.md)
- Follow records the uploads list whichever feed is selected, under the key it always had (`creatorQueryHash`).
  [0066](../adr/0066-creator-feeds.md)

### Picture models

- Predicted tags are a second tag source, never shown as tags the post was given; each use has its own threshold.
  [0005](../adr/0005-picture-tagger-thresholds.md)
- With no model, every consumer behaves as before the tagger existed: an empty index, a blind look, an unavailable
  analysis. [0005](../adr/0005-picture-tagger-thresholds.md) [0097](../adr/0097-picture-tagger-session-and-commits.md)
- No result outlives a deleted model: storing and forgetting share one lock, and a batch finishing after a delete
  writes nothing. [0097](../adr/0097-picture-tagger-session-and-commits.md) [0261](../adr/0261-search-by-description.md)
- What the Library stored wins over this session's look. Stored tags are read once and kept in memory from the tagger's
  own commits, then published once writes settle. [0097](../adr/0097-picture-tagger-session-and-commits.md)
- Model files are pinned by SHA-256 and renamed into place only once verified; a failure leaves nothing behind.
  [0101](../adr/0101-visual-model-files.md)
- A new model export is a new model id, so the Library is analysed again; a model found absent at start has its
  stored rows cleared. [0101](../adr/0101-visual-model-files.md) [0261](../adr/0261-search-by-description.md)
- Models run on the CPU, one picture at a time, loaded on first use and closed when idle or released.
  [0096](../adr/0096-picture-model-runtime.md)
- A predicted tag counts toward hiding only on a sparsely tagged post (`needsPictureCheck`).
  [0089](../adr/0089-triage-hide-rules.md)
- Near-copy pictures of one post fold into one analysis, and a single picture keeps its own scores.
  [0092](../adr/0092-frame-mixing.md)

### Library jobs

- Library picture work runs only while charging, on a battery that is not low and an unmetered network; frames also
  wait for an idle device. [0198](../adr/0198-library-picture-jobs.md)
- Indexing works at most half the time, stops when the device runs hot, and fetches a broken preview at most once a
  day. [0094](../adr/0094-library-vision-backfill.md)
- One post's frame sampling shares one byte budget, and `frameSample` alone decides whether a failure is worth a
  retry; a post whose hosts are rate limited is not sampled at all. [0107](../adr/0107-frame-sampling-for-tagger.md) [0094](../adr/0094-library-vision-backfill.md)
- A failure preparing the input marks that picture unreadable; a throw inside the model is model-wide and retried
  on a later run. [0261](../adr/0261-search-by-description.md)

### Likeness and description

- Likeness is the cosine of stored vectors from the current, ready model only; a model that changes during a scan fails
  the call. [0245](../adr/0245-library-likeness.md)
- Every likeness reader asks again when `PictureLikeness.revision` moves, which it does after any change to stored
  picture signatures settles. [0278](../adr/0278-picture-signatures-carry-a-revision.md)
- Copies of one picture are one match that carries its copies, so a filter such as Animated only can show the copy it
  admits. [0245](../adr/0245-library-likeness.md)
- A near copy needs the near-copy likeness and a close hash when both have one; a gallery is never a copy in Similar
  or cleaning, and cleaning never removes on likeness or names a post without a hash. [0245](../adr/0245-library-likeness.md)
- Likeness reads the Library of the scope its caller passes, never the profile active during the scan.
  [0245](../adr/0245-library-likeness.md)
- Picture hashes match Python's imagehash, and flat pictures get none. [0075](../adr/0075-perceptual-hash.md)
- The description model is fetched only on a tap, and a ranked result is dropped once the model stops being ready.
  [0261](../adr/0261-search-by-description.md)

## Threading and lifetime

- `ForYouDeckViewModel` runs on the main thread. Its work runs in a child job that `rebuild` cancels; verdict and
  remembered-deck writes run in `ForYouDeckWiring.writeScope`, which outlives the owner and its levels.
- Lane planning runs on a computation dispatcher; a like's similar posts are fetched off the main thread.
- `SharedTagAffinity` lives in a scope started by its first reader and follows profile switches.
- `PictureTagger`, `VisualModelStore` and `LibraryLikeness` belong to the application container and outlive every
  screen. `ModelHolder` closes a model after 10 idle seconds, a failed run or on `release`; a model removal, once started, finishes
  even if its caller is cancelled.
- A shared look outlives the vetting loop that began it, until the model closes. `LibraryJobService` runs each
  job on a background scope and reads pictures on its own; `onStopJob` cancels the run, and the next resumes there.
- Creator page requests run off the main thread within `SOURCE_TIMEOUT_MS`; post resolution is shared with the Viewer.

## Saved data

- Picture signatures (hash, predicted tags and picture vector by model id) and description vectors are Room tables
  ([persistence.md](persistence.md)); a model's rows go with the model, and hashes stay.
- For You verdicts are a per-profile Room table; only the recent-skip read uses them.
- The remembered deck is one cache file (`FirstPageStore`), cleared with the cache or when any profile is removed.
- Lane dials (Show less and today's snoozes) are a per-profile file, not backed up (`ForYouLaneDialsRepository`).
- Linked creator groups live in settings; a profile backup is written as version 7 only when groups exist.
- Model files live in no-backup storage and download again.
- Steering, this session's analyses and a pending Codex seed are in memory only.

## More decisions

- Also decided in records linked above: cards and pills [0134](../adr/0134-for-you-mix-owner-and-levels.md),
  side by side on a sideways phone [0355](../adr/0355-for-you-card-beside-its-details-on-a-sideways-phone.md); lane
  refills and page limits [0133](../adr/0133-for-you-lanes-and-deals.md); media choice and saving a trail's search
  [0249](../adr/0249-for-you-follows-recent-activity-and-the-lanes-you-tune.md); picture affinity
  [0087](../adr/0087-tag-affinity-scoring.md); which hidden tags to offer first
  [0089](../adr/0089-triage-hide-rules.md)
- Creator feeds, tabs and parked lists [0066](../adr/0066-creator-feeds.md); unfollow Undo
  [0132](../adr/0132-creator-page-seen-marks-and-account-header.md); merged group paging and keys
  [0251](../adr/0251-linked-creators-are-local-aliases.md)
- Also: tagger session memory [0097](../adr/0097-picture-tagger-session-and-commits.md); preprocessing and int8 vectors
  [0096](../adr/0096-picture-model-runtime.md); the tag vocabulary file [0101](../adr/0101-visual-model-files.md);
  phrase search [0261](../adr/0261-search-by-description.md); Codex cleaning look-alikes and save ranking
  [0245](../adr/0245-library-likeness.md)
- Backfill pacing, write-through and progress counts: [0094](../adr/0094-library-vision-backfill.md); job
  scheduling and picture decoding: [0198](../adr/0198-library-picture-jobs.md)
- Device acceptance of the tagger in phases: [0206](../adr/0206-vision-acceptance-phases.md)

## Code map

- `feature-discover/src/main/kotlin/com/theoriacodex/app/recommend/`: `ForYouDeckViewModel`,
  `ForYouDeckViewModel.synchronize`, `rebuild`, `settledPlan`, `install`, `paintLastDeck`, `readSkips`, `vet`,
  `fork`, `focusLane`, `popTo`, `INJECTED`, `ForYouMix`, `MixLane.unvetted`, `ForYouLanesLoader.load`, `LANE_LIMIT`,
  `hidesSeed`, `PlanInputs`, `laneOff`, `ForYouCoordinator.loadPage`, `ForYouDeckWiring.writeScope`, `ForYouVerdictLog`,
  `ForYouLaneControls`
- `feature-discover/src/main/kotlin/com/theoriacodex/app/creator/`: `CreatorProfileViewModel`, `snapshotSeen`,
  `launchDetails`, `newSinceVisitBoundary`, `CreatorProfileCoordinator`, `SOURCE_TIMEOUT_MS`,
  `FollowedCreatorsSheet`, `LinkedProfilesSheet`
- `app-logic/src/main/kotlin/com/theoriacodex/app/recommend/`: `TagAffinityInputs`, `TagAffinityInputs.agedTo`,
  `SharedTagAffinity`, `shareTagAffinityInputs`, `ForYouInterests.prepare`, `ForYouInterestPicker.pick`, `ForYouInterestPicker.fadedInterest`,
  `nextBatch`, `DeckSteering.after`, `trainingTagsFor`, `recencyWeight`, `codexLaneSeed`
- `app-logic/src/main/kotlin/com/theoriacodex/app/creator/`, `triage/TriageRules.kt`, `media/PerceptualHash.kt`:
  `loadMergedCreatorPage`, `CreatorUiState`, `creatorQueryHash`, `hiddenBy`, `needsPictureCheck`, `hideCandidates`, `HideRules`,
  `PerceptualHash`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/recommendation/`, `vision/`, `coroutines/SoleJob.kt`,
  `model/Post.kt`: `crossSourceTagKey`, `CrossSourceTraining`, `PictureTags`, `PredictedTag`, `PredictedTagUse`,
  `PictureLikeness`, `PictureLikeness.revision`, `LibraryScope`, `DescriptionSearch`, `SoleJob`, `CreatorProfile.role`
- `vision-kit/src/main/kotlin/com/theoriacodex/app/vision/`: `VisualModelStore`, `VisualModelSpec`, `ModelHolder`,
  `release`, `WdTaggerRunner`, `PictureTagger`, `PictureTagger.library`, `PictureTagger.analyzeFrames`,
  `StillDrain.drain`, `LibraryVisionBackfill.drainFrames`, `PictureIndex`, `DescriptionIndex`, `DescriptionRanking`,
  `LibraryDescriptionSearch`, `LibraryLikeness`, `PictureVector`, `distinctPictures`, `TagVocabulary`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/VideoFrameSampling.kt`, `PixivUgoiraFrames.kt`:
  `NetworkBudget`, `frameSample`, `sampleVideoFrames`, `sampleUgoiraFrames`
- `app/src/main/java/com/theoriacodex/app/vision/`: `AppPictures.indexLibrary`, `appPictures`, `LibraryJob`,
  `PICTURES`, `FRAMES`, `LibraryJobService`, `onStopJob`, `keepLibraryPicturesScheduled`
- `app/src/releaseAcceptance/java/com/theoriacodex/app/acceptance/VisionAcceptanceActivity.kt`:
  `VisionAcceptanceActivity`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/`: `normalizeCreatorAliases`, `linkCreators`,
  `unlinkCreator`, `ForYouVerdictRepository`, `ForYouLaneDialsRepository`, `FirstPageStore`, `searchedTagTotals`
- `core-data-android/src/main/kotlin/com/theoriacodex/data/android/room/RoomVisualSignatureRepository.kt`,
  `RoomDescriptionVectorRepository.kt`: `RoomVisualSignatureRepository`, `observeVisionProgress`,
  `RoomDescriptionVectorRepository`
