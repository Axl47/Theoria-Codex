# 0315. Rate limits survive a restart

Status: Accepted

## Context

A 429 holds its host for up to an hour (ADR 0050), but the hold lived only in memory. Android kills the
app in the background often, and every cold start during a limit sent the startup health check and the warm-up HEAD
requests straight back to the limited host, which providers count against the limit and answer by lengthening it.

## Decision

- Active rate limits, and only those, are saved in `rate_limits.json`, each host with its expiry and whether the hold covers its subdomains, in no-backup
  storage (`persistRateLimits`), so a restored backup never carries a hold to another device. Other outages stay in
  memory: they clear on the next answer, and a stale one would hide a working site.
- The application owns the file, beside the one tracker, so a rebuilt container never starts a second writer. It is
  read on the IO dispatcher while the container is built, and merged before the container's stores are awaited, so
  before the startup feed prefetch, the health check, the warm-up and every background job. A missing, unreadable
  or corrupt file means no holds (an unreadable one is reported, a corrupt one set aside).
- A restored hold keeps its original expiry; it never starts a fresh window. It merges with any limit already recorded
  by the later expiry and the narrower reach (`restoreRateLimits`), since only an answered ownership question narrows a hold, drops expired entries and keys that are not normalized hosts, stops counting the host as working, and is
  clamped to an hour from now, so a clock moved backward cannot hold a site longer than one 429 could.
- One writer per process starts only after the merge, so an empty start never overwrites stored holds. On a change
  to the outages it writes the file atomically if a host is held or released, a hold's reach changes, a hold moves at least a minute later, or
  any hold is shorter than the file says, so a run of picture 429s during a hold costs no disk writes. The writer compares
  with what the restore read, so a hold the restore dropped or shortened is written back as soon as it starts. Expiry
  alone changes nothing, so an expired entry stays in the file until the next change or start. A failed write is reported and tried again on the next
  change. A start with nothing held and nothing stored writes nothing. A corrupt file is set aside, as for every JSON store.
- `Retry-After` may be seconds (with or without `+`) or an RFC 1123 date, read in one place (`retryAfterMs`) for the
  hold and for 5xx retries. A number too large to read holds for the full hour; a date in the past, a negative value,
  an obsolete date form or another time zone name gets the ordinary hold.

- Only a site test the user starts in Settings › Sites (Re-test, Test all or saving a new key) can end a hold early. It sends one plain home-page request to each held
  host of the site (`RateLimitRetry`), past the hold, and lifts the hold only on an answer other than 429;
  no answer keeps it, and so does a 429 met while the request was out. The site's own test runs after that. Everything else stays held while the request is out.

## Consequences

A kill during a limit no longer resets it. A 429 recorded against the wrong host (a captive portal) can be cleared with
Re-test; one against a shared host no site owns lasts its full time, at most an hour. A site whose home page answers while its
API still limits is held again by the first 429 of the test that follows. A hold recorded in the moment before a kill can be lost, since writes are
asynchronous; the next 429 records it again. Holds in the file v2.4.0 wrote, which names no reach, are not read, so updating in the middle of a limit forgets it once. Holding more outage kinds across restarts would need its own reason.

## Applies to

- `app/src/main/java/com/theoriacodex/app/di/PersistedRateLimits.kt`: `persistRateLimits`
- `app/src/main/java/com/theoriacodex/app/TheoriaApplication.kt`: `savedRateLimits`, `readiness`
- `core-sources/src/main/kotlin/com/theoriacodex/sources/http/SourceHttpClient.kt`: `retryAfterMs`
- `core-sources/src/main/kotlin/com/theoriacodex/sources/http/HostOutageTracker.kt`: `RateLimit`, `rateLimits`, `restoreRateLimits`, `lift`
- `core-sources/src/main/kotlin/com/theoriacodex/sources/http/RateLimitRetry.kt`: `RateLimitRetry`
- `app/src/main/java/com/theoriacodex/app/di/CustomSitesControllerImpl.kt`: `staysRateLimited`

## Guarded by

- `app/src/test/java/com/theoriacodex/app/di/PersistedRateLimitsTest.kt`: `a hold outlives the process with its original expiry (ADR 0315)`, `a shared host's hold still leaves its subdomains alone after a restart, a site's own hold still covers them (ADR 0315)`, `a missing or corrupt file means no holds, a corrupt one is set aside, and the next hold replaces it (ADR 0315)`, `stored holds are merged with a limit that arrived first and are never overwritten by an empty start (ADR 0315)`, `more 429s during a hold rewrite the file only when the hold moves a minute or more (ADR 0315)`, `a save that failed is made on the next change (ADR 0315)`, `a hold the restore shortened is written back, so a clock set back holds a site at most an hour in all (ADR 0315)`, `an ordinary start with nothing held writes nothing (ADR 0315)`
- `core-sources/src/test/kotlin/com/theoriacodex/sources/http/HostRateLimitHoldTest.kt`: `Retry-After is read as seconds or a date, never shorter than the floor for a shared host or longer than an hour (ADR 0315)`, `restored holds keep their expiry, merge with live ones by the later, and drop what is expired, too far ahead or not a host (ADR 0315)`, `a hold known to be one host's stays that way when a restored and a live hold meet (ADR 0315)`, `random records, restores, clears and passes leave every host the latest hold any of them asked for (ADR 0315)`, `a hold restored after a restart keeps the next request from reaching the host (ADR 0315)`, `two requests limited at the same moment both fail once and the longer Retry-After holds (ADR 0315)`
- `core-sources/src/test/kotlin/com/theoriacodex/sources/http/HostOutageTrackerTest.kt`: `a retry the user asked for reaches a held site once and lifts the hold only on an answer other than 429 (ADR 0315)`
- `app/src/test/java/com/theoriacodex/app/di/CustomSitesControllerImplTest.kt`: `testing a rate-limited built-in site asks once and tests it only when the limit is over (ADR 0315)`, `re-testing a rate-limited custom site asks each limited host once and probes only when none is limited (ADR 0315)`
- Left to prose: the restore being awaited before `awaitDurableStores` is ordering in `TheoriaApplication`'s readiness block; it was checked once on an emulator across a process restart, and no test pins it.
