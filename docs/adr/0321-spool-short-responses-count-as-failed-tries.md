# 0321. A spool response that ends short counts as a failed try unless it made real progress

Status: Accepted

## Context

The spool fails an entry after four failed tries in a row (`SpoolPolicy.maxFailures`, ADR 0232, 0233), and before this change a single committed byte reset that count. A response that ended early after writing new bytes was not a failed try at all: the transfer simply continued from its prefix. A host that answers at once, sends a few new bytes and then drops or ends the connection on every request therefore never reached the bound (#1106). The trickle rule (ADR 0233, #744) does not catch it either, because it counts only time spent inside body reads, and such a host spends almost none: at a few hundred bytes per request it takes thousands of requests to reach 120 s of reads.

A slow but honest host looks different. One that keeps its connection open fails no try, however slow it is, and only the trickle rule bounds it, at about 550 bytes a second. One that cuts connections, a mobile link that drops or a CDN that caps response length, still brings some seconds of its rate per connection. At the trickle floor, a connection that lives 30 s carries about 16 KiB; 2 KB/s dropping every 30 s carries 60 KB; 1 KB/s stalling out every 20 s carries 20 KB; a CDN cap is 64 KiB or more.

## Decision

- A response that ends before its claim is done counts as a failed try (`SpoolState.endOfStream` → `attemptFailed`). This applies to a range, and to a sequential response whose length is known. A sequential response of unknown length that ends still sets the length or restarts, as before.
- A failed try that made real progress counts as the first of a new run instead of adding to the old one. Real progress means its own response wrote `SpoolPolicy.progressBytes` (16 KiB) of new bytes, or the transfer as a whole committed that much since the last failed try, which covers ranges running in parallel. Bytes a resume reads again are not new and never count. A committed byte alone no longer resets the count.
- The last reader leaving clears the count, so a reopen of a kept partial starts fresh, as any commit used to make it.
- 16 KiB is the trickle floor over a 30 s connection: every case above keeps going, while a host that brings a few hundred bytes per connection fails as `Transport` after four tries in a row.

## Consequences

A host that drops after a few new bytes every time costs four tries and then fails the entry, instead of thousands; a try is one request, or up to `maxConnections` when ranges run in parallel and fail together (ADR 0233). A host that ends every response after 16 KiB or more still finishes the file, one response at a time (64 requests for 1 MiB in the test). A host slower than the trickle floor that also cuts every connection within 30 s now fails after four short tries, where it used to retry until the trickle rule caught it; that host is below the floor the spool already accepts. A file smaller than 16 KiB whose host cuts every response also fails after four tries. In `MediaSpoolTest`, the replaying host now fails one request earlier: its first response wrote 100,000 bytes but ended short, so it is now a failed try with progress, counted as the first of four.

Cross-source parity: the rule lives in `SpoolState`, so it applies to every file the spool downloads, whichever source supplied the post, Custom Sites included. Downloads outside the spool (Media3 playback, the image client) have their own retry rules and are not affected.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/media/spool/SpoolState.kt`: `SpoolPolicy.progressBytes`, `SpoolState.endOfStream`, `SpoolState.attemptFailed`, `SpoolState.commit`, `SpoolState.detach`

## Guarded by

- `media-kit/src/test/kotlin/com/theoriacodex/app/media/spool/SpoolStateTest.kt`: `a response that ends short counts as a failed try unless the requests since the last failure brought the progress bound, so a host that drops after a few new bytes every time fails the entry, and a reopen starts a fresh count (ADR 0232, 0233, 0321)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/spool/MediaSpoolRefusalTest.kt`: `a host that ends every response after a few new bytes fails the entry after four tries, the last two after pauses of 500 ms and 1 s, and one whose every response brings the progress bound finishes (ADR 0233, 0321)`
