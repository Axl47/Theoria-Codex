# 0212. Settings navigation, the Series sheet, and how post tag chips are built

Status: Accepted

## Context

These decisions were recorded as code comments in `SettingsScreen` and `PostTagActionSection` until #386 moved
`SettingsScreen` into feature-settings and split the tag-term code out into a new `PostTagActionTerms.kt`. The comment
ratchet gave the moved and the new file no allowance, so the comments were deleted rather than carried. Each is restated here and was
checked against the code it describes.

## Decision

Settings:

- Settings shows current values beside their names. Controls and Downloads open pages. A short choice opens a
  sheet over the page that owns it. Local search shares the global setting definitions, keywords and actions.
- Back from the entry page (`closesFrom`) closes Settings. Sharing and comparing from Stats return there, including
  the open Wrapped recap if present. Direct links from Search return to Search. Other child pages return home.
- The updates section follows Viewing. Check for updates remains available on every build because it checks followed
  series, creators and saved searches (ADR 0250). Only builds with extensions offer automatic removal of finished chapter and episode downloads
  and show Extensions under Sources (ADR 0221).
- The Check for updates sheet holds a single choice, so choosing an interval closes it. Its Notification settings button
  leaves the sheet open.
- While a check is scheduled but the app may not post notifications, the Check for updates row reads
  "Notifications off" instead of the interval. While the app may not notify, the sheet offers the app's notification
  settings, whatever the interval: once the permission is refused repeatedly, Android stops showing its prompt, and
  the system settings are the only way back. Whether the app may notify is read again every time Settings resumes, so
  returning from the system settings updates the row.
- Compare opens the system file picker once each time the Compare page is entered without a file, with the originating
  page kept behind the picker. A readable stats file opens the comparison; a cancelled pick or an unreadable file goes
  back as Back would.
- The Storage page shows its own cache controls only when the library transfer tools, which include cache controls,
  are absent.

Post tag chips:

- Tag groups are ordered artist, series, character, tag, group, type, language: the most identifying types first,
  since they make the most useful searches.
- A tag with a provider translation shows `translation · native` on its chip, and the chip still searches the native
  tag.
- Counts a provider supplies are keyed by the same normalized `SearchTerm` (trimmed value, blank namespace dropped) as
  the chips, so each count finds its chip.

## Consequences

Builds without extensions omit automatic removal and Extensions and need no series dependencies in feature-settings.
Adding a second choice to the Check for updates sheet means it should stop closing on choice. Changing the tag-term
normalization means changing it for both the chips and the supplied counts.

## Applies to

- `feature-settings/src/main/kotlin/com/theoriacodex/app/settings/SettingsScreen.kt`: `SettingsScreen`,
  `SettingsHomeGroups`, `StatsFilePicker`, `FallbackCacheControls`
- `feature-settings/src/main/kotlin/com/theoriacodex/app/settings/SeriesSettingsGroup.kt`: `SeriesSettingsGroup`,
  `notificationSettingsOpener`
- `feature-settings/src/main/kotlin/com/theoriacodex/app/settings/DownloadPreferencesSection.kt`: `SettingsChoiceSheet`
- `app/src/main/java/com/theoriacodex/app/ui/SettingsScreenDestination.kt`: `SettingsScreenDestination`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/tags/PostTagActionTerms.kt`: `postTagFacetOrder`, `tagTranslations`,
  `postTagChipLabel`, `postActionSuppliedCounts`

## Guarded by

- `feature-settings/src/test/kotlin/com/theoriacodex/app/settings/SeriesSettingsGroupTest.kt`: `series update interval and cleanup sit together below viewing (ADR 0212)`
- `feature-settings/src/test/kotlin/com/theoriacodex/app/settings/SeriesSettingsGroupTest.kt`: `without extensions update checks remain available (ADR 0212)`
- Left to prose: the notification-permission row text, sheet closing and tag-chip rules have no test yet.
