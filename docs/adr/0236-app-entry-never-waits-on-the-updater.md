# 0236. App entry never waits on the updater or on shell setup

Status: Accepted

## Context

Entry used to sit behind a startup surface until the update check answered (bounded by `UPDATE_CHECK_TIMEOUT_MS`, then a pause after a failure) and a serial setup chain finished (account refresh, profile Codex, Settings account refresh, tab restore). Links, series notifications, the source health check and the tab restore all waited on that gate, so a slow or unreachable release feed delayed every cold launch and every link opened from outside. The prompt's only way out while installing was offered after the installer returned.

## Decision

- `TheoriaAppShellContent` composes `TheoriaNavigationSurface` as soon as the container is ready and the app is unlocked; nothing in the shell keys on update or setup state. Effects that navigate wait for the navigation graph itself (`awaitNavGraph`), never for a readiness flag.
- The first frame shows the saved tab. `HomeTabStore.restore` reads the stored tab, and applies the Library section of a retired tab, while the container becomes ready (`awaitDurableStores`, and the fixture container's `awaitReady`). `rememberTheoriaShell` seeds the saved-state tab route and the pager's initial page from `HomeTabStore.lastTab`, so saved instance state still wins on recreation, and `HomeTabStore.save` keeps the in-memory tab current for the next Activity in the same process.
- Setup after entry is background work that cannot block. The account availability refresh already runs once per process at container start (`SourceReadiness`), and `ActiveProfileCoordinationEffect` ensures the profile Codex, so `ShellStartupEffects` only dispatches `SettingsAction.RefreshAccounts`, once per shell instance: it is asynchronous and idempotent, and per shell rather than per owner so a Settings owner recreated after process death still loads its accounts.
- The update check starts after entry, once per visit (`beginStartup`), and asks the process-wide `AppUpdater`, which answers from its cached release list and runs discovery under its own budget ([0237](0237-release-discovery-is-cached-bounded-and-owned-once.md)); entry has no update timeout of its own. `KEY_CHECKED_VERSION` keeps a visit restored after process death from checking again unless the installed version changed, so a restore after an install still reconciles it. It is silent while checking, when there is no update and when the check fails, which only reaches Diagnostics. An eligible update, download and install progress, and the install-permission and installer-return waits render in `ShellUpdateHost` from `ShellDialogs`, inside the unlocked shell. Every waiting state offers "Continue current version" (`continueCurrentVersion`, which cancels a running download), and back dismisses the prompt for the visit without recording a decision (`dismissUpdatePrompt`). A failure after the user chose to install is shown at once (`UpdateFailed`), with no pause. An install-permission screen that cannot be opened counts as such a failure (`unknownSourcesSettingsUnavailable`), so that wait cannot hang on a screen that never appeared. `onInstallerReturn` handles a return whenever an install is pending.
- External entry wins. An accepted incoming link (VIEW or SEND, Codex import, Pixiv callback, including one restored from saved state) or an opened series notification (`ExternalEntry`) marks the visit: the automatic prompt is not shown for it, and one already showing is withdrawn without recording a choice. An install the user already started is never interrupted.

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
- `app/src/main/java/com/theoriacodex/app/appshell/AppShellViewModel.kt`: `beginStartup`, `continueCurrentVersion`, `dismissUpdatePrompt`, `onInstallerReturn`, `ExternalEntry`, `UpdateFailed`, `unknownSourcesSettingsUnavailable`
- `app/src/fixtures/java/com/theoriacodex/app/fixtures/JourneyAppContainer.kt`: `awaitReady`

## Guarded by

- `app/src/test/java/com/theoriacodex/app/ui/routes/EntryWithoutUpdaterTest.kt`: `the app opens on its saved tab and takes a link while the update check never answers (ADR 0236)`
- `app/src/test/java/com/theoriacodex/app/appshell/StartupUpdateOwnershipTest.kt`: `a visit that arrives with a link or notification never gets the automatic prompt (ADR 0236)`
- `app/src/test/java/com/theoriacodex/app/appshell/StartupUpdateOwnershipTest.kt`: `an external entry never interrupts an install the user started (ADR 0236)`
- `app/src/test/java/com/theoriacodex/app/appshell/StartupUpdateOwnershipTest.kt`: `a failed background check stays silent and does not repeat (ADR 0236)`
- `app/src/test/java/com/theoriacodex/app/appshell/StartupUpdateOwnershipTest.kt`: `a failure after the user chose to install tells them at once and closes the update (ADR 0236)`
- `app/src/test/java/com/theoriacodex/app/appshell/StartupUpdateOwnershipTest.kt`: `an install permission screen that cannot open tells them at once and closes the update (ADR 0236)`
- `app/src/test/java/com/theoriacodex/app/appshell/StartupUpdateOwnershipTest.kt`: `continuing with the current version during a download stops it and closes the update (ADR 0236)`
- `app/src/test/java/com/theoriacodex/app/appshell/StartupUpdateOwnershipTest.kt`: `an installer return inside the running app finishes or keeps waiting by installed version (ADR 0236)`
- Left to prose: that the prompt and its waits render only inside the unlocked shell follows from `ShellDialogs` living under `AppLockGate`'s unlocked content; a host test of the lock is not worth its harness here.
