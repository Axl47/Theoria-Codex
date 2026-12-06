# 0250. Series, followed creators and saved searches share one background check, one announce pass and one Inbox

Status: Accepted

## Context

Followed creators and saved searches were only checked while the app was open, and the Series background job notified about every update however long the user had ignored it. The three kinds needed one schedule and one rule for when an update is worth a notification, without a notification per item, without a run that crashes between posting and counting, and without the foreground quietly re-enabling what the user ignored.

## Decision

- **Checks only record data; one announce pass posts.** A check (background or manual) stores evidence with the item: `NewPostMarks` for creators and searches, listed entries and their first-seen stamps for series. `UnitAlerts.announce` is the only code that posts, counts or skips. It runs at the start and end of each job run under one mutex, in the order post, consume (compare-and-set against the evidence that was read), then counters, so a crash after the post announces again and a crash before the counters only lags a counter. A comeback's counter restart is written before its evidence is consumed, because it is idempotent and losing it would leave the old ignore state in force. Manual and foreground checks never post, count or skip.
- **The verdict.** Nothing unread resets the alert and consumes the evidence. A comeback (the new item follows at least 60 days without any) always notifies. An item is ignored once at least three notifications are unread-pending and the first is 30 days old; ignored items are consumed silently and listed in Skipped. Everything else notifies.
- **Engagement re-enables.** A change in the witness (the seen-post digest for creators and searches, the read count for series), opening the series, followed creator or saved search, reading, tapping Resume updates, editing a saved search, or nothing being unread resets the alert. Manual pull-to-refresh checks every item of its own kind, skipped ones included, and changes no skip state.
- **Evidence is stored with the data, per source.** A creator's or search's stored `latest` never holds older unseen posts that merely slid onto a page; each source on a page has its own anchor; an empty successful page, or a source absent from a page, keeps the old latest; the baseline is the first check of an item that has no latest. The posts a pass has not yet announced are kept as `unannouncedPostIds`, and "unannounced" is derived from whether any of them is still unread, so reading a post cannot leave a stale flag that announces it again. A comeback flag is carried only while its posts are unannounced. A post that left the page is no longer unannounced, and announcing subtracts exactly the post ids the pass read, never a timestamp range.
- **Series need no schema change.** `storeEntries` stamps an entry a source listed late: the first listing that is not dated after the follow gets the follow time, and a relisting in which every address is new (an address change) gets the largest first-seen stamp already known, capped at now, so a backlog is never new. A series' new entries are its unread listed entries first seen after its baseline; the unannounced ones were first seen after the last announcement.
- **One job.** `SeriesUpdateJobService` and `AppJob.SERIES_UPDATE` keep their names, because the persisted job and its component are known to the system. One run syncs units, announces, runs the series, creator and saved-search stages concurrently under an 8-minute budget, announces again and finishes the job once. It stays scheduled while anything is followed or saved. Creators are checked per source, one at a time, oldest first; saved searches list their first page without writing seen tags or annotating results. Skipped items are checked about every two days.
- **Notifications.** Series keep one notification each on the frozen `new_chapters` channel, capped per run with one group summary. Creators and searches share one "New posts" notification (eight names, then "+K more") that credits every represented item. All skipped items share one truncated Skipped notification. Under App Lock the aggregate and Skipped notifications carry no name, count or kind. Both open the Inbox through the private trampoline, so another app cannot name a destination.
- **Inbox.** The Saved header's Inbox button opens a sheet listing every item with unread posts, newest first, with skipped items under "Skipped" and a Resume updates button each. Opening it removes the Skipped notification.
- **Manual series refresh posts nothing.** The Series tab's refresh shows new chapters at once and still queues automatic downloads; its notification and group summary now come from the next job run.

## Consequences

An item can notify late by one job interval after a manual refresh, in exchange for the foreground never changing alert state. The unit ids (`series:`, `creator:`, `search:`) and the stored alert fields are persisted, so renaming them or changing the verdict thresholds needs a migration or a deliberate reset. A new kind of checked item needs a unit builder, a stage and a row, not a new notification path.

## Applies to

- `core-data/src/main/kotlin/com/theoriacodex/data/checks/UnitAlerts.kt`: `UnitAlerts`
- `core-data/src/main/kotlin/com/theoriacodex/data/checks/UnitAlert.kt`: `UnitAlert`, `UnitAlertRules`
- `core-data/src/main/kotlin/com/theoriacodex/data/checks/CreatorUnits.kt`: `creatorUnits`, `searchUnits`
- `core-data/src/main/kotlin/com/theoriacodex/data/checks/SeriesUnits.kt`: `seriesUnits`
- `core-data/src/main/kotlin/com/theoriacodex/data/checks/InboxRows.kt`: `inboxRows`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/NewPostMarks.kt`: `NewPostMarks`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/CreatorChecks.kt`: `CreatorChecks`, `CheckLanes`
- `core-data-android/src/main/kotlin/com/theoriacodex/data/android/room/RoomSeriesRepository.kt`: `storeEntries`, `observeCheckInputs`
- `app/src/main/java/com/theoriacodex/app/checks/AnnouncePass.kt`: `AnnouncePass`
- `app/src/main/java/com/theoriacodex/app/checks/BackgroundChecks.kt`: `runBackgroundChecks`
- `app/src/main/java/com/theoriacodex/app/checks/UnitNotifications.kt`: `postNewPosts`, `postSkipped`
- `app/src/main/java/com/theoriacodex/app/checks/InboxSheet.kt`: `InboxSheet`
- `app/src/main/java/com/theoriacodex/app/series/SeriesUpdateSchedule.kt`: `anythingToCheck`

## Guarded by

- `core-data/src/test/kotlin/com/theoriacodex/data/checks/UnitAlertsTest.kt`: `the third counted notification is the last one before thirty days then the unit goes silent (ADR 0250)`, `a comeback notifies even when ignored and restarts the count at one (ADR 0250)`, `a witness change, engage or nothing left unread re-enables the unit (ADR 0250)`, `a post that credits nothing leaves the evidence and the counters alone (ADR 0250)`, `a crash after the post re-announces and a crash between consume and counters lags the counter (ADR 0250)`, `a counter write that fails after a comeback is consumed has already restarted the count (ADR 0250)`, `a unit first met by a pass gets a baseline so a later series arrival can count (ADR 0250)`
- `core-data/src/test/kotlin/com/theoriacodex/data/checks/UnitsTest.kt`: `series new means unread arrivals after the baseline and a backlog is never new (ADR 0250)`, `a series arrival after sixty quiet days is a comeback and the batch itself is not its own previous arrival (ADR 0250)`, `a series arrival after sixty quiet days is a comeback even when an earlier pending arrival is recent (ADR 0250)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/NewPostMarksEvidenceTest.kt`: `each source keeps its own anchor so a new post behind another source's known first id is found (ADR 0250)`, `an empty successful page keeps the old latest and does not reset the arrival time (ADR 0250)`, `an addition after sixty quiet days is a comeback and the flag survives until announced (ADR 0250)`, `announcing clears only evidence that was read (ADR 0250)`, `announcing by id keeps a post recorded after the snapshot, and a pending post that left the page is no longer unannounced (ADR 0250)`
- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomSeriesRepositoryTest.kt`: `a first listing stored after the follow stamps the entries it holds back with the follow time (ADR 0250)`, `a relisting where every address is new is held back and stamped with the newest known arrival (ADR 0250)`
- `app/src/test/java/com/theoriacodex/app/checks/AnnouncePassTest.kt`: `a discovery is announced once in one New posts notification naming the creator (ADR 0250)`, `three counted notifications over thirty days leave a creator in the one Skipped entry and a comeback still notifies (ADR 0250)`, `with the app lock on neither notification carries a name, count or kind (ADR 0250)`, `a notification nobody could see leaves the discovery to announce later and counts nothing (ADR 0250)`, `many creators discovered together share one New posts notification that credits every one (ADR 0250)`
- `app/src/test/java/com/theoriacodex/app/series/SeriesUpdateScheduleTest.kt`: `a followed creator or a saved search alone keeps the check scheduled, and removing the last one cancels it (ADR 0250)`
