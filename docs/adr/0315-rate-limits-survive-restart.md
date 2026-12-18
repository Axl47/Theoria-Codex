# 0315. Rate limits survive a restart

Status: Accepted

## Context

A 429 holds its host for ten minutes up to an hour (ADR 0050), but the hold lived only in memory. Android kills the
app in the background often, and every cold start during a limit sent the startup health check and the warm-up HEAD
requests straight back to the limited host, which providers count against the limit and answer by lengthening it.

## Decision

- Active rate limits, and only those, are saved as a map of host to expiry in `rate_limit_holds.json` in no-backup
  storage (`PersistedRateLimits`), so a restored backup never carries a hold to another device. Other outages stay in
  memory: they clear on the next answer, and a stale one would hide a working site.
- The application owns the file, beside the one tracker, so a rebuilt container never starts a second writer. It is
  read on the IO dispatcher as the container is built, alongside the other durable stores, and merged before the
  startup feed prefetch is scheduled; the health check and warm-up run later still. A missing, unreadable
  or corrupt file means no holds (a corrupt one is set aside).
- A restored hold keeps its original expiry; it never starts a fresh window. It merges with any limit already recorded
  by the later expiry (`restoreRateLimits`), drops expired entries and keys that are not normalized hosts, and is
  clamped to an hour from now, so a clock moved backward cannot hold a site longer than one 429 could.
- One writer per process starts only after the merge, so an empty start never overwrites stored holds; it writes the
  file atomically whenever the set of active limits changes, and a failed write is reported and retried on the next
  change. A start with nothing held writes nothing.
- `Retry-After` may be seconds or an HTTP date. A number too large to read holds for the full hour; a date in the past,
  a negative or an unreadable value gets the ordinary hold.

## Consequences

A kill during a limit no longer resets it. A hold recorded in the moment before a kill can be lost, since writes are
asynchronous; the next 429 records it again. Holding more outage kinds across restarts would need its own reason.

## Applies to

- `app/src/main/java/com/theoriacodex/app/di/PersistedRateLimits.kt`: `PersistedRateLimits`
- `app/src/main/java/com/theoriacodex/app/TheoriaApplication.kt`: `rateLimits`
- `app/src/main/java/com/theoriacodex/app/di/TheoriaAppContainer.kt`: `awaitDurableStores`
- `core-sources/src/main/kotlin/com/theoriacodex/sources/http/HostOutageTracker.kt`: `rateLimits`, `restoreRateLimits`, `retryAfterMs`

## Guarded by

- `app/src/test/java/com/theoriacodex/app/di/PersistedRateLimitsTest.kt`: `a hold outlives the process with its original expiry (ADR 0315)`, `a missing or corrupt file means no holds, and the next hold replaces it (ADR 0315)`, `stored holds are merged with a limit that arrived first and are never overwritten by an empty start (ADR 0315)`, `an ordinary start with nothing held writes nothing (ADR 0315)`
- `core-sources/src/test/kotlin/com/theoriacodex/sources/http/HostRateLimitHoldTest.kt`: `Retry-After is read as seconds or a date, never shorter than the floor or longer than an hour (ADR 0315)`, `restored holds keep their expiry, merge with live ones by the later, and drop what is expired, too far ahead or not a host (ADR 0315)`, `random records, restores, clears and passes leave every host the latest hold any of them asked for (ADR 0315)`, `concurrent records and restores on real threads keep the latest hold for every host (ADR 0315)`, `a hold restored after a restart keeps the next request from reaching the host (ADR 0315)`, `two requests limited at the same moment both fail once and the longer Retry-After holds (ADR 0315)`
- Left to prose: that the file is read before the startup feed prefetch is ordering inside `awaitDurableStores`, not guarded by a test.
