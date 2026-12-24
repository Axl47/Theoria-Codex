# 0351. Every spool request has a connection of its own, and a range is at most 1 MiB

Status: Accepted

## Context

A big GIF in the Viewer started within seconds and then waited about ten seconds for each tenth of a second of motion, on a phone on home Wi-Fi. Its image host speaks HTTP/2, over which OkHttp sends every request to a host on one connection. The open page's GIF, every visible feed card, the neighbours and the pictures of that host therefore shared one TCP connection, and one lost packet stopped all of them until it was sent again. Parallel ranges could not help, so the spool did not send any there (ADR 0226). Videos already ask for HTTP/1.1 for the same reason (`videoHttpClient`).

On a computer on the same Wi-Fi, one connection to that host was usually fast and sometimes not: a 51.8 MB GIF took 4.6 s on one connection, 23.6 s on another and 4.6 s over four. A simulated link reproduced the fault with the real spool: 80 ms round trip, 10 MB/s, a window that halves on loss, and a 20 MB GIF of 5.12 s opened while three 20 MB cards of the same host load. Times are the range over three to seven runs, in seconds; where the loss differs, the rows pair the nearest rates that were run:

| Packet loss | Connections | First motion | Holds in the first loop | Whole file |
| --- | --- | --- | --- | --- |
| None | One, HTTP/2 | 1.2 to 8.9 | 2 each, 1.4 to 7.2 held | 12.1 to 13.7 |
| None | Own, 1 MiB ranges | 3.9 to 4.1 | None, once 0.3 | 7.2 to 7.8 |
| 0.02 to 0.05% | One, HTTP/2 | 1.2 to 36 | 3 each, 9.7 to 33 held | 36 to over 60 |
| 0.03% | Own, 1 MiB ranges | 2.1 to 4.3 | None | 4.4 to 6.3 |
| 0.5% | One, HTTP/2 | Failed twice, 55 once | One, 3.5 held | Failed twice, over 60 once |
| 0.3% | Own, 1 MiB ranges | 2.9 to 4.0 | 1 or 2 each, 1.8 to 3.6 held | 9.3 to 12.2 |

## Decision

- The spool's client speaks only HTTP/1.1 (`MediaSpool`), so every request that runs has a connection of its own. This covers every file the spool downloads, whatever its source, Custom Sites and Ugoira archives included, and needs no list of hosts.
- The open page's ranges therefore run on every host that serves them, with the rules of ADR 0226, 0232 and 0233 unchanged: at most four connections, only for the open page, a strong validator on each range, and a refused range that pauses and then stops the ranges without marking the site.
- A range is at most 1 MiB (`SpoolPolicy.maxChunk`), down from 2 MiB. Readers see only the contiguous prefix, so with four connections up to three ranges of finished bytes wait behind the lowest one. At 1 MiB, the first motion of a 20 MB GIF came at 1.6 to 1.8 s instead of 2.2 to 2.4 s with nothing else loading, and the whole file at most 0.3 s later.
- Rejected: 512 KiB ranges, which start motion another 0.3 to 0.5 s sooner alone but need 40 requests instead of 22 for 20 MB and held more when cards competed.
- Rejected: letting the first stream run further before the ranges begin. Motion started at 1.0 s and then held for about 0.5 s, because the opening stream was faster than what followed it.

## Consequences

The first request to a host pays for its own connection, about two round trips, where it could join the images' HTTP/2 connection before. On a perfect link with nothing else loading, a 20 MB GIF moved at 1.7 s instead of 1.0 s and finished at 3.2 s instead of 4.0 s.

A grid of cards from one host opens one connection per card on screen, plus the speculative turns (ADR 0234). A host that limits connections usually counts each HTTP/2 request as one already, as nginx does. A 20 MB GIF opened in the Viewer costs 22 requests instead of one on a host that speaks HTTP/2.

The pace rule of ADR 0238 projects from the prefix, which ranges make grow in steps (#727). Replaying 72 recorded downloads through stricter rules, with a margin of 0.3 or 0.5 s, a rate cut to 80 or 70%, a larger first lead and a rate over the last second, never cut the start and the holds together by more than 4%, and mostly lengthened them. The rule therefore stays.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/media/spool/MediaSpool.kt`: `MediaSpool`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/spool/SpoolState.kt`: `SpoolPolicy.maxChunk`, `SpoolState.nextRange`

## Guarded by

- `media-kit/src/test/kotlin/com/theoriacodex/app/media/spool/SpoolConnectionsTest.kt`: `on a host that offers HTTP 2, a card's stalled download and the open page's stream and ranges each have a connection of their own (ADR 0351)`
- Left to prose: the times above come from a simulated link and a computer; how the phone's Wi-Fi behaves shows only on the phone.
