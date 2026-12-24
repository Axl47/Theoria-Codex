# 0312. A transition page ends each chapter, outside the reader's selection

Status: Accepted

## Context

Turning past a chapter's last page went straight into the next chapter, so a reader could not tell where one ended and could skip a gap the source never listed. The next chapter must still load ahead of the reader, and a page that shows no picture must not count as reading.

## Decision

A paged series chapter has one extra page after its last, which names the chapter just finished, the next one and any whole numbers missing between them, or says there is no next chapter. It is a place in the media pager only. The reducer keeps selecting a real page; `ViewerScreenState.chapterCard` says the pager stands past it, keyed by post and selected page, so any other selection drops it. Turns treat it as one more page: forward from it enters the next chapter, back from a chapter's first page reaches the previous chapter's transition page, and a chapter already passed rests on it. Nothing about it is stored, reported as progress, or prefetched. A chapter being swiped or turned into is put on the page it will land on, the transition page included, as soon as the swipe picks it, so it never slides in on the page it was left on.

A number is missing only when no listing the source gives carries it, under any translator group (`missingChapters`); a gap of more than 50 numbers says nothing, since sources renumber by season. An entry numbered by its volume ("Vol. 3", with no chapter number: MangaDex extras, Madokami, Manga Dot, Poseidon Scans, MangaFire) may hold any chapters, so no gap is claimed on either side of it (`numberedByVolume`); its number, order and Continue stay as they are, and it still counts as listed, so a doubtful gap stays unsaid. Names are read with full-width digits as plain ones (Japanese listings), and only 0-9 are matched: Android's `\d` takes digits of every script, `toFloat` throws on them, and that failure froze the app when any chapter of the series was opened. A vertical reader has no transition page: its next-chapter card carries the missing line, and the last chapter ends with "No next chapter".

## Consequences

Reaching the next chapter costs one more turn. The pager's page count is the media count plus one, so anything that reads a pager page as a media index must check for the extra page; two-page spreads must treat it as its own unit. Removing it means restoring the chapter turn in `swipeTargetFrom`.

## Applies to

- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerChapterTransition.kt`: `ViewerChapterCard`, `ViewerChapterCardSpot`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/series/ChapterGaps.kt`: `missingChapters`, `numberedByVolume`
- `scripts/check_architecture.py`: `decimals_match_ascii_digits`

## Guarded by

- `app/src/androidTest/java/com/theoriacodex/app/journeys/SeriesReaderJourneyTest.kt`: `aVolumeNumberedInFullWidthDigitsLeavesTheOtherChaptersReadable_adr_0312`
- `core-domain/src/test/kotlin/com/theoriacodex/domain/series/ChapterGapsTest.kt`: `full-width digits number a volume or a chapter like plain ones (ADR 0312)`
- `scripts/tests/test_check_architecture.py`: `test_reports_a_decimal_parsed_from_digits_of_any_script_adr_0312`
- `app/src/test/java/com/theoriacodex/app/series/SeriesReaderTest.kt`: `a listing that mixes volumes with chapters claims no gap beside a volume (ADR 0312)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerChapterTransitionTest.kt`: `turns walk every page and one transition page after each chapter, however fast they come (ADR 0312)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerChapterTransitionTest.kt`: `the transition page names both chapters and the gap, and keeps the next chapter's first page prefetched (ADR 0312)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerChapterTransitionTest.kt`: `turning back onto an unread chapter's transition page records no progress there (ADR 0312)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerChapterTransitionTest.kt`: `the last chapter ends on a page with no next chapter, and right to left turns the other way (ADR 0312)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerChapterTransitionTest.kt`: `a scrubber jump to the page under the transition page shows the page again (ADR 0312)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerChapterTransitionTest.kt`: `a vertical reader's last chapter ends on a card and a push up there opens nothing (ADR 0312)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerChapterTransitionTest.kt`: `a drag back into a chapter left partway shows its transition page from the first pixel (ADR 0312)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerChapterTransitionTest.kt`: `a turn back into a chapter left partway slides in its transition page and records nothing (ADR 0312)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerChapterTransitionTest.kt`: `switching to the vertical reader drops the transition page (ADR 0312)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerChapterTransitionTest.kt`: `a vertical reader's next chapter card says which numbers are missing (ADR 0312)`
- `app/src/test/java/com/theoriacodex/app/series/SeriesReaderTest.kt`: `a session names each chapter and the numbers missing before it, not ones the source lists (ADR 0312)`
