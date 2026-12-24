# 0350. The app owns its back stack, and its screens outlive the host that draws them

Status: Accepted

## Context

Navigation 3 draws a list of screens the app keeps, so the app decides what the list is, how it is saved and what each
screen owns. Its ready-made helpers decide three of those wrongly for this app:

- `rememberViewModelStoreProvider` clears every screen's ViewModels when the host leaves composition while the Activity
  is alive. `AppLockGate` removes the whole app from composition while locked, so each lock would empty every open
  feed, search and Viewer.
- `rememberNavBackStack` saves each screen under its Kotlin class name, which R8 renames differently in each release.
- A screen's saved values are collected only while it is drawn, so what a covered Search holds behind a Viewer would be
  missing when Android ends the process.

The host also lets a covered screen run until the transition over it ends, so two Viewers would play side by side.

## Decision

- `AppBackStack` is the list, held by an Activity ViewModel under a fixed key (a ViewModel's default key contains its
  class name). Home is always first. Each `BackStackEntry` links to the entry `below` it, so what depends on the
  screens underneath (`searchOrigin`, `viewersBelow`) is worked out once when it opens and stays true while it closes.
- `AppScreen` lists every screen as a type with a fixed `@SerialName`. A name, like that of an enum value a screen
  carries, is never changed or reused, and a new field needs a default. `decodeBackStack` reads each entry on its own: at the first it cannot read it keeps those
  below, and a list without Home first or with a repeated id opens Home. An update keeps the list of screens; a
  screen's own saved values may be lost with it, as before.
- `TheoriaScreenHost` is the only `NavDisplay`. ViewModel stores come from a `ViewModelStoreProvider` on the Activity,
  so they survive a lock and a recreation. An entry closed while no host was there to release it is released, with its
  Compose state, when one returns (`releaseClosed`).
- A back gesture that ends after another screen opened over the one it began on closes nothing (`AppBackStack.backFrom`).
  One whose screen has already closed counts for the screen now on top, since a Codex answers Back until it redraws.
  The screen it began on is the one last drawn, not the one on top when the gesture is first noticed a frame later.
  Every Back handler that closes a screen asks `backFrom`.
- A covered screen drops its Back handlers at once, though its cards still play, so Back during a slide closes the
  screen that is arriving. Screens other than the Viewer handle Back only through `ScreenBackHandler`, which reads
  `LocalScreenCovered`; the Viewer stops when covered and reads it for a gesture already under way. Disabling a covered
  screen's whole dispatcher instead would reach into its dialogs, which inherit locals but get Back in their own window.
- Each entry owns a `SavedStateRegistryOwner` (`EntrySavedState`), saved with the list whether or not it is drawn.
- `CoveredLifecycle` caps a covered Viewer, and any screen a Viewer opens over, at created from the moment the other
  screen opens. Any other covered screen runs until the transition over it ends, so its cards keep playing while they
  are visible. A screen that is arriving is exempt, so the one a back gesture reveals is awake during the preview. A screen that is no longer drawn
  has a destroyed lifecycle and gets a new one when it returns; what must outlive that belongs in its ViewModel.
- Opening the screen already on top with `reuseTop` keeps its id, ViewModels and saved values and raises its
  `revision`. Only the Viewer restarts its content on a new revision.
- Every page of Settings, Sites and Extensions is a screen of its own, so Back always returns to the page it was
  opened from. Pages of one visit (Sites with its built-in sites and form, or an unbroken run of Extensions pages)
  share the ViewModel store of the entry that started it (`visitStart`, `rememberVisitOwner`): a half-typed form, an
  Undo and a loaded list survive moving between them and end with the visit. A shared repo link starts its own visit.
  A feature module never sees the list; its pages ask to open or close through callbacks. Shared notices and questions
  show on the page on top alone.
- A screen that is not on top takes no touches (`touchedOnlyOnTop`), so a second tap during a transition does nothing.
  Sheets and dialogs draw in windows of their own, so the callbacks of Settings, Sites and Extensions also check that
  their page is on top (`onTop`).
- `ScreenFrame` draws the background, the bottom inset, the Viewer's return hold and the Codex morph around every
  screen, so a new screen cannot leave any of them out.

## Consequences

Navigation is a plain list a test can hold without a host, and an effect may change it before the host exists, so
nothing waits for a graph. The app now answers for the saved format: renaming a screen's type is free, renaming its
serial name is not. A screen saved by a version on Navigation 2 cannot be read, so the first start after that update
opens Home.

A covered card may still pause for up to about a second when its clip loops on a device whose decoder is behind: the
player counts the new round as ready only once its first frame is drawn, and waits for it with the video already loaded.
The app did not stop it and cannot hurry it, so the device test does not read `isPlaying` at one instant. It fails if a
player is told to stop, swapped or reset during the slide, and needs both videos to draw new frames part of the way out.

The entry's lifecycle must be created on the main thread, so building or decoding a list off it fails.

## Applies to

- `app/src/main/java/com/theoriacodex/app/ui/backstack/AppBackStack.kt`: `AppBackStack`, `AppBackStack.backFrom`, `AppBackStackOwner`, `encodeBackStack`, `decodeBackStack`, `rememberAppBackStack`
- `app/src/main/java/com/theoriacodex/app/ui/backstack/AppScreen.kt`: `AppScreen`, `visitStart`
- `app/src/main/java/com/theoriacodex/app/ui/backstack/BackStackEntry.kt`: `BackStackEntry`, `EntryMarks`, `EntrySavedState`
- `app/src/main/java/com/theoriacodex/app/ui/backstack/CoveredLifecycle.kt`: `CoveredLifecycle`
- `app/src/main/java/com/theoriacodex/app/ui/AppNavigation.kt`: `TheoriaScreenHost`, `rememberVisitOwner`, `ScreenFrame`
- `ui-kit/src/main/kotlin/com/theoriacodex/app/ui/SharedNavigation.kt`: `ScreenBackHandler`, `LocalScreenCovered`

## Guarded by

- `app/src/androidTest/java/com/theoriacodex/app/journeys/FeedSimultaneousAutoplayJourneyTest.kt`: `cardsPlayOnWhileAnotherScreenSlidesOverThem_adr_0350`
- `app/src/test/java/com/theoriacodex/app/ui/host/NavigationHostTest.kt`: `lock keeps every screen, its state and its scroll position (ADR 0350)`
- `app/src/test/java/com/theoriacodex/app/ui/host/NavigationHostTest.kt`: `going back and locking in one frame still releases the closed screen (ADR 0350)`
- `app/src/test/java/com/theoriacodex/app/ui/host/NavigationHostTest.kt`: `a Viewer replaced in place shows the new post (ADR 0350)`
- `app/src/test/java/com/theoriacodex/app/ui/host/NavigationHostTest.kt`: `a covered Viewer stops at once, and Home wakes only while a gesture previews it (ADR 0350)`, `Home plays on until the screen sliding over it has arrived, and stops at once under a Viewer (ADR 0350)`
- `app/src/test/java/com/theoriacodex/app/ui/host/NavigationHostTest.kt`: `a screen on its way out takes no touches (ADR 0350)`
- `app/src/test/java/com/theoriacodex/app/ui/host/NavigationHostTest.kt`: `Back while a screen slides in closes that screen, whatever it covers (ADR 0350)`
- `feature-series/src/test/kotlin/com/theoriacodex/app/ui/TabBackHandlerTest.kt`: `back passes over a covered screen, also inside its tabs (ADR 0350)`
- `app/src/test/java/com/theoriacodex/app/ui/backstack/AppBackStackTest.kt`: `Home never leaves, and every closed screen not yet released is released once (ADR 0350)`
- `app/src/test/java/com/theoriacodex/app/ui/backstack/AppBackStackTest.kt`: `reusing the top keeps its id and marks but is a new entry, and only the same kind is reused (ADR 0350)`
- `app/src/test/java/com/theoriacodex/app/ui/backstack/AppBackStackTest.kt`: `a screen belongs to the nearest Search under it, and a trail is the unbroken run of Viewers (ADR 0350)`
- `app/src/test/java/com/theoriacodex/app/ui/backstack/AppBackStackTest.kt`: `a list saved by an earlier release loads every screen (ADR 0350)`
- `app/src/test/java/com/theoriacodex/app/ui/backstack/AppBackStackTest.kt`: `a damaged list keeps what is readable below the damage, and never crashes (ADR 0350)`
- `app/src/test/java/com/theoriacodex/app/ui/NavigationMovesTest.kt`: `pages of one visit share its first screen, and a shared repository or another visit starts its own (ADR 0350)`
- `app/src/test/java/com/theoriacodex/app/ui/NavigationMovesTest.kt`: `a visit keeps its data owner until its first screen closes (ADR 0350)`
- `app/src/androidTest/java/com/theoriacodex/app/journeys/SettingsPagesJourneyTest.kt`: `backRetracesSitesPagesAndAHalfTypedSiteSurvivesARecreation_adr_0350`
- `app/src/releaseAcceptance/java/com/theoriacodex/app/acceptance/BackStackAcceptance.kt`: `verifySavedScreens` loads every screen in the minified build
- `app/src/test/java/com/theoriacodex/app/ui/host/NavigationHostTest.kt`: `a screen opened during a gesture stays, whether the gesture is cancelled or completed (ADR 0350)`
- `app/src/test/java/com/theoriacodex/app/ui/host/NavigationHostTest.kt`: `a second Back before a closed Codex redraws closes the screen under it (ADR 0350)`
- `scripts/tests/test_screen_exit_rules.py`: `test_reports_a_second_screen_host_and_another_navigation_library_adr_0350`
- Left to prose: that the phone's own back gesture feels the same; only the owner can judge it.
