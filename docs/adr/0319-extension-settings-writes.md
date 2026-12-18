# 0319. An extension setting the user changes is written even if the page closes, and a failed write says so

Status: Accepted

## Context

The Extensions page and the missing-extension sheet write trust, extension languages, reading languages, source
settings, repo removals and uninstalls. Trust and language writes wait behind the extension registry's lock and
source settings behind the settings lock, which a slow extension load can hold for its whole time limit, so leaving
the page during that wait cancelled the write and lost the change without a word. The choices file and an
extension's own preferences file can fail to write (a full disk), and that failure either escaped the page's
coroutine or, for a source setting, was discarded while the setting kept its new value in memory until a restart.

## Decision

- Every setting write `ExtensionsViewModel` starts goes through `save`: it starts at once, in the tap, and runs to
  the store's answer without the page's cancellation (`CoroutineStart.UNDISPATCHED`, then `NonCancellable`). Only
  what the page shows afterwards is cancelled with the page. Adding a repo and installing are not settings: they
  already turn every failure into the dialog's or the row's own problem text.
- A write that throws `IOException` sets `notSaved`, and `ExtensionAnswers`, which both the Extensions page and the
  series page's missing-extension sheet show, says "Change not saved" once. Other failures and cancellation are not
  caught there.
- "Not saved" means nothing changed. `SourceSettings.change` notes the stored values before the extension's
  change listener runs, commits whether the listener accepted or refused (a listener often saves the value itself),
  and on a failed commit puts every value that moved back in memory before it throws `IOException`.
  `ExtensionRegistry.change` passes that one failure to its caller; an `IOException` from the extension's own change
  listener is passed on the same way, since that change was not saved either, and anything else an extension throws
  stays a skipped setting
  ([0060](0060-extension-isolation-and-failures.md)). `ExtensionCatalog.uninstall` removes the trust before
  deleting the file, so a failed write leaves the extension installed and on; a file it cannot delete leaves it
  installed and off, and says so. Adding a repo or installing an extension reports a choice or file it could not
  write, the downloaded file included, as "Not saved. Try again." on its dialog or row, not as a network problem. A
  new install writes its trust before it moves the file in place, so a failed write leaves at most a trust with no
  file, which the next try writes again unchanged; a copy later installed with that key starts on. A failed read
  of the download still says "Couldn't reach it".

## Consequences

A write the user asked for can finish after the page is gone, so a slow extension load it waits behind keeps
running too; a failure that late has no page left to report it, and the series page's sheet, whose view model
outlives it, says so the next time it opens. The extension's own listener has already seen a value that was then not
saved, and keeps it until the app restarts. A new setting write must go through `save`, or it
loses both guarantees. A source setting change that runs past its time limit is still reported as nothing.

## Applies to

- `feature-series/src/main/kotlin/com/theoriacodex/app/series/ExtensionsViewModel.kt`: `save`, `notSaved`, `notSavedShown`
- `feature-series/src/main/kotlin/com/theoriacodex/app/series/ExtensionsScreen.kt`: `ExtensionAnswers`, `NOT_SAVED`
- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/SourceSettings.kt`: `SourceSettings.change`
- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/ExtensionRegistry.kt`: `change`
- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/ExtensionCatalog.kt`: `uninstall`, `installFrom`, `download`, `addOne`, `describe`, `saving`, `NotSaved`, `SavingStream`

## Guarded by

- `feature-series/src/test/kotlin/com/theoriacodex/app/series/ExtensionsViewModelTest.kt`: `every extension setting that fails to save says so once (ADR 0319)`, `leaving the page while a setting waits to be written still writes it (ADR 0319)`
- `extension-host/src/test/kotlin/com/theoriacodex/extensionhost/SourceSettingsTest.kt`: `a change the store could not write is reported and not kept (ADR 0319)`, `a change a listener saved itself but the store could not write is reported and not kept (ADR 0319)`
- `extension-host/src/test/kotlin/com/theoriacodex/extensionhost/ExtensionRegistryTest.kt`: `a source setting that could not be written reaches the caller (ADR 0319)`
- `extension-host/src/test/kotlin/com/theoriacodex/extensionhost/ExtensionCatalogTest.kt`: `a repo or an install the device could not save says so and leaves nothing half done (ADR 0319)`, `an uninstall whose choice cannot be written keeps the extension and says so (ADR 0319)`, `an uninstall that cannot delete the file says so (ADR 0319)`
- `app/src/androidTest/java/com/theoriacodex/app/series/ExtensionSettingWriteDeviceTest.kt`: `turningOnAnExtensionTheDiskRefusesSaysSoAndLeavesItOff_adr_0319`
