# 0193. Settings can be opened from anywhere and every setting has exactly one binding in the search box

Status: Accepted

## Context

Settings is reachable from its own row, from Search's box, from banners and from other screens, sometimes during startup, and each entry must return the user to where they came from. The search box lists every setting definition, but some cannot be opened or changed from there. The settings view model needs the app container, which the feature module cannot name.

## Decision

- Each Settings page is its own screen ([0350](0350-app-owned-back-stack.md)), so Back returns to whatever opened it: Search, another page or a banner.
- `openSettings` opens a `SettingsLink` above the current screen, optionally with a choice sheet over it, and does nothing when that page is already on top or when Sites is asked for while one of its pages is. Entering Settings from outside clears half-typed account keys; moving between its pages does not.
- `settingsViewModelFactory` lives in `:app` because `:feature-settings` cannot name the container; the dependencies are read only when the view model is first created.
- `SETTING_BINDINGS` binds every setting definition id to what opens or changes it, and a test checks that none is missing. `SettingBinding.InSearch` is for a setting Search offers itself, beside the sheet it opens; `SettingBinding.InViewer` is for one set from the Viewer's playback menu, which needs a video open, so the search box has no entry for it. `searchSettingEntries` leaves out definitions this build cannot open (Diagnostics without a report, and Extensions and Delete finished downloads without extensions; Check for updates is always offered).
- Search opens the matching Settings row for recommendation profiles, link handling and App lock. Choosing a result never changes the setting. The existing control handles changes, including device-owner confirmation for App lock. Back returns to Search.
- Compare opens the file picker over the page that asked (`rememberStatsFilePicker`) and opens the comparison only once a readable file is chosen, so a cancelled pick or a bad file leaves the user where they were. The read belongs to `StatsComparisons`, so it survives App Lock and rotation; it opens nothing once the page or Home tab that asked is no longer shown, and asking again drops it. Each comparison keeps its own file in memory, so after process death it closes to the page below.
- The Picture tags page explains what tagging does (hidden tags, For You and save suggestions) while the model is not ready, so the user reads it before the model download rather than after.
- The Series updates row shows "notifications off" instead of its interval when notifications are disabled and a check is scheduled, because a check that cannot announce what it finds is silent. `notificationSettingsOpener` reads the permission again on every resume and offers the app's notification settings, since the system stops showing its permission prompt once it was refused and its settings are the only way back.

## Consequences

A new setting definition fails the binding test until it is bound. A new entry point to Settings should go through `openSettings` so that it returns correctly and clears unsaved keys once.

## Applies to

- `app/src/main/java/com/theoriacodex/app/ui/SettingsScreenDestination.kt`: `SettingsScreenDestination`, `openSettings`
- `app/src/main/java/com/theoriacodex/app/ui/StatsFilePicker.kt`: `rememberStatsFilePicker`, `StatsComparisons`
- `app/src/main/java/com/theoriacodex/app/ui/SettingsViewModelFactory.kt`: `settingsViewModelFactory`
- `feature-settings/src/main/kotlin/com/theoriacodex/app/settings/SearchSettingBindings.kt`: `SettingBinding`, `SETTING_BINDINGS`, `searchSettingEntries`
- `feature-settings/src/main/kotlin/com/theoriacodex/app/settings/SettingsScreen.kt`: `SettingsScreen`
- `feature-settings/src/main/kotlin/com/theoriacodex/app/settings/SeriesSettingsGroup.kt`: `SeriesSettingsGroup`, `notificationSettingsOpener`
- `app/src/main/java/com/theoriacodex/app/settings/PictureTagsEntry.kt`: `rememberPictureTagsEntry`
