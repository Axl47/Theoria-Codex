# 0348. For You rediscovers one faded interest as an ordinary extra lane

Status: Accepted

## Context

Interest lanes rank tags by recency-weighted evidence (60-day half-life, ADR 0249), so recent likes lead and an interest the profile kept a lot of months ago stops being picked at all. #827 asked for a way to resurface it. The owner chose the shape: one extra lane in the Mix showing new posts for a faded interest, with no setting and nothing else.

## Decision

- A tag is faded on a source when the source has judged history, the tag is proven there by the profile's own kept posts (likes and Codex saves; not a standing or searched tag, a picture guess or a translation from another source), and its recency-weighted kept mass is below `recencyWeight` of two half-lives times its kept count, so its kept posts are on average older than about four months. Old searches do not qualify: they carry no count of how strong the interest was and already lapse out of the explicit set. Undated saves weigh as fresh, so they never fade.
- Each source's picker offers its faded tag with the most kept posts (jittered like ordinary picks), skipping tags its ordinary pick took or tried and any tag the user sent away: hidden, snoozed today or turned down with Show less. Show less is a plan input to the loader for this reason only; it still does not trigger a re-plan.
- Across sources the candidate with the most kept posts is checked against its source's tag count, as an ordinary lane is, and if the source has posts for it, it joins the plan as one more single-tag lane after the awake interest or trending lanes. It is not tried again with another candidate. A Codex lane that owns the same query takes precedence.
- The lane is an ordinary `ForYouLane`: no label, no flag, weight 1, and the lane dials, snooze, hidden tags and the remembered deck treat it like any other.

## Consequences

When nothing has faded, or every faded tag was sent away, the plan and its requests are exactly what they were before. Otherwise the Mix has one more lane, about a seventh of the deals beside six current lanes, and deck load makes at most one more tag-count lookup. A turned-down tag never comes back as a rediscovery, but a rediscovery planned before a Show less stays in that Mix at the Show less weight until the next plan.

## Applies to

- `app-logic/src/main/kotlin/com/theoriacodex/app/recommend/ForYouInterests.kt`: `ForYouInterests.prepare`, `ForYouInterestPicker.faded`
- `app-logic/src/main/kotlin/com/theoriacodex/app/recommend/TagRecency.kt`: `FADED_SHARE`
- `feature-discover/src/main/kotlin/com/theoriacodex/app/recommend/ForYouLanes.kt`: `ForYouLanesLoader.load`

## Guarded by

- `app-logic/src/test/kotlin/com/theoriacodex/app/recommend/ForYouInterestsTest.kt`: `a tag kept often long ago is offered as faded, and one kept lately or chosen is not (ADR 0348)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/recommend/ForYouCoordinatorTest.kt`: `a faded interest adds one lane after the current ones, and one sent away or never kept changes nothing, not even a request (ADR 0348)`, `of faded interests on several sources only the most kept one is rediscovered, and not when its source has no posts for it (ADR 0348)`
