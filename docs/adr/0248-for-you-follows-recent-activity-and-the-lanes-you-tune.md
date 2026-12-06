# 0248. For You weighs recent activity over old phases and lets each lane be softened, snoozed or launched from a Codex

Status: Accepted

## Context

For You ranked every like, kept post and search the same however old it was, so a phase from six months ago kept steering lanes the profile had left behind, and the only way to quiet a lane was a permanent hidden tag. Lanes also came only from history, never from a Codex the user was looking at.

## Decision

- Likes, Codex saves and picture evidence lose half their weight every `HALF_LIFE_DAYS` (60) from the day they happened (`recencyWeight`). A tag searched at least twice counts as chosen only while its last search is within two half-lives. The minimum-count gates and the proven test stay on raw counts: decay reorders interests, it never makes a proven one unproven. `agedTo` brings the inputs to the planning clock, so a quiet week decays them too.
- `searchedOn` records each searched tag's last day per year file beside the counts, merges later-day-wins, and is left out when empty. Searches recorded before it have no day and count as chosen again after one more search.
- A lane's dials are per profile, stored in `for_you_lane_dials.json` and not backed up: Show less keeps a lane's cards at a quarter of a normal lane's share until Show more; Snooze for today removes the lane until the next local midnight. A dial is keyed by its source and anchor tag and matches any lane of that source that holds the tag. Neither dial adds a hidden tag. Show less is a base weight the planner applies when it adds credit and when it charges a winner, so likes, Undo and Reset leave it alone.
- `ForYouLaneControls.reconcile` is the one place that decides which lanes are suppressed (hidden tag or snooze) and which weigh less. A snoozed lane's undecided cards leave the deck and its posts leave the grid and Viewer feed without a verdict, and planning skips any seed holding a snoozed tag.
- Every change to what may be planned (a dials emission or snooze expiry, a hidden tag, Reset, the media choice, the profile, a Codex seed) bumps one eligibility revision. A plan carries the `PlanInputs` (request and revision) it was made under and is checked against the current revision after its last suspension (the taste ordering, the skip read and the remembered-deck read), so a change during any of them replans with fresh inputs. A pass makes at most three plans (`MAX_PLANS`). If the third is still outdated and has lanes it is installed, and the existing wake and unhide repairs, which compare what the plan actually left out (`plannedUnder`, the tracked snoozes) with the present, bring back whatever it omitted; if it has no lanes the deck stays on Dealing and a new pass starts at once, so No recommendations is never settled from an outdated empty plan. A wake (Reset or the earliest snooze expiry) is kept until its lanes are restored. A snooze is not stored per card: `ForYouLaneControls.withdrawn` is a predicate over a post (its lane is snoozed, or it is a remembered card with no lane) that the grid filter and `TriageDeck` both apply to every card they hold or later receive, so the deck and the grid always agree and nothing remembers which cards a snooze passed over. A card the deck skipped only because it was withdrawn comes back right after the card on screen when it stops being withdrawn; a card decided in the deck or in another trail never does, and Undo never shows a withdrawn card.
- Stills only is a media choice beside Animated only; the effective choice (Stills, then Animated, then Any) is derived once and feeds the provider query, membership, the deck key and the Related shelf. Membership is the same kind of predicate (a post that no longer fits the media choice is withdrawn once it resolves), so Undo and the remembered deck follow it. A post that resolves into video after the Viewer or a Related shelf already opened stays in that page: membership is decided when a card is dealt or enriched.
- A Codex lane owns its query: a planned lane that would run the same query is dropped. Picture ordering spends its twelve-post budget on posts the deck could still deal and keeps the scores read when its bound runs out.
- "More like this Codex" turns a Codex's most shared tags into a seed (`codexLaneSeed`), taken once by For You for the profile that launched it, weighted three times a normal lane, and ordered by picture likeness (never dropped) within a time bound. Such a deck is never remembered.
- Any tag trail level that carries a query (from Search, For You, a Codex or a Creator page) offers Save search and Open in Search directly in the Viewer's trail row.

## Consequences

Recent behaviour steers For You and a lane can be tuned without hiding a tag. The 60-day half-life is one constant to revisit. Dials are not restored from a backup.

## Applies to

- `app-logic/src/main/kotlin/com/theoriacodex/app/recommend/TagRecency.kt`: `HALF_LIFE_DAYS`, `recencyWeight`
- `app-logic/src/main/kotlin/com/theoriacodex/app/recommend/TagAffinity.kt`: `TagAffinityInputs.agedTo`
- `app-logic/src/main/kotlin/com/theoriacodex/app/recommend/CodexLaneSeed.kt`: `codexLaneSeed`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/ForYouLaneDialsRepository.kt`: `ForYouLaneDialsRepository`
- `feature-discover/src/main/kotlin/com/theoriacodex/app/recommend/ForYouLaneControls.kt`: `ForYouLaneControls.reconcile`, `ForYouLaneControls.withdrawn`
- `feature-discover/src/main/kotlin/com/theoriacodex/app/recommend/ForYouDeckViewModel.kt`: `ForYouDeckViewModel.rebuild`
- `feature-discover/src/main/kotlin/com/theoriacodex/app/recommend/CodexLaneTaste.kt`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerTrailSearchActions.kt`: `ViewerTrailSearchButtons`

## Guarded by

- `app-logic/src/test/kotlin/com/theoriacodex/app/recommend/TagRecencyTest.kt`: `a like loses half its weight every sixty days and a future date counts as today (ADR 0248)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/recommend/TagRecencyTest.kt`: `before enough history, three recent likes lead ten from six months ago (ADR 0248)`
- `app/src/test/java/com/theoriacodex/app/recommend/ForYouCoordinatorTest.kt`: `a search that lapsed over two half-lives no longer seeds a lane (ADR 0248)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/ForYouLaneDialsRepositoryTest.kt`: `a failed first read keeps the observation alive so a later write still reaches the same screen (ADR 0248)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/ForYouLaneDialsRepositoryTest.kt`: `dials survive reopening per profile and expired snoozes are ignored then dropped on the next write (ADR 0248)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/recommend/ForYouLaneControlsTest.kt`: `a snoozed lane, its upcoming cards and its feed posts leave without a verdict or a hidden tag, and other lanes' posts with its tag stay (ADR 0248)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/recommend/ForYouLaneControlsTest.kt`: `Show less sticks through a like, Reset, Undo and a relaunch, and Show more ends it (ADR 0248)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/recommend/ForYouLaneInterleavingTest.kt`: `random interleavings of lane dials with every other Mix event keep the dial invariants (ADR 0248)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/recommend/ForYouStillsTest.kt`: `each media choice keeps only its members in the deck and the grid (ADR 0248)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/recommend/ForYouCodexLaneTest.kt`: `the seed is taken once and a seed for another profile is dropped (ADR 0248)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/recommend/ForYouCodexLaneTest.kt`: `a deck built around a Codex lane is not stored as the remembered deck (ADR 0248)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/recommend/CodexLaneSeedTest.kt`: `file tags and image text tags are never seeds, but a Codex's one defining tag still launches (ADR 0248)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerTrailSearchActionsTest.kt`: `a one-crumb tag trail shows both buttons and each tap reaches its action (ADR 0248)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerTrailSearchActionsTest.kt`: `each button tap resets the Viewer chrome timer like the fork chips (ADR 0248)`
- `app/src/test/java/com/theoriacodex/app/ui/CodexLaneLauncherTest.kt`: `an older slower tap never publishes or navigates after a newer one (ADR 0248)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/LiveCodexMoreLikeTest.kt`: `a live Codex header offers More like this Codex with the posts it shows (ADR 0248)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/recommend/ForYouPlanRevisionTest.kt`: `a plan settles on the eligibility of the moment it is installed, however it changes at each suspension of the planning (ADR 0248)`, `a plan that keeps going stale is replanned three times, then a plan with lanes is installed and an empty one starts over (ADR 0248)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/recommend/ForYouLaneControlsTest.kt`: `Reset while the lanes are being planned still brings the snoozed lane into the Mix (ADR 0248)`, `a snooze that lands while the lanes are being planned keeps the lane out, and Reset brings it back (ADR 0248)`, `a snooze ends at local midnight on an open Mix without any other event (ADR 0248)`, `a lane restore that fails keeps the wake for the next event (ADR 0248)`, `a snoozed lane's undecided cards leave the deck and the grid and the same cards come back on Reset (ADR 0248)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/recommend/ForYouLastDeckTest.kt`: `a snooze that lands while the remembered deck is being read keeps the cards from painting (ADR 0248)`, `a snooze that ends while the remembered deck is being read lets the cards paint (ADR 0248)`, `snoozing a lane withdraws the remembered cards, which have no lane, and Reset gives them back (ADR 0248)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/recommend/ForYouStillsTest.kt`: `a still skipped and then resolved as a video stays out of the deck on Undo and out of the remembered deck (ADR 0248)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/recommend/ForYouCodexLaneTest.kt`: `a Codex launched while For You is already up is taken without another synchronize (ADR 0248)`, `a page ordered while its tag gets hidden is not accepted with that tag's posts (ADR 0248)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/recommend/CodexLaneTasteTest.kt`: `scores already read when the bound runs out still order the page (ADR 0248)`, `the budget goes to posts the deck could still deal (ADR 0248)`
- `app/src/test/java/com/theoriacodex/app/recommend/ForYouCoordinatorTest.kt`: `snoozing every interest lane gives no lanes, not the trending ones (ADR 0248)`, `a Codex lane owns the query an interest lane would also run (ADR 0248)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/recommend/ForYouLaneControlsTest.kt`: `the deck and the grid hold the same cards before a snooze, during it and after the wake (ADR 0248)`, `a card decided in another trail while its lane was snoozed stays decided after the wake (ADR 0248)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/triage/TriageDeckTest.kt`: `a withdrawn card is passed over wherever it sits and comes back right after the card on screen when withdrawn no more (ADR 0248)`, `a card that arrives after it was withdrawn is never shown, and a decided card never comes back when the withdrawal ends (ADR 0248)`, `Undo onto a card withdrawn since it was decided does not show it, and a withdrawn card stays out until the withdrawal ends (ADR 0248)`, `a withdrawn card decided elsewhere stays out when the withdrawal ends (ADR 0248)`
- Left to prose: that the 60-day half-life is the right feel, which only use can judge.
