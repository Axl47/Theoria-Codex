# 0193. Settings can be opened from anywhere and every setting has exactly one binding in the search box

Status: Accepted

## Context

Settings is reachable from its own row, from Search's box, from banners and from other screens, sometimes during startup, and each entry must return the user to where they came from. The search box lists every setting definition, but some cannot be opened or changed from there. The settings view model needs the app container, which the feature module cannot name.

## Decision

- `SettingsScreenDestination` remembers the page Settings was opened at (`closesFrom`); Back from the entry page closes Settings. Share and Compare opened from Stats return to Stats. Other child pages return to the Settings home.
- `openSettings` opens the requested page above the current screen, optionally with a choice sheet over its parent page. `showSettingsRoute` waits until the navigation graph is set before pushing the route, so a jump in the first frames still lands; the last tab is restored before the first frame (see [0332](0332-app-entry-never-waits-on-the-updater.md)), so nothing covers Settings afterwards.
- `settingsViewModelFactory` lives in `:app` because `:feature-settings` cannot name the container; the dependencies are read only when the view model is first created.
- `SETTING_BINDINGS` binds every setting definition id to what opens or changes it, and a test checks that none is missing. `SettingBinding.InSearch` is for a setting Search offers itself, beside the sheet it opens; `SettingBinding.InViewer` is for one set from the Viewer's playback menu, which needs a video open, so the search box has no entry for it. `searchSettingEntries` leaves out definitions this build cannot open (Diagnostics without a report, and Extensions and Delete finished downloads without extensions; Check for updates is always offered).
- Search opens the matching Settings row for recommendation profiles, link handling and App lock. Choosing a result never changes the setting. The existing control handles changes, including device-owner confirmation for App lock. Back returns to Search.
- Stats comparison keeps the originating page visible while the file picker covers it (`choosingStatsFile`), until a file is chosen.
- The Picture tags page explains what tagging does (hidden tags, For You and save suggestions) while the model is not ready, so the user reads it before the model download rather than after.
- The Series updates row shows "notifications off" instead of its interval when notifications are disabled and a check is scheduled, because a check that cannot announce what it finds is silent. `notificationSettingsOpener` reads the permission again on every resume and offers the app's notification settings, since the system stops showing its permission prompt once it was refused and its settings are the only way back.

## Consequences

A new setting definition fails the binding test until it is bound. A new entry point to Settings should go through `openSettings` so that it waits for startup and returns correctly.

## Applies to

- `app/src/main/java/com/theoriacodex/app/ui/SettingsScreenDestination.kt`: `SettingsScreenDestination`, `openSettings`, `showSettingsRoute`
- `app/src/main/java/com/theoriacodex/app/ui/SettingsViewModelFactory.kt`: `settingsViewModelFactory`
- `feature-settings/src/main/kotlin/com/theoriacodex/app/settings/SearchSettingBindings.kt`: `SettingBinding`, `SETTING_BINDINGS`, `searchSettingEntries`
- `feature-settings/src/main/kotlin/com/theoriacodex/app/settings/SettingsScreen.kt`: `SettingsScreen`
- `feature-settings/src/main/kotlin/com/theoriacodex/app/settings/SeriesSettingsGroup.kt`: `SeriesSettingsGroup`, `notificationSettingsOpener`
- `app/src/main/java/com/theoriacodex/app/settings/PictureTagsEntry.kt`: `rememberPictureTagsEntry`
