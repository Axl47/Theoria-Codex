# 0249. For You weighs recent activity over old phases, lets a lane be softened, and can be launched from a Codex

Status: Accepted

## Context

For You ranked every like, kept post and search the same however old it was, so a phase from six months ago kept steering lanes the profile had left behind, and the only way to quiet a lane was a permanent hidden tag. Lanes also came only from history, never from a Codex the user was looking at.

## Decision

- Likes, Codex saves and picture evidence lose half their weight every `HALF_LIFE_DAYS` (60) from the day they happened (`recencyWeight`). A tag searched at least twice counts as chosen only while its last search is within two half-lives. The minimum-count gates and the proven test stay on raw counts: decay reorders interests, it never makes a proven one unproven. `agedTo` brings the inputs to the planning clock, so a quiet week decays them too.
- The recency guarantee is what the tests pin, no more. At equal exposure, three current likes outrank ten from six months ago, and a recent interest outranks an older one of up to 2^(age gap / 60 days) times its volume (about 7.7 times at that gap); this is the score measured before the picker's jitter. A proven tag is ordered before a guess whatever their scores (`tagAffinities`). With fully dated evidence a tag's score never rises as its own evidence ages (ADR 0087, `evidenceScore`). Two limits are known and left: undated saves count in the denominator, so with undated saves in the profile a tag's score can rise as its dated evidence ages, and the picker's +-20% jitter can reverse two close proven tags.
- `searchedOn` records each searched tag's last day per year file beside the counts, merges later-day-wins, and is left out when empty. Searches recorded before it have no day and count as chosen again after one more search.
- Show less ("Show less of this" on the card's origin pill and the Mix chips, "Show more of this" to end it) is a lasting per-profile base weight: a lane that holds the tag deals a quarter of a normal lane's cards. It is stored in `for_you_lane_dials.json`, not backed up, and keyed by source and anchor tag. It changes only the scheduler's weights (`DeckPlanner.nextBatch`), so it takes effect for the deals still to come: the card on screen and the deck already dealt are untouched, nothing is hidden, and the deck is never called. Likes, Undo and Reset leave it alone.
- Stills only is a media choice beside Animated only; the effective choice (Stills, then Animated, then Any) is derived once and feeds the provider query, the deck key and the cards a lane may deal. Changing it discards the plan and deals a fresh Mix from the current inputs. Membership is decided when a post is dealt, from what the post offers then (`ForYouMedia.admits`); a card already on screen is never pulled, and a post that resolves into video afterwards stays where it is. The remembered deck is selected and written from resolved posts, so it leaves such a post out. Accepted: Undo of a still that resolved as video brings that card back.
- Hiding a tag keeps its base behaviour (ADR 0133): lanes the tag hides are left out of the plan and dropped from a live Mix, and unhiding restores them.
- A plan is installed only if it was computed from the inputs current when it lands. The inputs a plan depends on are the profile, the hidden tags, the media choice and the Codex seed (`PlanInputs`); after the last suspension of the planning pass (the lane plan, the skip read and the remembered-deck read) they are compared with the current ones, and a plan made from other inputs is thrown away and planned again from the current ones. The repeats end because each one needs a real input change, and the empty plan goes through the same check, so No recommendations is never settled from an outdated plan.
- A Codex lane owns its query: a planned lane that would run the same query is dropped. Picture ordering spends its twelve-post budget on posts the deck could still deal and keeps the scores read when its bound runs out.
- "More like this Codex" turns a Codex's most shared tags into a seed (`codexLaneSeed`), taken once by For You for the profile that launched it, weighted three times a normal lane, and ordered by picture likeness (never dropped) within a time bound. A seed is removed only by the profile it belongs to, inside one atomic update, so a screen still on another profile leaves it pending for that profile. Such a deck is never remembered.
- Any tag trail level that carries a query (from Search, For You, a Codex or a Creator page) offers Save search and Open in Search directly in the Viewer's trail row. Saving it asks the repository to pin it unless an equivalent search replays alike (`saveUnlessReplayed`, inside the same lock as every other save), so a pin committed after the Viewer last looked is never duplicated.

## Consequences

Recent behaviour steers For You and a lane can be softened without hiding a tag. The 60-day half-life is one constant to revisit. Dials are not restored from a backup. Show less is felt from the next deal, not on the cards already dealt.

## Applies to

- `app-logic/src/main/kotlin/com/theoriacodex/app/recommend/TagRecency.kt`: `HALF_LIFE_DAYS`, `recencyWeight`
- `app-logic/src/main/kotlin/com/theoriacodex/app/recommend/TagAffinity.kt`: `TagAffinityInputs.agedTo`
- `app-logic/src/main/kotlin/com/theoriacodex/app/recommend/CodexLaneSeed.kt`: `codexLaneSeed`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/ForYouLaneDialsRepository.kt`: `ForYouLaneDialsRepository`
- `feature-discover/src/main/kotlin/com/theoriacodex/app/recommend/ForYouLaneControls.kt`: `ForYouLaneControls.weigh`
- `feature-discover/src/main/kotlin/com/theoriacodex/app/recommend/ForYouDeckSupport.kt`: `PlanInputs`
- `feature-discover/src/main/kotlin/com/theoriacodex/app/recommend/ForYouExecution.kt`: `ForYouMedia`
- `feature-discover/src/main/kotlin/com/theoriacodex/app/recommend/ForYouCoordinator.kt`: `ForYouCoordinator.takeCodexSeed`
- `feature-discover/src/main/kotlin/com/theoriacodex/app/recommend/ForYouDeckViewModel.kt`: `ForYouDeckViewModel.rebuild`, `ForYouDeckViewModel.settledPlan`
- `feature-discover/src/main/kotlin/com/theoriacodex/app/recommend/CodexLaneTaste.kt`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerTrailSearchActions.kt`: `ViewerTrailSearchButtons`

## Guarded by

- `app-logic/src/test/kotlin/com/theoriacodex/app/recommend/CodexLaneSeedTest.kt`: `file tags and image text tags are never seeds, but a Codex's one defining tag still launches (ADR 0249)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/recommend/TagRecencyPropertyTest.kt`: `with fully dated evidence, a provider tag's score never rises as its evidence ages, whether only that tag's likes age or the whole history does (ADR 0087, 0249)`, `before the picker's jitter, a recent provider tag outranks an older one of up to two to the power of the age gap over sixty days times its volume at equal exposure (ADR 0087, 0249)`, `with fully dated evidence, a picture tag's score never rises as its evidence ages, and a recent one outranks an older one within the same multiple (ADR 0087, 0249)`, `a proven tag is listed before an unproven guess even when its old evidence has faded to nearly nothing (ADR 0087, 0249)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/recommend/TagRecencyTest.kt`: `a like loses half its weight every sixty days and a future date counts as today (ADR 0249)`, `before enough history, three recent likes lead ten from six months ago (ADR 0249)`
- `app/src/test/java/com/theoriacodex/app/recommend/ForYouCodexLaneCoordinatorTest.kt`: `a seed is taken only by the profile it belongs to, so a stale screen never consumes another profile's seed (ADR 0249)`
- `app/src/test/java/com/theoriacodex/app/recommend/ForYouCoordinatorTest.kt`: `a search that lapsed over two half-lives no longer seeds a lane (ADR 0249)`, `Stills only asks every lane's query for any media (ADR 0249)`, `a Codex lane owns the query an interest lane would also run (ADR 0249)`
- `app/src/test/java/com/theoriacodex/app/ui/CodexLaneLauncherTest.kt`: `an older slower tap never publishes or navigates after a newer one (ADR 0249)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/FileBackedSavedSearchRepositoryTest.kt`: `a search that replays like a pin already committed is not pinned again, whatever the caller last saw (ADR 0249)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/ForYouLaneDialsRepositoryTest.kt`: `Show less survives reopening per profile and an emptied profile is dropped from the file (ADR 0249)`, `a failed first read keeps the observation alive so a later write still reaches the same screen (ADR 0249)`, `a well-shaped file with a schema version below the first is set aside, so a retry reads it as no dials (ADR 0249)`, `an observer that saw a failed read recovers when the store opens, without waiting for a write (ADR 0249)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/recommend/CodexLaneTasteTest.kt`: `scores already read when the bound runs out still order the page (ADR 0249)`, `the budget goes to posts the deck could still deal (ADR 0249)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/recommend/ForYouCodexLaneTest.kt`: `a deck built around a Codex lane is not stored as the remembered deck (ADR 0249)`, `the seed is taken once, and a seed for another profile stays pending for that profile (ADR 0249)`, `a Codex launched while For You is already up is taken without another synchronize, and a seed for another profile is left alone (ADR 0249)`, `a page ordered while its tag gets hidden is not accepted with that tag's posts (ADR 0249)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/recommend/ForYouLaneControlsTest.kt`: `Show less changes only the weights of future deals, so the card on screen and the dealt deck stay (ADR 0249)`, `Show less sticks through a like, Reset, Undo and a relaunch, and Show more ends it (ADR 0249)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/recommend/ForYouLaneInterleavingTest.kt`: `random interleavings of Show less with every other Mix event keep the dial invariants (ADR 0249)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/recommend/ForYouPlanRevisionTest.kt`: `a plan is installed only for the inputs current when it lands, however they change at each suspension of the planning (ADR 0249)`, `a plan whose inputs keep changing is planned again each time, and the repeats end once they hold still (ADR 0249)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/recommend/ForYouStillsTest.kt`: `each media choice keeps only its members in the deck and the grid (ADR 0249)`, `a card on screen that resolves as a video stays, and the remembered deck leaves it out (ADR 0249)`, `switching to Stills only discards the plan and deals a fresh Mix of stills (ADR 0249)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/LiveCodexMoreLikeTest.kt`: `a live Codex header offers More like this Codex with the posts it shows (ADR 0249)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerTrailSearchActionsTest.kt`: `a one-crumb tag trail shows both buttons and each tap reaches its action (ADR 0249)`, `each button tap resets the Viewer chrome timer like the fork chips (ADR 0249)`
- Left to prose: that the 60-day half-life is the right feel, which only use can judge.
