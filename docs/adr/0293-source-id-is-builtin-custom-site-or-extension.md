# 0293. A source id is built-in, a Custom Site or an extension source

Status: Accepted

## Context

Extension ids (`custom_mihon_<number>`, `custom_aniyomi_<number>`) follow the Custom Site id grammar, so stored
posts, share links and backups parse both the same way ([0007](0007-series-sources-and-extensions.md)). One test,
"starts with `custom_`", answered for both kinds. Code that meant "a site the user added, with a stored profile
and key" therefore also caught extensions: importing a Codex that held a chapter offered to add a site named
after the extension's number. The address `https://mihon.123` would also have become a Custom Site with an
extension's id.

## Decision

- Each source id is exactly one of three kinds: built-in (`SourceKey.builtIns`), Custom Site
  (`SourceKey.isCustomSite`) or extension source (`isExtensionSource`). No test covers two kinds. Code that means
  two names both, or asks whether the source is in `SourceKey.builtIns`.
- `CustomSourceIds` owns every `custom_` shape. An extension id is an extension prefix followed by digits only.
- Custom Sites cannot take an extension's shape. A typed address that would derive one is an unsupported host, and
  a `SiteProfile` or a stored site key with such an id is refused (`CustomSourceIds.isSite`).
- `CustomSourceIds.isValid` still accepts extension ids. `SourceKey.parse` and stored credentials read through it,
  so refusing them there would drop every stored episode and chapter post and every shared series link.
- `SourceKey.requestHeaders()` is empty for an extension source. The app knows no address for it, only a label
  made from its id, so a Referer built from that label names a site that does not exist. Extension pictures go
  through the extension's own client, which ignores the app's headers
  ([0059](0059-extension-image-tags.md)), and an episode's streams bring their own
  ([0116](0116-stream-playback-requests.md)). A picture whose extension is not on is requested
  without either header.
- `SourceKey.presentation()` falls back to a generated entry for both other kinds, so every source has a name.

## Consequences

Stored ids do not change, so nothing is migrated. A new kind of source needs its own shape in `CustomSourceIds`
and its own test, and must be excluded from `isCustomSite`.

## Applies to

- `core-domain/src/main/kotlin/com/theoriacodex/domain/source/CustomSites.kt`: `CustomSourceIds`, `isExtension`, `isSite`, `isValid`, `SiteAddress`, `SiteProfile`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/model/SourceKey.kt`: `isCustomSite`, `parse`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/series/SeriesKind.kt`: `isExtensionSource`
- `feature-settings/src/main/kotlin/com/theoriacodex/app/sourceauth/VersionedSourceCredentialsStore.kt`: `save`
- `media-kit/src/main/kotlin/com/theoriacodex/app/source/SourceMetadata.kt`: `requestHeaders`, `customSourcePresentation`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/transfer/CodexTransferService.kt`: `missingSiteHosts`

## Guarded by

- `core-domain/src/test/kotlin/com/theoriacodex/domain/model/SourceKeyTest.kt`: `an extension id parses as a source but is not a Custom Site (ADR 0293)`
- `core-domain/src/test/kotlin/com/theoriacodex/domain/source/CustomSitesTest.kt`: `an address or profile whose id would be an extension's is refused (ADR 0293)`
- `feature-settings/src/test/kotlin/com/theoriacodex/app/sourceauth/VersionedSourceCredentialsStoreTest.kt`: `a key is never stored under an extension's id (ADR 0293)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/transfer/CodexTransferServiceTest.kt`: `an import names missing Custom Sites to add but never a missing extension (ADR 0293)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/source/SourceMetadataTest.kt`: `an extension source keeps a presentation but sends no headers of its own (ADR 0293)`
