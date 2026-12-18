# 0308. The last reader leaving stops a spool download without waiting for its driver

Status: Accepted

## Context

When a key's last lease left, the spool cancelled its transfer and then waited for the driver to exit, up to `SPOOL_DRAIN_MS` (250 ms), before it decided whether to keep or drop the entry. An open of the same key waited behind that. A driver stuck where cancellation cannot reach, such as a blocking DNS lookup, made a card that had just released its own preload wait the whole quarter second: 263 ms at p99 on the Android 16 emulator, with a 1.5 s uninterruptible lookup on every other key (#714). The wait bought nothing there, since an entry whose driver had not exited was dropped. It existed so that no new driver would inherit claims a worker still held.

## Decision

- The last lease leaving cancels the driver and drops every claim in one state change (`SpoolState.detach`), under the spool's state lock. Nothing waits for the driver or its workers.
- In the same block the entry is kept or dropped. It stays the key's entry if it is `Complete`, or a partial with a strong validator; otherwise it leaves the map and is buried as a doomed entry (ADR 0237). A reopen therefore attaches at once, or prepares a new entry beside the burial.
- A cancelled driver may still be running when the next one starts, so their requests can overlap until the old one's blocking calls return. It can change nothing the next one reads: every state change and every file write names a claim the state no longer holds.
- It can record no new claim either. `SpoolTransfer` claims only while it is not cancelled, checked inside the compare-and-set that records the claim, and the last reader's departure advances the claim counter. Without that the state after a close and a reopen would equal the state before them, and a claim computed before the close would still be accepted.
- Admission turns held by the cancelled workers are released at once (`AdmissionTransfer.releaseAbandoned`).
- A cancelled driver does not settle when it exits. Whoever cancelled it already scheduled retention (the last reader, a discard) or left it nothing to do (a replaced entry is already out of the map), and a settle from a driver that ends after `awaitQuiescent` returned would start a retention pass nobody waits for: one that lists the directory again during a clear, or counts the next download's empty file and evicts a cached one (#1166).
- A kept partial's older versions are deleted outside the state lock, since the driver may have been cancelled before it saw its version change. A finished file does this when it is published, and waiting on the entry's monitor for a publication would hold up the closing reader.

Stopping a transfer whose entry is discarded or replaced still waits for the driver, up to `SPOOL_DRAIN_MS`.

## Consequences

An open never waits for the download its key's last reader left. A stuck driver costs a socket until its blocking call returns. A cancelled driver can still finish publishing a `Complete` entry, which changes no byte the state does not already name. `MediaSpool.awaitQuiescent` does not wait for cancelled drivers, which hold no claim.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/media/spool/MediaSpool.kt`: `MediaSpool`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/spool/SpoolState.kt`: `SpoolState.detach`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/spool/SpoolTransfer.kt`: `SpoolTransfer`

## Guarded by

- `media-kit/src/test/kotlin/com/theoriacodex/app/media/spool/MediaSpoolLockScopeTest.kt`: `a reopen right after the last reader left resumes the partial without waiting for a driver stuck in its body (ADR 0233, 0308)`, `a reopen of a key whose only request is stuck before it answers starts again at once (ADR 0308)`, `the last close gives back at once the turns of ranges that ignore cancellation (ADR 0234, 0236, 0308)`, `retiring an entry waits for its writer outside the spool lock, and neither another key nor a reopen of that key waits for it (ADR 0233, 0236, 0308)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/spool/SpoolStateTest.kt`: `a claim computed before the last reader left is never recorded after the next one arrives (ADR 0308)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/spool/MediaSpoolCoordinatorTest.kt`: `the last close of a complete entry whose driver has not exited gives back its turns at once (ADR 0236, 0308)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/spool/MediaSpoolOwnershipTest.kt`: `a detach never waits for a driver that ignores cancellation, another key attaches, and the abandoned writer adds nothing to the kept partial (ADR 0233, 0308)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/spool/MediaSpoolRetentionTest.kt`: `a download stopped by its last reader runs no retention when it ends after the spool went quiet (ADR 0236, 0308)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/spool/MediaSpoolStressTest.kt`: `random opens and reopens, role changes, holds, cancellations, stuck lookups, version changes, stalls and 429s leave no stranded claim, reservation, response or part file, and the next open completes (ADR 0233, 0234, 0308)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/spool/MediaSpoolOwnershipTest.kt`: `a resumable entry whose driver ignores cancellation is resumed beside it, so reopening it completes while the old body is still blocked (ADR 0233, 0308)`
