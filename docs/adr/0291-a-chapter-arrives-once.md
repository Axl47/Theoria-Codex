# 0291. A manga chapter arrives once, whichever group's copy brings it

Status: Accepted

## Context

[0253](0253-other-groups-copies-are-one-chapter.md) made other groups' copies of a manga chapter read as one chapter but left arrivals per row, so another group's copy of a chapter already on the device was returned by a refresh as new, auto-downloaded, counted unread in the Inbox and announced (#853). Each reader rebuilt "when did this chapter arrive" from a different set of rows (the refresh its listing against every stored row, the check inputs every stored row, the notice the listed unread rows in a window), so fixing any two left the third disagreeing.

## Decision

- **The arrival is stored.** When `storeEntries` meets a listed row it has not stored before, after moves are resolved, `chapterArrivals` decides whether the row is a copy of a chapter the device already knows. What the device knows about a number is the listing's rows plus the stored rows it no longer lists (whether dropped earlier or by this refresh) that name a group, the earliest one per number and group, leaving out any whose number and group a listed row carries (the old address of a release still listed). The copies predicate of 0253 decides over that set (`copiesKnown`, then `copyGroups`); nothing else defines "the same chapter".
- **A copy of a known chapter is not news.** It takes the earliest stamp among the chapter's known rows and is not returned as new, so it is neither announced nor auto-downloaded. A dropped copy keeps its chapter known however long ago it was dropped.
- **A chapter that arrives as several copies is new once.** Its copies share the refresh's stamp and the refresh returns one of them: the preferred group's copy when it is listed, else the first listed. The first-listing and relisting rules of [0015](0015-series-entry-storage.md) and [0250](0250-unified-background-checks.md) keep their meaning and work on chapters: a first listing reports a chapter whose earliest-dated copy is dated after the follow, and a relisting reports nothing.
- **Readers read chapters.** The check inputs (`unitInput`) give a manga one arrival per listed chapter, grouped over the same known set (`knownChapters`), so a copy the source dropped still counts for its chapter: its stamp is the earliest of its copies and it is read once any copy is. Rows stored before this record, copies with stamps of their own, read the same way with no data rewrite. Dropped rows stay read arrivals with their own stamps, as 0250 requires, and anime, unnumbered and ungrouped rows stay one arrival each.
- **The read count moves only with reading.** When a refresh moves a release to a new address, the old row is marked moved (`SERIES_ENTRY_MOVED_ORDER`) rather than merely unlisted. The witness counts read listed rows plus read unlisted rows that were not moved, so a moved release leaves it unchanged while a dropped chapter that happens to share a release with another listed chapter keeps its witness intact.
- **The notice names chapters.** `AnnouncePass` names one entry per unread chapter whose stamp lies in its window (`unreadChapterArrivals`). It reads every stored row (`storedEntries`) and takes the stamp and the read state from the same `knownChapters` as the check inputs, so the window and the notice never disagree about a chapter, whichever copy the source has dropped. The copy it names comes from `readingChapters` over the listed rows, never a dropped one.
- **A preferred group's later copy is not announced.** It becomes the chapter's copy as soon as it is stored, because `readingChapters` already prefers it, except where 0253's order puts a downloaded copy or the copy opened last first.

## Consequences

A different chapter that another group publishes under a known number, after the first group's copy was dropped, is not announced. Stamps are stored, so a later change of the predicate re-announces nothing already stored. The chapter list still groups listed rows only, so a chapter read through a copy the source dropped shows its remaining copy unread there, while the Inbox counts it read. Announcing a preferred group's upgrade would need the chapter to arrive again (restamp its listed copies and return the preferred one), a change confined to `chapterArrivals` with no migration.

## Applies to

- `core-data/src/main/kotlin/com/theoriacodex/data/repository/ChapterArrivals.kt`: `ChapterArrivals`, `chapterArrivals`, `unreadChapterArrivals`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/ChapterCopies.kt`: `copiesKnown`, `chapters`, `knownChapters`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/SeriesCheckFacts.kt`: `unitInput`, `EntryFacts.moved`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/SeriesRepository.kt`: `Release`, `release`, `SERIES_ENTRY_MOVED_ORDER`, `SeriesRepository.storedEntries`
- `core-data-android/src/main/kotlin/com/theoriacodex/data/android/room/RoomSeriesRepository.kt`: `storeEntries`, `storedEntries`, `datedAfterFollowing`
- `core-data-android/src/main/java/com/theoriacodex/data/android/room/SeriesDao.java`: `CHECK_INPUTS`
- `app/src/main/java/com/theoriacodex/app/checks/AnnouncePass.kt`: `AnnouncePass`

## Guarded by

- `core-data/src/test/kotlin/com/theoriacodex/data/repository/ChapterArrivalsTest.kt`: `a new copy of a chapter the device knows takes that chapter's earliest stamp and is not new (ADR 0291)`, `a chapter arriving as several groups' copies at once is new once, as the preferred group's copy or else the first listed (ADR 0291)`, `a delisted copy still makes its chapter known, and the old address of a listed release is not counted twice (ADR 0291)`, `a number one group repeats, a row with no group and an episode each arrive on their own (ADR 0291)`, `a chapter's notice follows its earliest known copy's arrival and reading, dropped or not, and names a listed copy (ADR 0291)`
- `app/src/test/java/com/theoriacodex/app/checks/ChapterCopyArrivalsTest.kt`: `a copy that arrives later and outlives the first is announced once, at the first copy's arrival, and never again (ADR 0291)`, `copies stored with their own arrivals are announced once, at the first one's arrival, after the source drops it (ADR 0291)`, `a refresh that swaps one group's copy for another's returns nothing new, so nothing is auto-downloaded (ADR 0291)`, `a moved copy read in one group leaves one chapter, nothing fresh and the read count unchanged (ADR 0291)`, `a preferred group's later copy becomes the reading copy without a notice, unless another copy is already downloaded (ADR 0291)`
- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomSeriesCopiesTest.kt`: `the check inputs count a chapter once across its copies, read once any copy is, also for copies stored before arrivals were shared (ADR 0291)`, `a chapter read through a copy the source then drops stays read while another group's copy is listed (ADR 0291)`, `dropping a read chapter that shares a release with a retained unread chapter keeps the read count unchanged (ADR 0291)`
