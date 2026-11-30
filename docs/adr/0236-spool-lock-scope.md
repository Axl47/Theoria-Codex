# 0236. The spool's global lock guards only its map and retention; slow work on one file waits behind that file's own lock

Status: Accepted

## Context

ADR 0233 ran attaching, detaching and eviction under one spool-wide lock. Work that can be slow ran inside it too: stopping a transfer joined its cancelled driver for up to `SPOOL_DRAIN_MS` (250 ms, cut from 5 s in #710), a new entry copied its seed from Coil's disk cache (up to 64 MiB), and retiring an entry waited on the entry's monitor while a worker finished a part-file write or a publish. Every `open` needs that lock, including the one for a feed card that has just scrolled into view, so one file's slow drain, seed or write delayed every other file (#709). A driver stuck where cancellation cannot reach, such as a blocking DNS lookup, also kept its range workers' admission turns after the spool gave up on it (#709 N2), and `retire()` waited on the worker monitor under the global lock (#709 N3).

## Decision

- Each key has its own lock (`SpoolKeyLocks`). Everything that changes one key's entry or files runs while holding it: finding or replacing the entry, retiring a replaced entry, creating a new entry with its seed copy, stopping the driver when the last lease leaves, dropping an entry, purging an evicted or cleared key. Two opens of one key therefore still see one entry, and a key's replacement is still fenced: it starts only after the old entry's retirement (its monitor wait) and its driver's drain end.
- The global lock guards only the entry map, the current-page keys and the retention decision. Its blocks cannot suspend: `MediaSpool.locked` takes a plain lambda, so no drain, seed, monitor wait or other key's lock can be awaited under it. The order is always key lock, then global lock, never the reverse.
- Eviction decides under the global lock and claims each evicted key with a non-blocking `tryLock`. A key whose lock is held (an attach seeding, a detach draining) is skipped this round, so `entries[key]` and the key's files only ever change under that key's lock. The claimed keys are retired and their files deleted after the global lock is released. `settle` drops a failed idle entry the same way; when its key is busy, the holder already cleans up (an attach retires a failed entry, a detach drops one that cannot resume).
- A key's `AdmissionTransfer` (ADR 0233) is forgotten only when the key has no entry, no consumer, and its key lock is free, and an attach checks that it is still active right after taking the key lock. An open cancelled while it seeds closes its consumer but still holds the key lock, so its transfer stays, and a later open of the same key joins that same transfer instead of a new one that the published entry's driver would never ask for turns on.
- `clear` takes each known key's lock in turn and purges the keys without a lease or a running request. `byteCount` lists the directory without any lock.
- A driver abandoned at the drain limit gives back the admission turns its blocked workers hold (`AdmissionTransfer.releaseAbandoned`): every running turn of that transfer whose coroutine is cancelled. Turns record the job that acquired them. The release only removes, so calling it twice, or the abandoned worker's own release when its blocking call finally returns, is harmless. A transfer's reservation needs no separate release: a stuck worker always holds a turn it acquired, which takes the reservation first, and a reservation still unclaimed is given up when the last consumer leaves (ADR 0234) or taken by the next driver of the same key.
- What stays in the product: `SpoolLockObserver`, a constructor parameter that defaults to `SpoolLockObserver.None`. `MediaSpool` reports the wait and hold of every global and key lock acquisition, and the duration of seed copies, drains and retirement fences, as `SpoolLockSite` values with numbers only. Nothing in the app passes an observer; only the opt-in device bench `SpoolLockBenchDeviceTest` (`-e spoolLockBench true`) does. The cost when unobserved is two clock reads per acquisition.

## Consequences

A card that scrolls into view waits for the global lock only behind map updates and retention decisions,. The same key still waits for its own drain or seed, as before: a card that opens a key whose last lease has just left (its preload, say) waits up to `SPOOL_DRAIN_MS` for that drain when a worker is stuck in code cancellation cannot reach (#714). An eviction can skip a busy key and leave the spool over budget until the next detach or settle re-evaluates it. Releasing turns by cancelled job can also free, a few milliseconds early, the turn of a worker of the same transfer that a version change cancelled and that is unwinding normally; admission briefly runs one more speculative step than its limit, never fewer.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/media/spool/MediaSpool.kt`: `MediaSpool`, `MediaSpool.open`, `MediaSpool.clear`, `MediaSpool.byteCount`, `SpoolLockObserver`, `SpoolLockSite`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/spool/SpoolKeyLocks.kt`: `SpoolKeyLocks`, `SpoolKeyHold`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/admission/MediaAdmission.kt`: `AdmissionTransfer.releaseAbandoned`

## Guarded by

- `media-kit/src/main/kotlin/com/theoriacodex/app/media/spool/MediaSpool.kt`: `private suspend fun <T> locked(site: SpoolLockSite, block: () -> T): T`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/spool/MediaSpoolLockScopeTest.kt`: `a drain that waits on one key's driver does not delay opening another key (ADR 0236)`, `a seed copy still running for one key does not delay opening another key (ADR 0236)`, `two opens of one key that arrive while it seeds share one entry and one seed (ADR 0233, 0236)`, `two opens of one key that arrive while its driver drains wait for the drain and then share one entry (ADR 0233, 0236)`, `a driver abandoned at the drain limit gives back the turns its blocked ranges hold (ADR 0234, 0236)`, `retiring an entry waits for its writer outside the spool lock, and a reopen of that key waits for the fence (ADR 0233, 0236)`, `an open cancelled while it seeds cannot leave a later open of the same key on a forgotten admission transfer (ADR 0233, 0236)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/admission/MediaAdmissionTest.kt`: `an abandoned transfer gives back the turns its cancelled steps still hold, harmlessly when asked twice, and never a live step's turn (ADR 0234, 0236)`
