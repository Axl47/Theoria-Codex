# 0228. An episode starts from its first usable stream, resumes without its opening, and buffers the next episode behind it

Status: Accepted

## Context

An Aniyomi episode waited for every server and every video of every server (two `awaitAll` barriers, ADR 0055) before anything played, so one slow server held playback for its whole 6 s limit, and a server whose videos each need their own address lookup held it for the slowest one. The next episode was looked up once the current one passed 85 % watched and then started in a new player from nothing. Issues #301 and #314.

## Decision

- Streams arrive as they resolve. `AniyomiStreams.updates` emits the episode's streams each time the list a viewer should see grows, in the order ADR 0055 gives them; `of` is its last emission, so the final list, its failures and its error report are unchanged. Each video of a server joins as its address resolves, without waiting for its sibling videos.
- The first list waits only for servers listed before the one that answered (the source's own preference), and for at most `PREFERRED_HOLD_MS` (1 s) after the first video arrives (`Board.released`). One second is a fraction of the 6 s a slow server may take, and short enough that a faster but less preferred server is not a noticeable delay; after it, whatever has resolved plays and the preferred server joins the picker when it answers.
- `SeriesSource.mediaUpdates` and `ViewerPostResolver.resolveUpdates` carry these lists to the Viewer; sources without servers answer once. The Viewer starts the first post that offers the stream the user picked by hand for the session (`firstOffering`), else the first post. Later posts only add streams: `withLateStreams` keeps the page's load, readiness and lookup time, and pins the stream already playing by its label. `ViewerVideoKey` therefore names the links' lookup time (`linksResolvedAtMs`) rather than the stream list, so a joining server keeps the player while fresh links still replace it, and recovery falls back over the labels the page has now (`currentLabels`), joined servers included. A recovery (ADR 0167) cancels the lookup still streaming in, since its newer links supersede it.
- An in-progress or partial `EntryMedia` (any emission before the last) is not a result: only `media`, `resolve` and `of`, which return the last emission, may be cached or recorded.
- A resume starts the stream at its offset before it prepares (`setMediaSource(source, startMs)`), instead of seeking after. Measured with Media3 1.11.1 against a local HLS fixture, the old seek after `prepare()` already skipped the segments before the offset (`0b-raw/resume-probe-old-code.txt`); starting at the offset keeps that and saves the seek. An episode within its near-end window still restarts from the beginning.
- The next episode is looked up once the time left in the current one, at its playback speed, is `viewerNextEpisodeLeadMs`: `VIEWER_NEXT_EPISODE_BUFFER_MS` (50 s) to buffer, plus twice the last lookup's time (at least `VIEWER_NEXT_EPISODE_MIN_RESOLUTION_MS`, 6 s) and one progress interval for the lookup itself, scaled by the speed.
- Once the next episode is resolved, and only when it has no saved position (one watched partway prepares at its offset as before, since a playlist item can only be buffered from its start), its stream (the session's choice for it) is appended to the current player's playlist (`queueNext`) with `pauseAtEndOfMediaItems`, so ExoPlayer buffers it while the current one plays. The current episode then ends at the end of its item (`PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM`), which counts as completion, and its progress and tracks never see the next one's content. Its player is parked for `VIEWER_EPISODE_HANDOFF_MS` (2 s), which covers the pager composing the next page; that page's player claims it (`ViewerEpisodeHandoff.claim`) when the request matches, seeks into item 2 at its own start position and drops item 1, so it plays without a new connection. A parked player that is not claimed is released. A claim resets what `recycle` would (scrubbing, track overrides), so the next episode picks its own tracks and the user's choice is applied again (ADR 0167). The queue follows the lease, not the player object, since the pool can hand the same player to a retry.
- A manual episode or server change, a repeat mode, or a changed choice replaces or removes the queued item, and a player released for any other reason drops it, so a stale next episode never plays. The media session withholds next, previous-item and seek-to-item commands and ignores them (`VIEWER_SESSION_WITHHELD_COMMANDS`), so an outside controller cannot play the queued episode while the Viewer still shows the current one. An error in the queued item only surfaces when it plays, so the claim checks the player and falls back to a fresh player rather than hand on a failed one.

## Consequences

Playback starts with the first usable server instead of the slowest, and the server picker can grow during the first seconds. A preferred server slower than 1 s no longer plays first, but stays in the picker. The next episode costs one buffered stream's data before the current one ends. The handoff saves the next episode's requests, not the seek: moving into item 2 still flushes the renderers, so on an emulator with a local fixture the pause between episodes was about 160 ms against 170 ms for a cold start, and the saving grows with the provider's latency.

## Applies to

- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/AniyomiStreams.kt`: `updates`, `of`, `Board`, `released`, `PREFERRED_HOLD_MS`, `Limits.preferredHoldMs`
- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/AniyomiSeriesSource.kt`: `mediaUpdates`
- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/ExtensionCalls.kt`: `flowing`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/series/Series.kt`: `SeriesSource.mediaUpdates`
- `app/src/main/java/com/theoriacodex/app/series/SeriesReader.kt`: `resolveUpdates`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerViewModel.kt`: `ViewerPostResolver.resolveUpdates`, `launchResolution`, `firstOffering`, `viewerNextEpisodeLeadMs`, `VIEWER_NEXT_EPISODE_BUFFER_MS`, `VIEWER_NEXT_EPISODE_MIN_RESOLUTION_MS`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/state/ViewerLateStreams.kt`: `receivesLateStreams`, `withLateStreams`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerVideoRecovery.kt`: `ViewerVideoKey`, `ViewerVideoRecovery`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerMediaSession.kt`: `createViewerMediaSession`, `VIEWER_SESSION_WITHHELD_COMMANDS`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerNextEpisode.kt`: `ViewerNextEpisode`, `nextEpisodeAfter`, `ViewerQueuedEpisode`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerVideoPlayer.kt`: `ViewerStartedPlayback`, `startMs`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/ViewerEpisodeHandoff.kt`: `ViewerEpisodeHandoff`, `queue`, `parks`, `claim`, `forget`, `VIEWER_EPISODE_HANDOFF_MS`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/ViewerVideoPlayerPool.kt`: `acquire`, `queueNext`, `recycle`

## Guarded by

- `extension-host/src/test/kotlin/com/theoriacodex/extensionhost/AniyomiStreamsTest.kt`: `a slow preferred server holds the first stream back for one second, not its whole limit (ADR 0228)`, `a preferred server that answers first starts at once, and later servers join without holding it (ADR 0228)`, `videos of one server start as each resolves, the earlier listed one first (ADR 0228)`, `when every server fails the most useful failure is still the answer, in the servers' order, after the last one (ADR 0055, 0228)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerVideoRecoveryTest.kt`: `a fallback reaches a server that joined after the player started (ADR 0228)`
- `app/src/test/java/com/theoriacodex/app/viewer/ViewerPlatformPlaybackTest.kt`: `an outside controller cannot skip into the next episode queued behind the current one (ADR 0228)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerLateStreamsTest.kt`: `an episode plays from its first server while later servers join its list without changing what plays (ADR 0228)`, `a server picked by hand is waited for, while nothing else is (ADR 0228)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerWatchingTest.kt`: `the next episode is looked up once the time left in the current one, at its speed, is what buffering and a lookup need (ADR 0228)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerVideoStartTest.kt`: `an episode paused at the end of its item, with the next one queued behind it, has ended (ADR 0228)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerEpisodeScreenTest.kt`: `an episode rolls on into the next in the same player, which buffered it, and each keeps its own progress (ADR 0228)`, `a server that joins while an episode plays never rebuilds its player (ADR 0228)`, `a next episode watched partway is not buffered from its start, and opens where it was left (ADR 0228)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/ViewerEpisodeHandoffTest.kt`: `a resumed episode starts at its offset and never asks for the segment before it (ADR 0228)`, `the next episode buffers behind the current one and plays on in the same player without asking again or keeping its track choices (ADR 0228)`, `a changed or dropped next episode replaces or removes the queued item, and a switch away never hands the player on (ADR 0228)`, `a failing next episode never stops the current one, which ends as usual, and fails only once it plays (ADR 0228)`
- `media-kit/src/androidTest/kotlin/com/theoriacodex/app/viewer/EpisodeHandoffDeviceTest.kt`: `anEpisodeResumesAtItsOffsetAndRollsOnIntoTheQueuedNextInTheSamePlayer_adr_0228`
- Left to prose: partial `EntryMedia` not being cached has no cache to test yet; a cache added to post resolution must store only `resolve`'s answer.
