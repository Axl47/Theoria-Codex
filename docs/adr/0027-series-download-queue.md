# 0027. Chapter downloads run from a two-lane queue with one worker

Status: Accepted

## Context

Downloading chapters involves expiring page addresses, per-source rate limits, sources users can turn off, and queue changes racing with a running fetch.

## Decision

- A downloaded chapter is the offline copy of its chapter post, kept by `seriesOfflineOwner`, and opens from it even once its source stops listing it; the offline store is the truth for what is on the device, so a chapter on the device reads as on the device even while a queue record for it remains. The queue file under `noBackupFilesDir` is the only other state, and offline copies are also left out of backups so a restore never brings back a queue without downloads or the reverse.
- Two lanes (user-queued, automatic) each have their own job. Drains fetch one chapter at a time across both lanes (the `drains` mutex), which also keeps each source to one chapter. They do not take turns: the automatic lane yields to the user's ([0298](0298-episode-saves-resume-across-runs.md)). `lock` guards the queue, its file and the drain state.
- A chapter's pages are requested just before fetching, since addresses expire. A chapter that is unavailable (no pages, 404/410, not an image) leaves the queue; other failures keep it queued and its source sits out the drain. A source that is off waits without asking for a retry, since only the user can turn it on, which reschedules the lane; the waiting notice is derived from the queue and the sources, not from a drain ([0292](0292-extension-health-stored.md)). A storage or database failure ends the drain, which still returns the chapters it found unavailable.
- User-queued chapters run on the networks the download settings allow; automatic ones only on an unmetered network.
- Rescheduling on source or network change replaces the lane's job with today's requirements and no failure backoff. A sources change leaves a draining lane alone; a network change replaces the user's job even while draining.
- A lane stops draining in the same step that finds nothing to try, so a chapter queued afterwards is scheduled. A new drain takes over a cancelled drain's lane token.
- Queue mutations (`download`, `delete`, `deleteSeries`, `cancelAll`) finish even if the caller is cancelled so the queue and its file stay in step. The fetch job is registered before it can run, so a removal that does not find it active knows it never starts. A fetch's cleanup removes its own queued object by identity, so a request for the same entry made while a removal waits for that fetch is kept. `removals` serialises deletions with the checks for copies already on the device, so a request made during a deletion waits for it and is queued rather than satisfied by the copy being deleted. A download takes `removals` and then `lock`, the order deletions take them, and picks its chapters inside both against one snapshot of the copies on the device and the queue.
- `downloadNew` queues new chapters and episodes of a followed series set to download them, on the automatic lane, and reports failures instead of throwing, so storing new chapters still counts as done. Extension page types come from the fetched response. A disk too full to write a page makes the chapter unavailable rather than retried forever.
- A copy already on the device (for example from a Codex) only gains the series as owner. With Delete when finished on, delete-after-reading removes each downloaded chapter that is read, except the one the series was last opened at. It runs once no reader is open and at startup (`resume`), and stops if a reader opens, so a chapter that reader opened keeps its files.
- A source id this build cannot read drops the chapter, not the queue.
- The queue owns what an interrupted episode leaves behind: it is deleted when its entry leaves the queue, and at startup (`resume`) when its entry is not queued ([0298](0298-episode-saves-resume-across-runs.md)).

## Consequences

Removing all offline copies mid-fetch fails the commit, so callers use `cancelAll` first.

## Applies to

- `core-data/src/main/kotlin/com/theoriacodex/data/repository/SeriesDownloads.kt`: `SeriesDownloads`, `drain`, `fetchNext`, `rescheduleOnChanges`, `downloadNew`, `deleteRead`, `resume`, `episodePost`, `seriesOfflineOwner`, `QueuedChapterRecord`, `DownloadScheduler`, `fetchQueued`, `removals`

## Guarded by

- `core-data/src/test/kotlin/com/theoriacodex/data/repository/SeriesDownloadsTest.kt`: `the files decide what is downloaded whatever the database or a lost queue says (ADR 0027, 0028)`, `deleting a chapter or a series leaves the rest (ADR 0027)`, `each lane has its own job, and a running one never holds back the other (ADR 0027)`, `the two lanes never fetch at the same time, and an automatic drain that meets the user's asks to run again (ADR 0027)`, `an unavailable chapter leaves the queue and the lane goes on (ADR 0027)`, `a page is tried a bounded number of times and a failure that may pass keeps the chapter and holds its source (ADR 0027)`, `a source that is off holds only its own chapters and asks for no retry (ADR 0027)`, `lanes are scheduled again when the sources change, and the user's lane, draining too, when the network settings do (ADR 0027, 0028)`, `a replaced drain stops without dropping its chapter, and leaves the lane to the drain that replaced it (ADR 0027, 0028)`, `new chapters download by themselves only for a followed series set to (ADR 0027)`, `a chapter already kept offline, such as in a Codex, is not fetched again (ADR 0027)`, `delete after reading removes read chapters except where the series was last opened, also at start (ADR 0027)`, `a chapter fetched while every offline copy is removed is not kept, and stays queued unless cancelled first (ADR 0027)`, `queuing a chapter finishes even when its caller is cancelled (ADR 0027)`, `a queued chapter whose source this build cannot read is dropped and the rest load (ADR 0027)`, `deleting a chapter, a series or the whole queue finishes even when its caller is cancelled (ADR 0027)`, `a request made while cancel all waits for a failing fetch survives that fetch's cleanup, where the base dropped the equal request (ADR 0027)`, `a chapter saved while its queue record stays reads as on the device, where the base showed it queued (ADR 0027)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/SeriesDownloadsInterleavingTest.kt`: `queue, copies and staging stay consistent under random interleavings, removals and process death (ADR 0027, 0255, 0298)`
- `app/src/test/java/com/theoriacodex/app/AppJobTest.kt`: `automatic downloads wait for an unmetered network while user downloads follow the download settings (ADR 0027)`
- `app/src/test/java/com/theoriacodex/app/series/SeriesReaderTest.kt`: `a downloaded chapter its source no longer lists opens from its files, where the base refused it, and one not downloaded still does not (ADR 0027)`
- Left to prose: downloads stay out of backups because the backup series record has no download field and the queue file's `noBackupFilesDir` location is app wiring; that delete-after-reading stops when a reader opens, and that `downloadNew` reports a failure instead of throwing are timing and failure paths the test fakes cannot reach without new hooks.
