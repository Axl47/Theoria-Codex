# 0319. An extension setting the user changes is written even if the page closes, and a failed write says so

Status: Accepted

## Context

The Extensions page writes trust, extension languages, reading languages, source settings, repo removals and
uninstalls. Each waits behind the extension registry's lock or the settings lock, which a slow extension load can
hold for its whole time limit, so leaving the page during that wait used to cancel the write and lose the change
without a word. The choices file and an extension's own preferences file can fail to write (a full disk), and that
failure either escaped the page's coroutine or, for a source setting, was discarded while the setting still showed
the new value until the next restart.

## Decision

- Every write the page starts goes through `ExtensionsViewModel.save`: it starts at once, in the tap, and runs to the
  store's answer without the page's cancellation (`CoroutineStart.UNDISPATCHED`, then `NonCancellable`). Only what
  the page shows afterwards is cancelled with the page.
- A write that throws `IOException` sets `notSaved`, and the page shows "Change not saved" once. Other failures and
  cancellation are not caught there.
- `SourceSettings.change` throws `IOException` when the store's commit fails, and `ExtensionRegistry.change`
  passes that one failure to its caller; anything else an extension throws stays a skipped setting
  ([0060](0060-extension-isolation-and-failures.md)).

## Consequences

A write the user asked for can finish after the page is gone, so a slow extension load it waits behind keeps
running too. A new write on this page must go through `save`, or it loses both guarantees.

## Applies to

- `feature-series/src/main/kotlin/com/theoriacodex/app/series/ExtensionsViewModel.kt`: `save`, `notSaved`, `notSavedShown`
- `feature-series/src/main/kotlin/com/theoriacodex/app/series/ExtensionsScreen.kt`: `NOT_SAVED`
- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/SourceSettings.kt`: `SourceSettings.change`
- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/ExtensionRegistry.kt`: `change`

## Guarded by

- `feature-series/src/test/kotlin/com/theoriacodex/app/series/ExtensionsViewModelTest.kt`: `every extension setting that fails to save says so once (ADR 0319)`, `leaving the page while a setting waits to be written still writes it (ADR 0319)`
- `extension-host/src/test/kotlin/com/theoriacodex/extensionhost/SourceSettingsTest.kt`: `a change the store could not write is reported (ADR 0319)`
- `extension-host/src/test/kotlin/com/theoriacodex/extensionhost/ExtensionRegistryTest.kt`: `a source setting that could not be written reaches the caller (ADR 0319)`
