# 0354. Bottom sheets open to their content's height and have no half-height stop

Status: Accepted

## Context

Material can give a sheet a stop at half the screen, and then Back lowers a fully open sheet to that stop instead of closing it. The stop exists only while the content is taller than half the screen. A sheet that opened before its content was known was short, so it counted as fully open, and once the content made it tall it needed two Backs. The Inbox, Storage, Transfers and picture look-up sheets all did this, and whether they opened at half or full height depended on how fast they loaded.

## Decision

`TheoriaBottomSheet` skips the half-height stop unless a caller passes its own sheet state. A sheet opens as tall as its content, up to the full screen, and one Back or one swipe down closes it.

## Consequences

A sheet need not know its content before it opens. A long sheet covers more of the screen when it opens than it did at half height. Lowering a late sheet to the stop was tried instead: it hid the row that Transfers scrolls to when opened for a Codex.

## Applies to

- `ui-kit/src/main/kotlin/com/theoriacodex/app/ui/components/Windows.kt`: `TheoriaBottomSheet`

## Guarded by

- `feature-library/src/test/kotlin/com/theoriacodex/app/media/LibraryTransfersSheetTest.kt`: `one Back closes a sheet whose rows arrive after it opened (ADR 0354)`
