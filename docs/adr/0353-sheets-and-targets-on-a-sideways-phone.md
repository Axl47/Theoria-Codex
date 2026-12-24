# 0353. On a sideways phone, sheets stay below the status bar and hold targets wrap in front of the card

Status: Accepted

## Context

A sideways phone is about 411 dp tall. Material pads a bottom sheet by however much of the status bar it covers. A sheet whose resting top is just below the status bar therefore grew when an upward swipe overshot into it, the growth moved its resting place, and the settling animation restarted: it bounced about 23 dp for as long as it stayed open. Material 1.5.0 does the same. The column of hold-to-save targets was also taller than the screen, and a lifted card could cover it. Turning the phone with a sheet open turns its window, but Compose's `LocalConfiguration` inside it keeps the orientation the sheet opened in, so content that lays itself out by orientation stayed as it was.

## Decision

- When the window is wider than tall, `TheoriaBottomSheet` pads the whole sheet by its own window's status bar, so a sheet's height never depends on where it is. It reads the inset inside the sheet's window: the screen behind may hide its status bar.
- Upright, sheets keep Material's behaviour and may extend behind the status bar.
- Sheets and dialogs hand their content the caller's `LocalConfiguration`, which does follow a turn, as they do its clipboard.
- `CollectTargets` puts targets that do not fit the height into another column, away from the screen edge or, over the Viewer's Save button, toward the middle. The first targets stay nearest the edge or button.
- When the window is wider than tall, the lift's targets are drawn in front of the lifted card.

## Consequences

Every sheet must go through `TheoriaBottomSheet`, and every dialog through its wrapper in the same file. An upright sheet that ends within a few dp of the status bar can still bounce; padding it too would show a strip above every full-height sheet. Once Material no longer sizes a sheet by its position, the padding can go.

## Applies to

- `ui-kit/src/main/kotlin/com/theoriacodex/app/ui/components/Windows.kt`: `TheoriaBottomSheet`, `callerLocals`, `windowIsSideways`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/ui/components/CollectTargets.kt`: `CollectTargets`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/lift/LiftOverlay.kt`: `LiftTargetEdges`

## Guarded by

- `feed-kit/src/test/kotlin/com/theoriacodex/app/ui/components/SidewaysSheetTest.kt`: `a sheet that ends just under the status bar comes to rest after an upward swipe (ADR 0353)`, `turning the phone reaches the content of an open sheet (ADR 0353)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/ui/components/CollectTargetsTest.kt`: `a column of targets wraps on a short screen so none is cut off, large text included (ADR 0353)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/lift/LiftedCopyTest.kt`: `on a sideways screen the targets stay in front of a card that fills it (ADR 0353)`
