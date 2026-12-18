# 0321. A spool response that ends short counts as a failed try unless it made real progress

Status: Accepted

## Context

The spool fails an entry after four failed tries in a row (`SpoolPolicy.maxFailures`, ADR 0232, 0233), and before this change a single committed byte reset that count. A response that ended early after writing new bytes was not a failed try at all: the transfer simply continued from its prefix. A host that answers at once, sends a few new bytes and then drops or ends the connection on every request therefore never reached the bound (#1106). The trickle rule (ADR 0233, #744) does not catch it either, because it counts only time spent inside body reads, and such a host spends almost none: at a few hundred bytes per request it takes thousands of requests to reach 120 s of reads.

A slow but honest host looks different. It keeps a connection open and streams, so it fails no try at all, however slow it is; the trickle rule alone bounds it, at about 550 bytes a second (64 KiB in 120 s of reads). An honest host that does cut connections, such as a mobile link that drops or a CDN that caps response length, still brings tens of KiB or more per connection: even at the trickle floor, a connection that lives the 120 s window carries 64 KiB.

## Decision

- A response that ends before its claim is done counts as a failed try (`SpoolState.endOfStream` → `attemptFailed`). This applies to a range, and to a sequential response whose length is known. A sequential response of unknown length that ends still sets the length, as before.
- A failed try counts toward the bound only if it did not make real progress. Real progress means its own response wrote `SpoolPolicy.trickleBytes` (64 KiB) of new bytes, or the transfer as a whole committed that much since the last failed try, which covers ranges running in parallel. A failed try with real progress starts the count again at one; a committed byte no longer resets it.
- The progress bound reuses the trickle rule's 64 KiB, so both rules draw the line in the same place. A host that delivers at least as much per connection as the slowest download the spool accepts keeps going. One that delivers less fails as `Transport` after four tries in a row.

## Consequences

A host that drops after a few new bytes every time costs four requests and then fails the entry, instead of thousands. A host that ends every response after 64 KiB or more still finishes the file, one response at a time (16 requests for 1 MiB in the test). A host that alternates a few short responses with one that brings 64 KiB also keeps going; that is the same progress the trickle floor demands. The replaying host in `MediaSpoolTest` now fails one request earlier, since its last short end counts as well.

Cross-source parity: the rule lives in `SpoolState`, so it applies to every file the spool downloads, whichever source supplied the post, Custom Sites included. Downloads outside the spool (Media3 playback, the image client) have their own retry rules and are not affected.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/media/spool/SpoolState.kt`: `SpoolState.endOfStream`, `SpoolState.attemptFailed`, `SpoolState.commit`

## Guarded by

- `media-kit/src/test/kotlin/com/theoriacodex/app/media/spool/SpoolStateTest.kt`: `a response that ends short counts as a failed try unless the requests since the last failure brought the progress bound, so a host that drops after a few new bytes every time fails the entry (ADR 0232, 0233, 0321)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/spool/MediaSpoolRefusalTest.kt`: `a host that ends every response after a few new bytes fails the entry after four tries, and one whose every response brings the progress bound finishes (ADR 0233, 0321)`
