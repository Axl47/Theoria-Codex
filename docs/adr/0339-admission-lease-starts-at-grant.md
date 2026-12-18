# 0339. A turn's lease starts when the turn is granted

Status: Accepted

## Context

ADR 0234 lets a turn count for at most one step lease (`MEDIA_ADMISSION_STEP_LEASE_MS`, 4 s). The lease timer started inside `withTurn`, once the step had its turn. A reservation (ADR 0234, 0318) can be granted before its step comes: before the spool attaches, through a `PREPARE` and a `retire` or `stop` drain of up to `SPOOL_DRAIN_MS`, and after the download starts, through a first claim that is throttled. Nothing timed that wait, so a granted reservation could hold a speculative turn longer than a lease while no step ran (#1229).

Two fixes were open. Giving the turn back while the owner is not about to step would either let later steps pass the reservation, which defeats it, or block them while it waits, with no bound. Starting the lease at the grant keeps the reservation's place and bounds what it holds to the one lease ADR 0234 already allows any turn.

## Decision

- Admission starts a turn's lease when it grants the turn, for a step and a reservation alike, on its own timer scope (`MediaAdmission.leases`, on `Dispatchers.Default`; tests pass their virtual-time scope). Freeing the turn cancels its timer.
- A reservation granted before its step comes therefore stops counting against the turns one lease after the grant, and the step that takes it later runs on what is left of that lease. It still counts toward the in-flight cap, as any step past its lease does.
- The lease no longer ends with the step's coroutine. A cancelled step stuck where cancellation cannot reach stops counting against the turns after one lease too, while the spool's abandonment still frees the turn itself (ADR 0236, 0308).

## Consequences

On-screen roles never wait and never count, so nothing on screen starts later. A speculative download that is granted a reservation and then waits through a drain may lose its head start to one other speculative step, never its place in the queue. `withTurn` no longer wraps each step in a scope of its own, so a step's caller resumes one dispatch sooner after it ends. That exposed a feed look-ahead that went on to its next card for a window that had already changed: it now stops before that card (`FeedVideoLookahead`, ADR 0263).

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/media/admission/MediaAdmission.kt`: `MediaAdmission`, `AdmissionTransfer.withTurn`, `AdmissionTransfer.reserve`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/FeedVideoLookahead.kt`: `FeedVideoLookahead`

## Guarded by

- `media-kit/src/test/kotlin/com/theoriacodex/app/media/admission/MediaAdmissionTest.kt`: `a reservation granted before its step comes holds its turn for one lease from the grant, then a waiting step starts (ADR 0234, 0339)`
