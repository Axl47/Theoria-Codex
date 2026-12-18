# 0318. An admission reservation belongs to the download it was made for

Status: Accepted

## Context

A speculative spool open reserves its download's first turn before it attaches (ADR 0234), so the download keeps the place it had when it was planned. The reservation sat in one slot on the key's `AdmissionTransfer`, and the transfer outlives each download of the key: a cancelled download and the next one share it. Anything that asked for a turn on that transfer took whatever reservation was in the slot, and a held step dropped whatever was there (#1059). So a worker of a download its last reader had left, between its cancellation check and the admission lock, took a newer opener's reservation and gave it back on cancellation; and a hold probe of an old download dropped the new one's. Separately, the last reader leaving released only the old download's running turns: its queued step stayed in the queue until its coroutine woke, and a reopen in that moment found the transfer busy and reserved nothing. Each case cost the new download its place, never bytes or state.

## Decision

- A reservation is consumed or dropped only through its token. `AdmissionTransfer.withTurn(reservation)` takes the slot only when it holds that token's waiter, and the spool passes each download the token it claimed when it started (`SpoolTransfer`, `SpoolEntry.withTurn`, `TurnPacer`); a step that names no token, or a token already spent, queues a new waiter. A held step gives up only its own token.
- A reservation is owned by the opener's job from the moment it is made, and an opener already cancelled reserves nothing. When a download starts, the spool claims whatever live reservation the key holds (`AdmissionTransfer.claimReservation`): the claim replaces the opener's token with a fresh one bound to the download's job, so the opener's later `cancel` is a no-op and it does not matter which of several openers attaching together made it. `releaseAbandoned`, which the last reader's departure already calls, now removes every waiting step and the reservation whose job is cancelled, beside the running turns it removed before. `reserve` ignores such steps when it decides whether the transfer is busy.

| Owner | Replaced or cancelled when | What happens |
| --- | --- | --- |
| Opener's token, before attach | opener cancelled | the token is owned by the opener's job from the moment it is made, so a reopen reserves at once, before the cancelled opener wakes to cancel it |
| Opener's token, before attach | attaches to a running or finished download | opener cancels its token; the last consumer leaving drops the slot |
| Opener's token, before attach | several openers attach to one new entry together | whichever starts the download, the start claims the reservation for it |
| Opener's token, after attach | the download starts | the start claims the reservation: a fresh token bound to the driver's job replaces the opener's, and the driver's first step takes it in place |
| Driver's token | a step finds the entry held | that step drops its own token and queues afresh after the hold |
| Driver's token and queued steps | last reader leaves (ADR 0308) | driver cancelled and, in the same state change, its queued steps and unspent token leave the queue |
| Late step of a cancelled driver | runs after the cancellation reached its job | queues nothing |
| Late step of a cancelled driver | passed its check before cancellation reached it | it takes only its own token, never another download's, and its waiter leaves when its cancellation lands |
| Driver | ends, fails or is stopped | `finally` cancels its token (a no-op once spent) |

## Consequences

A reopen right after the last reader left keeps the place it reserved. One window stays: while the previous download has a step queued or running, `reserve` returns nothing, so if the last reader leaves between a reopen's reservation and its attach, the download the reopen starts queues at the back. That is the order the queue had before this change and it costs one place, once.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/media/admission/MediaAdmission.kt`: `MediaAdmission`, `AdmissionTransfer.withTurn`, `AdmissionTransfer.claimReservation`, `AdmissionReservation.bind`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/spool/MediaSpool.kt`: `MediaSpool`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/spool/SpoolEntry.kt`: `SpoolEntry.withTurn`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/spool/SpoolTransfer.kt`: `SpoolTransfer`

## Guarded by

- `media-kit/src/test/kotlin/com/theoriacodex/app/media/admission/AdmissionReservationOwnerTest.kt`: `seeded hand-offs, cancellations, holds, grants and late steps never take or drop another download's reservation, and a reopen after its opener or download was cancelled always reserves its place (ADR 0234, 0318)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/spool/MediaSpoolPriorityTest.kt`: `a speculative reopen right after the last reader left keeps the place it reserved, while the cancelled download's queued step has not yet woken (ADR 0234, 0318)`, `when speculative opens of a new file attach together, the download starts with the reservation one of them made, whichever reaches the spool first (ADR 0234, 0318)`
