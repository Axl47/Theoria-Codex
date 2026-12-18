# 0301. Saved reading languages set the defaults from then on, and leave installed extensions as they are

Status: Accepted

## Context

An extension whose languages the reader never touched had no stored choice: which of them are on was worked out afresh from the device's locales each time. Get extensions filtered on the same locales, and a reader who reads more than the phone's language had to pick it again on every visit. Saving a set of reading languages and feeding it to that same working-out would silently turn sources of installed extensions on and off the moment the set changes, and a followed series could lose its source.

## Decision

- `ExtensionChoices.readingLanguages` holds language parts (`es`, not `es-419`). Empty means unset: the device's locales, read each time, as before.
- `setReadingLanguages` first stores, for every extension that is on at that moment with no language choice of its own, the languages it has on. Those stay; only extensions turned on afterwards start from the new set.
- Copies of one package (installed and from a file) share one stored choice, so it holds every language any of them had on.
- An extension whose code did not load offers no language list, so nothing is stored for it: an empty choice would leave it with no source once it loads.
- An extension that is off when the set changes gets nothing stored either. With no language choice of its own, turning it on starts from the new set.

## Consequences

Turning a language on for an installed extension stays a per-extension choice on its page. A device locale change no longer moves the languages of an extension once the reader has saved a set while it was on.

## Applies to

- `core-domain/src/main/kotlin/com/theoriacodex/domain/series/Extensions.kt`: `ExtensionChoices`, `defaultLanguages`
- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/ExtensionRegistry.kt`: `setReadingLanguages`
- `app/src/main/java/com/theoriacodex/app/di/DeviceExtensionChoices.kt`: `DeviceExtensionChoices`

## Guarded by

- `extension-host/src/test/kotlin/com/theoriacodex/extensionhost/ExtensionRegistryTest.kt`: `saved reading languages decide what a newly turned on extension offers and leave the installed ones alone (ADR 0301)`, `saving reading languages keeps no empty choice for an extension that failed to load (ADR 0301)`, `saving reading languages keeps what every copy that is on offers and nothing for one that is off (ADR 0301)`
- `feature-series/src/test/kotlin/com/theoriacodex/app/series/ExtensionsScreenTest.kt`: `saved languages show while extensions are still loading, beside the device's (ADR 0301)`, `a language ticked in the dialog stays ticked when a slow repo listing adds another (ADR 0301)`
- `app/src/test/java/com/theoriacodex/app/di/DeviceExtensionChoicesTest.kt`: `a file written before reading languages were saved keeps every choice and reads none (ADR 0301)`
