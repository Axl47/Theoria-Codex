# 0347. Snoozing a For You lane for today is a deal-time exclusion

Status: Accepted

## Context

A user could soften a lane with Show less (ADR 0249) or hide one of its tags for good, but not put a lane away for the rest of the day. The first attempt (#814) pulled and reinstated cards in the live deck, and three review rounds kept finding the same roots: a stale plan installed after eligibility changed, reversible withdrawal of already dealt cards, and its interplay with hidden tags and Undo.

## Decision

- "Snooze for today" in a lane's menu stores the lane's anchor (source and first tag, as Show less) with the local day it was snoozed on, per profile, in `for_you_lane_dials.json`. A snooze is active only while today's local date by the wall clock equals that day, so it ends at midnight, after the device sleeps through midnight, and also when the clock is set back. No timer runs; the day is read when lanes are planned and when cards are dealt. Every dial write keeps only today's snoozes.
- The active snoozes are a plan input (`PlanInputs`), so a plan computed before a snooze landed, or before midnight, is planned again. A plan still carries every snoozed lane it would have offered, switched off, so the lane can wake in that Mix; only awake lanes count toward the six and toward the trending fallback. A snoozed tag is marked unavailable so the picker offers the next interest (a snoozed lane's partner tag stays free), and with every interest snoozed trending lanes deal; snoozed trending tags ride along only within the window the user saw. A snoozed Codex lane stays planned, so it keeps owning its query and no interest twin is planned beside it.
- A live Mix decides its dealing lanes with one rule: a lane is off while a hidden tag hides it or it is snoozed today (`laneOff`). The rule is applied on a dial change, a hidden-tag change, when lanes are added and before every deal, which is how a lane wakes. Cards already dealt are never pulled or reinstated, the deck's decisions are untouched, and a snoozed lane's buffer and late pages wait unused.
- When no awake lane can still give a card (`ForYouMix.dry`: none is awake, or each has nothing waiting and no page left), lanes from a fresh plan, checked against the current inputs like any plan, are added the way unhiding adds them, so the deck goes on with other interests or trending lanes instead of ending; it ends when the plan brings no new lane. A lane that failed to load is not dry, so its Retry still shows. While that plan is made the deck shows loading; if it fails, the deck and grid show a failed page, and Retry or a reconnect plans again or deals a lane that has woken meanwhile. Waking or restoring any lane cancels a top-up still planning.
- A deal the deck asks for before any lane has opened, and any Mix left with no awake lane, owes a whole deal to the next cards that arrive instead of dropping it (ADR 0133), since the deck asks only once per page it was given and not at all after a failed page.
- The remembered deck, painted after the dials are read, leaves out posts carrying a snoozed tag; it does not know which lane dealt a card.
- The Mix list in Filters shows every tag snoozed today after the awake lanes, dimmed, and a tap wakes it. It lists the stored snoozes, not the planned lanes, so a snooze that switches off a "More like this Codex" lane, or leaves For You with nothing to plan, shows there too.
- When every planned lane is asleep and nothing else is on offer there is no Mix to deal from, so a waking lane plans For You again. The snoozes in force are compared on every dial change, and on `synchronize`, which also runs when the app returns on a later day.

## Consequences

Snoozed lanes disappear from the lane chips and from new deals at once; cards of that lane dealt before the snooze stay where they are. A woken lane keeps its place in the Mix's lane order, and lanes planned asleep come after those planned awake. A Mix can hold more than six lanes once snoozed ones wake. A day boundary in another time zone follows the device's current zone. An older build ignores the stored snoozes.

## Applies to

- `core-data/src/main/kotlin/com/theoriacodex/data/repository/ForYouLaneDialsRepository.kt`: `ForYouLaneDials`, `ForYouLaneSnoozeRecord`
- `feature-discover/src/main/kotlin/com/theoriacodex/app/recommend/ForYouLaneControls.kt`: `ForYouLaneControls.snooze`, `ForYouLaneControls.wake`, `ForYouLaneControls.snoozed`
- `feature-discover/src/main/kotlin/com/theoriacodex/app/recommend/ForYouLanes.kt`: `ForYouLanesLoader.load`
- `feature-discover/src/main/kotlin/com/theoriacodex/app/recommend/ForYouDeckViewModel.kt`: `laneOff`, `switchLanes`, `topUp`, `followDials`, `wake`, `settledLanes`, `paintLastDeck`
- `feature-discover/src/main/kotlin/com/theoriacodex/app/recommend/ForYouMix.kt`: `ForYouMix.deal`, `ForYouMix.addLanes`, `ForYouMix.dry`
- `feature-discover/src/main/kotlin/com/theoriacodex/app/recommend/ForYouLaneMenu.kt`: `forYouLaneActions`
- `feature-discover/src/main/kotlin/com/theoriacodex/app/recommend/ForYouDeckBar.kt`: `ForYouFilterSheet`

## Guarded by

- `feature-discover/src/test/kotlin/com/theoriacodex/app/recommend/ForYouLaneSnoozeTest.kt`: `with every lane asleep For You plans again once the day has passed (ADR 0347)`, `waking a lane puts it back into a live Mix, and into For You when every lane was asleep (ADR 0347)`, `More like this Codex shows which of its lanes are asleep (ADR 0347)`, `a Mix whose awake lanes have run out takes a fresh plan's lanes, and ends when it brings none (ADR 0347)`, `a snooze stops a lane's deals and its chip, and leaves every dealt card where it was (ADR 0347)`, `a snooze that lands while Reset plans, in either order, ends with the lane out of the deal (ADR 0347)`, `with every interest snoozed, during Reset or live, the Mix deals trending lanes instead of ending (ADR 0347)`, `a snoozed current card stays, and after a hidden tag, Reset and unhide the deck, grid and Viewer agree (ADR 0347)`, `a card decided on a trail while its lane sleeps stays decided after waking, and a page landing after the snooze is never dealt (ADR 0347)`, `a snooze wakes after midnight by the wall clock and also when the clock is set back (ADR 0347)`, `the remembered deck waits for the dials and leaves out a snoozed lane's cards (ADR 0347)`, `a top-up that fails shows a failed page, and Retry once the lane wakes deals it again (ADR 0347)`, `snoozes, hides, unhides, resets, skips, held writes and midnight in any order keep the deck whole and asleep lanes out (ADR 0347)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/recommend/ForYouDeckVettingTest.kt`: `a Mix takes a fresh plan's lanes when a hidden tag catches the last picture it had (ADR 0347)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/recommend/ForYouMixTest.kt`: `a deal asked for while no lane is open is owed whole to the cards that arrive next (ADR 0347)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/recommend/ForYouCoordinatorTest.kt`: `a snoozed interest gives its place to the next one and stays planned to wake, and with every interest snoozed trending leads (ADR 0347)`, `a snoozed Codex lane stays planned so it wakes owning its query, and its interest twin is never planned (ADR 0347)`, `snoozing an interest's partner tag leaves its other tag free to lead a lane (ADR 0347)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/ForYouLaneDialsRepositoryTest.kt`: `a snooze alone keeps its profile in the file, and a file from before snoozes reads as none (ADR 0347)`
