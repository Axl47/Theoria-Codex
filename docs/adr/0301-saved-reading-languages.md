# 0301. Saved reading languages set the defaults from then on, and leave installed extensions as they are

Status: Accepted

## Context

An extension whose languages the reader never touched had no stored choice: which of them are on was worked out afresh from the device's locales each time. Get extensions filtered on the same locales, and a reader who reads more than the phone's language had to pick it again on every visit. Saving a set of reading languages and feeding it to that same working-out would silently turn sources of installed extensions on and off the moment the set changes, and a followed series could lose its source.

## Decision

- `ExtensionChoices.readingLanguages` holds language parts (`es`, not `es-419`). Empty means unset: the device's locales, read each time, as before.
- `ExtensionChoices.defaultsFrom` maps a package to the reading languages its defaults are worked out from. `setReadingLanguages` records the set in force until then for every extension that is on and has none recorded.
- `languagesFor` gives the reader's own choice when there is one, else the defaults worked out from the recorded set, else from the current one. No worked-out list is stored as a choice.
- Saving therefore loads no extension: an extension that is on keeps its languages whether or not its code loads.
- An extension that is off when the set changes gets nothing recorded, so with nothing recorded earlier it starts from the new set when turned on.
- Like trust and the reader's own choice, a record outlives removal, so a reinstalled extension returns as it was.

## Consequences

Turning a language on for an installed extension stays a per-extension choice on its page. A device locale change no longer moves the languages of an extension that was on when the reader saved a set.

## Alternatives

Storing each extension's worked-out list as its choice needs every extension loaded before the set can be saved, loses one that fails to load, and cannot be told apart from what the reader chose.

## Applies to

- `core-domain/src/main/kotlin/com/theoriacodex/domain/series/Extensions.kt`: `ExtensionChoices`, `languagesFor`
- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/ExtensionRegistry.kt`: `setReadingLanguages`
- `app/src/main/java/com/theoriacodex/app/di/DeviceExtensionChoices.kt`: `DeviceExtensionChoices`

## Guarded by

- `extension-host/src/test/kotlin/com/theoriacodex/extensionhost/ExtensionRegistryLanguagesTest.kt`: `saved reading languages decide what a newly turned on extension offers and leave the installed ones alone (ADR 0301)`, `every copy of an extension that is on keeps its languages, and one turned off starts from the new set (ADR 0301)`, `an extension that fails to load while the languages are saved keeps the ones it had (ADR 0301)`
- `feature-series/src/test/kotlin/com/theoriacodex/app/series/ExtensionsScreenTest.kt`: `saved languages show while extensions are still loading, beside the device's (ADR 0301)`, `a language ticked in the dialog stays ticked when a slow repo listing adds another (ADR 0301)`
- `app/src/test/java/com/theoriacodex/app/di/DeviceExtensionChoicesTest.kt`: `a file written before reading languages were saved keeps every choice and reads none (ADR 0301)`
