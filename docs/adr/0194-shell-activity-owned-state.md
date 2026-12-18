# 0194. Cross-screen shell state lives in Activity-scoped owners, process-local unless it is a small saved handoff

Status: Accepted

## Context

Android recreates the host Activity on rotation and similar changes, and a singleTask launch can redeliver the same intent. Navigation keeps an exiting destination composed briefly. A Viewer session holds resolved posts and transient stream bindings that cannot be serialized. Work started by one screen has to survive that screen's recreation without running twice.

## Decision

- `AppShellViewModel.beginStartup` is idempotent: recomposition or recreation cannot start a second update check, a download belongs to the process rather than the visit ([0204](0204-update-feed-and-download-rules.md)), and a visit restored after process death does not check again unless the installed version changed (`KEY_CHECKED_VERSION`). Entry never waits on it ([0236](0236-app-entry-never-waits-on-the-updater.md)).
- A Pixiv sign-in's token exchange runs on `PixivPkceController`'s own scope (`completeSignIn`), and `AppShellViewModel` (`completeSignIns`) only holds the saved callback and waits for it: a code can be spent once, so App Lock or recreation must not cancel an exchange, and it also runs on when the activity is destroyed while the process lives. Swiping the app from Recents ends the process and the exchange with it. A second caller with the same callback joins the running or successful exchange, and a failed one is forgotten so the next caller tries again. It waits for stored credentials to be readable, only a different callback replaces the one waited for, and its result waits in the effect channel until a screen reads it. Process death runs it again from the saved callback. While a callback is saved, Settings shows that it is waiting and keeps Connect disabled.
- Whether What's New is open, and the result of its last manual check, live in `AppShellViewModel`: they survive recreation and App Lock, which disposes the shell, and are gone after process death, where reopening shows the recovered update.
- `IncomingUriWorkflow` owns one pending link or file, and a Pixiv sign-in callback in a slot of its own, across Activity recreation and process restoration, in the `SavedStateHandle`. `ShellIncomingUriEffects` passes an incoming link to it and then empties the Activity's slot (`IncomingDeliveries`, `onIncomingUriConsumed`). A recreated Activity takes that slot from its saved instance state, never from its intent, so recreation cannot enqueue the same URI a second time ([0246](0246-shared-pictures-stay-on-the-device.md)). AndroidX hands an intent's extras to every Activity-scoped ViewModel created later as saved-state starting values, so the payload also leaves the intent: a link or Codex file once the shell accepts it, a shared picture or sign-in callback as soon as it arrives, a share with nothing to deliver at once, and whatever the system redelivers to a restored Activity.
- `ViewerSessionRetentionViewModel` is Activity-scoped and process-local on purpose. A Viewer session contains resolved posts and transient stream bindings, so it must not be promoted to the application container or serialized as durable state. The destination consumes and clears the holder immediately; `ViewerViewModel` is the only owner while the Viewer route is active.
- `handoffTo` transfers only the payload claimed when the route entry started: it compares `sessionId` with the claimed id. Navigation keeps an exiting destination composed briefly, and matching the claim stops that old entry from consuming a newer payload retained for a rapid Viewer re-entry.
- `RouteOwners` slots outlive individual destination compositions: the Viewer can keep paging through a still-live back-stack owner, and only that owner's clear empties its slot. One instance is held for the shell's whole lifetime and closed only when the shell leaves composition.
- One `UndoSlot` exists per Activity, held in a ViewModel (`UndoSlotOwner`, keyed `undo-slot`) so its scope outlives a recreation, like the shell's other owners.
- A Codex detail entry's tag-sheet request (`CodexTagSheetRequest`) is held in its saved state and cleared when handled, so recreation does not reopen the sheet. `openCodexTagSheet` sets it on the current entry when that entry already shows the Codex, otherwise right after navigating, which pushes the new entry at once so the request lands on the screen it opened.

## Consequences

After process death the Viewer's retained session and a triage hand-off are gone and their screens fall back (see the triage and Viewer launch decisions). Putting any of these into the application container would keep a Viewer's posts alive for the whole process.

## Applies to

- `app/src/main/java/com/theoriacodex/app/appshell/AppShellViewModel.kt`: `beginStartup`, `completeSignIns`, `openWhatsNew`, `closeWhatsNew`
- `feature-settings/src/main/kotlin/com/theoriacodex/app/sourceauth/PixivPkceController.kt`: `completeSignIn`
- `app/src/main/java/com/theoriacodex/app/appshell/IncomingUriWorkflow.kt`: `IncomingUriWorkflow`
- `app/src/main/java/com/theoriacodex/app/appshell/ViewerSessionRetentionViewModel.kt`: `ViewerSessionRetentionViewModel`, `handoffTo`
- `app/src/main/java/com/theoriacodex/app/ui/TheoriaShell.kt`: `RouteOwners`
- `app/src/main/java/com/theoriacodex/app/ui/TheoriaApp.kt`: `UndoSlotOwner`
- `app/src/main/java/com/theoriacodex/app/ui/TheoriaShellEffects.kt`: `ShellIncomingUriEffects`
- `app/src/main/java/com/theoriacodex/app/ui/CodexTagSheetRequest.kt`: `CodexTagSheetRequest`, `openCodexTagSheet`

## Guarded by

- `feature-settings/src/test/kotlin/com/theoriacodex/app/sourceauth/PixivPkceControllerTest.kt`: `a sign-in outlives its caller, and a later caller joins it (ADR 0194)`
- `feature-settings/src/test/kotlin/com/theoriacodex/app/sourceauth/PixivPkceControllerTest.kt`: `whatever order callers arrive and leave and answers land, one exchange serves a callback until it fails (ADR 0194)`
- `feature-settings/src/test/kotlin/com/theoriacodex/app/settings/SettingsAccountRefreshTest.kt`: `a saved sign-in callback keeps Connect disabled until it is answered (ADR 0194)`
- `app/src/test/java/com/theoriacodex/app/appshell/AppShellSignInTest.kt`: `a sign-in is exchanged once, waits for stored credentials, and reports even if no screen is collecting (ADR 0194)`
- `app/src/test/java/com/theoriacodex/app/appshell/AppShellSignInTest.kt`: `whatever order sign-ins, answers, recovery changes and process death come in, one exchange runs for the latest and none is lost (ADR 0194)`
- `app/src/androidTest/java/com/theoriacodex/app/SharedPayloadSavedStateDeviceTest.kt`: `aLinkTheShellAcceptedLeavesNothingForLaterSavedState_adr_0194`
- `app/src/androidTest/java/com/theoriacodex/app/SharedPayloadSavedStateDeviceTest.kt`: `aRejectedTextShareLeavesNothingForLaterSavedState_adr_0194`
