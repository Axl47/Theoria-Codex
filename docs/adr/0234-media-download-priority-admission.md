# 0234. Media downloads take a turn per step, ordered by what each consumer is right now

Status: Accepted

## Context

The Viewer limited neighbour prefetch with one two-permit semaphore (ADR 0226). A prefetch held its permit for the whole file, so two slow 50 MB neighbour GIFs, which may take up to their 120 s download timeout, blocked every image and video prefetch behind them for as long as they ran. The order was first come, first served, so a distant page could also take the permit the next swipe needed.

Ugoira archive downloads share slots ranked by role (ADR 0230), but the role is fixed when a request joins a shared download, so it cannot follow a consumer whose role changes, such as a swipe neighbour that becomes the open page (#679).

## Decision

- `MediaAdmission` grants turns to steps. A step is one unit of download work that runs to completion once granted: a chunk of bytes, or one small file. Callers ask per step (`withTurn`), not per file, so the order is decided again at every step.
- A step belongs to an `AdmissionTransfer`, one download that several consumers may share. Each consumer joins with an `AdmissionRole` and can change it at any time; the transfer's role is the highest among its open consumers, read live at every grant decision. Changing a consumer's role re-orders a waiting step in place, without asking again, and a step whose role rises onto the screen starts at once. The roles, highest first: `ACTIVE` (the open page), `VISIBLE_CARD`, `NEXT_SWIPE` (one page away), `DISTANT_PREFETCH`. Nothing names a source; any source that downloads through a transfer, Custom Sites included, gets the same order.
- On-screen roles (`ACTIVE`, `VISIBLE_CARD`) never wait and never count against the limit, so admission never stands between the user and what is on screen, and the open page's parallel ranges are never blocked. Media3 playback does not go through admission at all.
- Speculative roles share `MEDIA_ADMISSION_TURNS` (2) turns across the whole process, not per host: ADR 0226 found that hosts cap throughput per connection rather than per client, rate-limited hosts are handled by 429 backoff, and the number keeps the previous permit count, which bounds how much bandwidth speculative work takes from the open page. It is untuned.
- Waiting speculative steps go by role, then first come, first served. A step overtaken by `MEDIA_ADMISSION_MAX_BYPASSES` (3) steps that asked after it goes next. Later steps never pass a waiting step of a higher role, so a distant step can overtake a waiting next-swipe step only once, and only if it asked first.
- Worst-case wait: a speculative step that finds `E` steps already waiting starts after at most `E + 3` other grants. While fewer than `MEDIA_ADMISSION_MAX_SPECULATIVE_IN_FLIGHT` speculative steps run past their lease, every lease frees both turns, so it starts within `ceil((E + 3 + 1) / 2) × 4 s`: 8 s for a lone waiter, 12 s behind two. The spool decides from this bound whether a waiting transfer pauses its socket or drops and resumes it.
- A turn counts for at most `MEDIA_ADMISSION_STEP_LEASE_MS` (4 s), about one 2 MiB chunk at the 0.6 MB/s single-connection low ADR 0226 measured. A step still running after that keeps going but stops holding a turn. Until the growing spool lands, this is what keeps a whole-file GIF from holding a turn for minutes. Once steps are chunks, it is a safety net for a stuck chunk; the order never depends on it. Steps past their lease still count toward `MEDIA_ADMISSION_MAX_SPECULATIVE_IN_FLIGHT` (4, twice the turns, untuned), which caps the connections overdue steps can add. Known limit before the spool: the Viewer prefetches up to six neighbour GIFs, so four slow whole-file GIFs past their lease block a new speculative step until one of them ends.
- Cancelling a step while it waits, while it holds a turn, or as its turn is granted frees the turn.
- What a turn covers in the Viewer: an image prefetch, its thumbnail warm included, is one step; a video prefetch is one step, the head of up to `VIEWER_VIDEO_PREFETCH_BYTES` and then the trailing movie span, which cannot be separate steps because the span is found from the cached head; an ugoira warm is one step; a GIF prefetch is one step for the whole file until the growing spool takes each chunk through admission. Decoding a downloaded image takes no turn.
- The Viewer gives each prefetch its own transfer and consumer. The role follows the request's distance from the current page (0 is `ACTIVE`, 1 is `NEXT_SWIPE`, farther is `DISTANT_PREFETCH`) and is updated at every `QueuePrefetch`. A neighbour GIF download that continues when its page becomes current (ADR 0226) turns `ACTIVE`, so it stops holding a prefetch turn. A neighbour GIF still asks for a turn only once the current page has settled.
- No feed download goes through admission yet: feed cards load through Coil, which keeps its own pipeline until the spool fetcher joins it, so `VISIBLE_CARD` has no caller today.
- The process shares one instance, `MediaAdmission.shared`, because there is one network and the instance has no dependencies or lifecycle. Every caller takes the instance as a parameter (`ViewerViewModel`, defaulting from its factory), so tests script their own and moving it into the app container later changes only the default.
- Ugoira can move onto this by giving each player and warm its own consumer on the post's shared transfer. Ugoira also caps archive downloads at three even for visible cards; that cap would stay beside admission as its own limiter around the archive download, or as a per-transfer cap, rather than becoming a role rule.

## Consequences

A slow neighbour GIF delays other prefetch by at most one lease, and a neighbour that becomes the open page stops competing with prefetch without restarting. More than two speculative downloads can run at once while steps overrun their lease, up to four.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/media/admission/MediaAdmission.kt`: `MediaAdmission`, `AdmissionTransfer`, `AdmissionConsumer`, `AdmissionRole`, `MEDIA_ADMISSION_TURNS`, `MEDIA_ADMISSION_MAX_SPECULATIVE_IN_FLIGHT`, `MEDIA_ADMISSION_STEP_LEASE_MS`, `MEDIA_ADMISSION_MAX_BYPASSES`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerViewModel.kt`: `launchPrefetch`, `withTurnWhileCurrentSettled`, `queuePrefetch`, `prefetchConsumers`, `VIEWER_NEXT_SWIPE_DISTANCE`

## Guarded by

- `media-kit/src/test/kotlin/com/theoriacodex/app/media/admission/MediaAdmissionTest.kt`: `waiting steps go by role, first come first served within a role, and on-screen steps never wait (ADR 0234)`, `a role change while waiting re-orders the queue in place, and a waiter promoted on screen starts at once (ADR 0234)`, `a shared transfer waits at its highest open consumer's role (ADR 0234)`, `a waiter is overtaken by at most three later steps, and later low-priority steps never pass a waiting higher one (ADR 0234)`, `under a steady stream of higher-priority steps a waiter behind two others starts within three leases (ADR 0234)`, `a slow step stops holding its turn after one lease, up to four speculative steps in flight (ADR 0234)`, `cancelling a step while it waits, while it holds a turn, or as its turn is granted releases the turn (ADR 0234)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerViewModelPrefetchTest.kt`: `two slow neighbour GIF downloads delay a video and an image prefetch by at most one step lease (ADR 0234)`, `a neighbour GIF download whose page opens keeps going and gives its prefetch turn to the next neighbour at once (ADR 0234)`
