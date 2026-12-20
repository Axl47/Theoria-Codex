# 0348. For You rediscovers one faded interest as an ordinary extra lane

Status: Accepted

## Context

Interest lanes rank tags by recency-weighted evidence (60-day half-life, ADR 0249), so recent likes lead and an interest the profile kept a lot of months ago stops being picked at all. #827 asked for a way to resurface it. The owner chose the shape: one extra lane in the Mix showing new posts for a faded interest, with no setting and nothing else.

## Decision

- A tag is faded on a source when the source has judged history, the tag is proven there by the profile's own kept posts (likes and Codex saves; not a standing or searched tag, a picture guess or a translation from another source), and the tag's recency-weighted kept mass (`keptRecency`, the evidence ordinary picks rank by), summed over every source, is below `recencyWeight` of two half-lives (the same cutoff that lapses a search) times its kept count over every source, so its kept posts are on average older than about four months. A tag still kept lately on another source with the same spelling is therefore not faded; one kept lately under a translated spelling (Pixiv) still can be, a known limit. Old searches do not qualify: they carry no count of how strong the interest was and already lapse out of the explicit set. Undated saves weigh as fresh, so they never fade.
- Each source's picker offers its faded tag with the most kept posts on that source (jittered like ordinary picks), skipping tags its ordinary pick took or tried, tags the user hid or snoozed today, and tags the tag-count store already knows have no posts there.
- Show less does not exclude a tag. It means the same on this lane as on every other one: the lane stays at a quarter of the weight. Hiding or snoozing is how the user gets rid of a tag. Show less stays out of the plan inputs (ADR 0249).
- Across sources the candidate with the most kept posts is checked against its source's tag count, as an ordinary lane is, and if the source has posts for it, it joins the plan as one more single-tag lane after the awake interest or trending lanes. A zero answer is cached by the store, so the next plan skips that tag and offers the next one. A Codex lane that owns the same query takes precedence.
- The lane is an ordinary `ForYouLane`: no label, no flag, weight 1, and Show less, hidden tags and the remembered deck treat it like any other. Snooze is the one difference: a snoozed faded tag is not planned asleep to wake in that Mix (ADR 0347) but gives way to the next faded tag at the next plan, and is a candidate again from the next day.

## Consequences

When nothing has faded, or every faded tag is hidden or snoozed, the plan and its requests are exactly what they were before. Otherwise the Mix has one more lane, about a seventh of the deals beside six current lanes, and deck load makes at most one more tag-count lookup, after the other sources' lookups. A tag dropped from a source's picks by the six-lane cut is not rediscovered in that plan. Lanes in a plan are now told apart by their normalized query, so two seeds for one query (a dozing pair seen in both orders, or a dozing interest that is also a dozing trending tag) give one lane. Unhiding a tag whose lane was the rediscovery while another plan chose a different one can leave two rediscovered lanes in that Mix until the next plan.

## Applies to

- `app-logic/src/main/kotlin/com/theoriacodex/app/recommend/ForYouInterests.kt`: `ForYouInterests.prepare`, `ForYouInterestPicker.fadedInterest`
- `app-logic/src/main/kotlin/com/theoriacodex/app/recommend/TagRecency.kt`: `FADED_MEAN_WEIGHT`
- `feature-discover/src/main/kotlin/com/theoriacodex/app/recommend/ForYouLanes.kt`: `ForYouLanesLoader.load`

## Guarded by

- `app-logic/src/test/kotlin/com/theoriacodex/app/recommend/ForYouInterestsTest.kt`: `a tag kept often long ago is offered as faded, and one kept lately, here or on another source, or chosen is not (ADR 0348)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/recommend/ForYouCoordinatorTest.kt`: `a faded interest adds one lane after the current ones, and one hidden or snoozed today changes nothing, not even a count read (ADR 0348)`, `of faded interests on several sources only the most kept one is rediscovered, and one known to have no posts gives way to the next (ADR 0348)`
