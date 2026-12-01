# 0236. App entry never waits on the updater or on shell setup

Status: Accepted

## Context

Entry used to sit behind a startup surface until the update check answered (bounded by `UPDATE_CHECK_TIMEOUT_MS`, then a pause after a failure) and a serial setup chain finished (account refresh, profile Codex, Settings account refresh, tab restore). Links, series notifications, the source health check and the tab restore all waited on that gate, so a slow or unreachable release feed delayed every cold launch and every link opened from outside. The prompt's only way out while installing was offered after the installer returned.

## Decision

- `TheoriaAppShellContent` composes `TheoriaNavigationSurface` as soon as the container is ready and the app is unlocked; nothing in the shell keys on update or setup state. Effects that navigate wait for the navigation graph itself (`awaitNavGraph`), never for a readiness flag.
- The first frame shows the saved tab. `HomeTabStore.restore` reads the stored tab, and applies the Library section of a retired tab, while the container becomes ready (`awaitDurableStores`, and the fixture container's `awaitReady`). `rememberTheoriaShell` seeds the saved-state tab route and the pager's initial page from `HomeTabStore.lastTab`, so saved instance state still wins on recreation, and `HomeTabStore.save` keeps the in-memory tab current for the next Activity in the same process.
- Setup after entry is background work that cannot block. The account availability refresh already runs once per process at container start (`SourceReadiness`), and `ActiveProfileCoordinationEffect` ensures the profile Codex, so `ShellStartupEffects` only dispatches `SettingsAction.RefreshAccounts`, once per shell instance: it is asynchronous and idempotent, and per shell rather than per owner so a Settings owner recreated after process death still loads its accounts.
- The update check starts after entry, once per visit (`beginStartup`), and asks the process-wide `AppUpdater`, which answers from its cached release list and runs discovery under its own budget ([0237](0237-release-discovery-is-cached-bounded-and-owned-once.md)); entry has no update timeout of its own. `KEY_CHECKED_VERSION` keeps a visit restored after process death from checking again unless the installed version changed, so a restore after an install still reconciles it. It is silent while checking, when there is no update and when the check fails, which only reaches Diagnostics. An eligible update opens the update sheet in `ShellUpdateHost` from `ShellDialogs`, inside the unlocked shell. The sheet is only a view of the process-wide target ([0204](0204-update-feed-and-download-rules.md)): a prompt, then progress, install or retry (`updateSheetContent`). Back closes it without recording a decision or stopping a download (`dismissUpdateSheet`). Every state after the prompt offers "Continue current version". On progress and ready it cancels a download that has not committed or a preparation and closes the sheet; a download already committing finishes (`continueCurrentVersion`). A command names its release, not what was on screen, so a failure that lands before the tap is handled keeps the sheet, which then shows it. Only the failure card's own button forgets a failure (`dismissFailedUpdate`). A launch or settings error that lands in that moment, or any failure that lands as Back closes the sheet, stays on the target but may go unannounced. Skip and Remind later are stored before the sheet closes. The prompt takes one choice: while a decision is being stored it takes no download or install (`actionableRelease`); Download and Install claim the target in the tap and end the offer, and a release already being acquired or prepared takes no decision (`decideOnOffer`). Nothing is offered while the target is `Unloaded`. A failure after the user started shows in the sheet at once, or as `UpdateFailed` when the sheet is closed. A visit restored after process death shows its update again only while the target is still that release, and launches nothing.
- External entry wins. An accepted incoming link (VIEW or SEND, Codex import, Pixiv callback, including one restored from saved state) or an opened series notification (`ExternalEntry`) marks the visit: the automatic prompt is not shown for it, and one already showing is withdrawn without recording a choice. An operation the user already started is never interrupted.

## Consequences

Cold launch no longer pays for the feed's latency or timeout, and links open on the first frames. The prompt can now appear over content in use, which is why it is dismissable and suppressed for external visits. Bringing back a gate would mean keying the navigation surface on update or setup state again, which the entry test below fails.

## Applies to

- `app/src/main/java/com/theoriacodex/app/ui/TheoriaApp.kt`: `TheoriaAppShellContent`, `ShellDialogs`
- `app/src/main/java/com/theoriacodex/app/ui/ShellUpdateHost.kt`: `ShellUpdateHost`
- `app/src/main/java/com/theoriacodex/app/ui/TheoriaShell.kt`: `rememberTheoriaShell`, `awaitNavGraph`
- `app/src/main/java/com/theoriacodex/app/ui/TheoriaShellEffects.kt`: `ShellStartupEffects`, `ShellIncomingUriEffects`, `HomeTabEffects`
- `app/src/main/java/com/theoriacodex/app/di/HomeTabStore.kt`: `HomeTabStore`
- `app/src/main/java/com/theoriacodex/app/di/TheoriaAppContainer.kt`: `awaitDurableStores`
- `app/src/main/java/com/theoriacodex/app/di/SourceReadiness.kt`: `SourceReadiness`
- `app/src/main/java/com/theoriacodex/app/appshell/AppShellViewModel.kt`: `beginStartup`, `continueCurrentVersion`, `dismissFailedUpdate`, `dismissUpdateSheet`, `actionableRelease`, `decideOnOffer`, `reconcileUpdate`, `ExternalEntry`, `UpdateFailed`
- `app/src/main/java/com/theoriacodex/app/appshell/UpdateSheet.kt`: `updateSheetContent`
- `app/src/fixtures/java/com/theoriacodex/app/fixtures/JourneyAppContainer.kt`: `awaitReady`

## Guarded by

- `app/src/test/java/com/theoriacodex/app/ui/routes/EntryWithoutUpdaterTest.kt`: `the app opens on its saved tab and takes a link while the update check never answers (ADR 0236)`
- `app/src/test/java/com/theoriacodex/app/appshell/UpdateOwnershipTest.kt`: `a failed background check stays silent and does not repeat (ADR 0236)`
- `app/src/test/java/com/theoriacodex/app/appshell/UpdateOwnershipTest.kt`: `a failure after the user started shows at once and offers a retry (ADR 0236)`
- `app/src/test/java/com/theoriacodex/app/appshell/UpdateOwnershipTest.kt`: `a failure after the update was closed still tells the user at once (ADR 0236)`
- `app/src/test/java/com/theoriacodex/app/appshell/UpdateOwnershipTest.kt`: `an install permission screen that cannot open says so at once (ADR 0236)`
- `app/src/test/java/com/theoriacodex/app/appshell/UpdateOwnershipTest.kt`: `continuing with the current version during a download stops it and closes the update (ADR 0236)`, `continuing with the current version while a download is stored closes the update (ADR 0236)`, `dismissing a failed update forgets the failure (ADR 0236)`, `a failure that lands before Continue on the progress card runs stays on screen (ADR 0236)`, `a download that fails after Continue was refused while storing is still announced (ADR 0236)`
- `app/src/test/java/com/theoriacodex/app/appshell/UpdateOwnershipTest.kt`: `an installer return keeps the update below its version and closes it once installed (ADR 0236)`
- `app/src/test/java/com/theoriacodex/app/appshell/UpdateOwnershipTest.kt`: `a visit that arrives with a link or notification never gets the automatic prompt (ADR 0236)`
- `app/src/test/java/com/theoriacodex/app/appshell/UpdateOwnershipTest.kt`: `an external entry never interrupts an operation the user started (ADR 0236)`
- `app/src/test/java/com/theoriacodex/app/appshell/UpdateOwnershipTest.kt`: `once Download is tapped the prompt takes no decision (ADR 0236)`
- `app/src/test/java/com/theoriacodex/app/appshell/UpdateOwnershipTest.kt`: `a decision being stored takes no download (ADR 0236)`
- `app/src/test/java/com/theoriacodex/app/appshell/UpdateOwnershipTest.kt`: `a decision being stored takes no install (ADR 0236)`
- `app/src/test/java/com/theoriacodex/app/appshell/UpdateOwnershipTest.kt`: `a prompt whose release is already downloading takes no decision (ADR 0236)`
- `app/src/test/java/com/theoriacodex/app/appshell/UpdateOwnershipTest.kt`: `once Install is tapped the prompt takes no decision (ADR 0236)`
- Left to prose: that the prompt and its waits render only inside the unlocked shell follows from `ShellDialogs` living under `AppLockGate`'s unlocked content; a host test of the lock is not worth its harness here.
