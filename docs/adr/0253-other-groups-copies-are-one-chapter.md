# 0253. Other groups' copies of a manga chapter read as one chapter

Status: Accepted

## Context

Sources often list one chapter several times, once per scanlation group. Each copy was its own chapter, so finishing chapter 2 from one group left chapter 2 from another as the next unread one: Continue, the reader's next chapter, Next unread downloads, the Following list's unread count and the new-chapter notification all stopped on a chapter the reader had already read (#294). A number repeated by the same group is a different chapter, though: sources restart numbering per season or volume, and some list two versions of one release.

## Decision

- **What counts as copies.** Listed rows of a manga series that share a non-null number are copies of one chapter only when every one of them names a group, after trimming, and no two name the same group. Anything else (a repeated group, a copy with no group, an unlisted row, an anime series) stays one chapter per row. Kotlin (`copyGroups`) and SQL (`SeriesDao.COPIES`) apply the same predicate.
- **One chapter, one shown copy.** `readingChapters` keeps reading order and puts each chapter at its first copy's place. The copy it shows is the one being opened, else a downloaded copy of the preferred group, else any downloaded copy, else the preferred group's copy (exact text, then the same letters and digits), else the copy from the group of the chapter opened last, else one with progress, else the first. A chapter is done once any copy is read.
- **Stored progress is never rewritten.** Each row keeps its own `read` and position; done is derived, so turning off copies or a source fixing its groups changes nothing stored.
- **Every reader of the chapter list goes through it.** Continue (`continueChapter`), the reader's chapter list (`SeriesReader.session`), Next unread and All unread downloads (`chaptersToDownload`, which also skips a chapter with any copy on the device), Resume (`observeResumable`), the Following list's counts (`observeFollowed`, counted in SQL for manga, per row for anime and sorted in Kotlin), and the background check's inputs (`observeCheckInputs`, one arrival per chapter at its earliest first-seen stamp, so 0250's witness and verdict count chapters).
- **Announcing.** `storeEntries` returns one copy per chapter: when every copy of a chapter is new, the shown copy; when the chapter was already known through another copy, none. Copies left out keep their real first-seen stamp, since the chapter's arrival is its earliest copy. The announce pass names one copy per new chapter.
- **The chapter list.** The preferred group is a per-series choice in the Series page's Sort & filter sheet (shown for manga with two listed groups or a stored choice), stored with the series, carried by a source switch and restored from a backup only where the device has none ([0014](0014-series-backup-merge.md)). With All, the list shows every copy, styled read and filtered by its chapter; with a group chosen, it shows one copy per chapter. Mark previous follows chapters, not raw source order, and marking a chapter unread with a group chosen clears every copy.

## Consequences

Two groups that genuinely publish different chapter 2s under one number read as one chapter; picking that copy from the list still opens it. A series whose source lists copies without group names gets no collapse. Changing the predicate changes counts and Continue at once, with no migration, because nothing derived is stored.

## Applies to

- `core-data/src/main/kotlin/com/theoriacodex/data/repository/ChapterCopies.kt`: `ReadingChapter`, `readingChapters`, `copyGroups`, `chapterCopies`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/SeriesRepository.kt`: `continueChapter`, `setPreferredGroup`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/SeriesDownloads.kt`: `chaptersToDownload`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/SeriesSwitch.kt`: `withSettingsOf`
- `core-data-android/src/main/java/com/theoriacodex/data/android/room/SeriesDao.java`: `COPIES`, `observeFollowed`
- `core-data-android/src/main/kotlin/com/theoriacodex/data/android/room/RoomSeriesRepository.kt`: `observeFollowed`, `observeResumable`, `observeCheckInputs`, `storeEntries`, `oneCopyEach`, `arrivalChapters`
- `app/src/main/java/com/theoriacodex/app/series/SeriesReader.kt`: `session`
- `feature-series/src/main/kotlin/com/theoriacodex/app/series/SeriesChapterCopies.kt`: `ChapterPositions`, `chapterPositions`, `groupChoices`
- `app/src/main/java/com/theoriacodex/app/checks/AnnouncePass.kt`: `AnnouncePass`

## Guarded by

- `core-data/src/test/kotlin/com/theoriacodex/data/repository/ChapterCopiesTest.kt`: `other groups' copies of a chapter read as one chapter at the first copy's place, done once any copy is read (ADR 0253)`, `a number repeated by one group, a copy with no group and an unlisted copy stay separate chapters (ADR 0253)`, `the copy shown is the opened one, else a downloaded preferred, else a downloaded, else the preferred group's, else the opened chapter's group, else one with progress, else the first (ADR 0253)`, `a downloaded copy whose group matches the preferred one loosely beats another downloaded group (ADR 0253)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/SeriesProgressTest.kt`: `continue skips other groups' copies of a chapter read in one group, and resumes a copy left partway (ADR 0253)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/SeriesDownloadsTest.kt`: `a chapter released by several groups downloads once, in the preferred group, and not at all once any copy is read or there (ADR 0253)`, `delete after reading removes another group's downloaded copy of a chapter read in one group (ADR 0253)`
- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomSeriesCopiesTest.kt`: `a manga's other-group copies count as one chapter, read once any copy is, while episodes count one by one (ADR 0253)`, `a new chapter from two groups is announced once in the preferred group, and a known chapter's new copy not at all (ADR 0250, 0253)`, `a series read through one group's copy of its last chapter is not resumable (ADR 0248, 0253)`, `switching a series' source keeps its shelves, and a preferred group is stored trimmed or cleared (ADR 0252, 0253)`, `a copy the source stops listing changes neither its chapter's arrival nor the read count (ADR 0250, 0253)`, `a first listing whose copies of a chapter straddle the follow announces it in no group, whichever is preferred (ADR 0250, 0253)`, `groups padded with a tab are told apart the same way by the Following count and by Continue (ADR 0253)`, `an older unfinished series still resumes behind twenty newer ones finished through one group's copies (ADR 0248, 0253)`
- `app/src/test/java/com/theoriacodex/app/series/SeriesReaderTest.kt`: `a session holds one copy of each chapter, the opened one or else a downloaded one, so finishing 2A turns to 4 (ADR 0253)`
- `feature-series/src/test/kotlin/com/theoriacodex/app/series/SeriesChapterCopiesTest.kt`: `choosing a group hides the other copies of each chapter and keeps rows that are not copies (ADR 0253)`, `mark previous read follows the chapter's position, not the raw source order (ADR 0253)`, `a read copy makes the shown row read and the Unread filter always follows the chapter (ADR 0253)`, `chapters keep their reading order when copies are interleaved, grouped or not (ADR 0253)`, `with every copy listed, another group's copy of a read chapter shows read and leaves nothing to mark read (ADR 0253)`, `a chosen group's copy is listed even for the chapter opened last in another group (ADR 0253)`
- Left to prose: that the SQL predicate matches `copyGroups` is checked through the counts test, not by sharing code, because Room needs the query as a constant.
