# 0243. Custom Site links carry only an address, and Codex imports confirm before writing

Status: Accepted

## Context

Custom Sites travelled only inside a whole-profile backup, and a Codex file opened from another app was imported at once, from any `content` or `file` URI, including ones with no type. A shared site is a stranger's instruction to point the app at an arbitrary host, and a site's stored profile sits next to its API key and its User-Agent and Referer headers, none of which may leave the device. A shared Codex file is a stranger's document: its title reached the prompt and the Codex name unfiltered, its snapshot of a post the reader already saved replaced that post's stored row for every Codex holding it, and its post ids reached provider request paths and cache file names (`FileBackedCacheRepository.cacheKey`) unchecked.

## Decision

- A Custom Site is shared as a version 1 Theoria link of type `site` (ADR 0240's format): `https://theoria.axor.dev/open/#v=1&t=site&url=<base address>`. `TheoriaShareLink.CustomSite` holds only a parsed `SiteAddress`, so a link cannot carry a label, family, headers, credentials or icon; the receiver's own probe finds those. Parsing requires an explicit `https://` value and then `SiteAddress.parse` (no user info, no IP-literal brackets, no control characters), so a link names the same canonical base address the sender stored. The Share action sits in the site's own page header, not on every row.
- Opening a site link opens Settings → Sites with the add form filled in and does not probe (`SitesRequest.Add.probe = false`): nothing contacts the named host until the reader taps Check site, and nothing is stored until they tap Add, where the existing `CustomSiteMutation.DuplicateHost` refuses a site already added. A setup request that arrives while the add or edit form is saving is dropped, so a link cannot cancel a half-written add.
- A Codex is still shared as its existing file (`CodexShareFile`). Every import, from another app or the in-app picker, first reads and validates the whole file on a worker thread (`CodexTransferService.read`) and shows "Import “title”?" with its post count; only Import writes, always into a new Codex. Bad files answer once each: unreadable, over 32 MiB (`DocumentTooLargeException`), made by a newer version, or not a Codex file. The title loses control, line-separator and bidirectional-override characters and is capped at 160 characters before it is shown or stored (a duplicate-name suffix may follow). Each dialog button, the progress dialog's Cancel included, acts only on the request it shows, so a button tapped on a dialog that another file has just replaced does nothing. A file counts as made by a newer version only when it still holds a `posts` list; any other JSON is not a Codex file.
- `CodexImportViewModel` owns one import at a time. Opening another file while one is being read or previewed replaces it (the old read is cancelled and its late result dropped); a file opened during an import is ignored. The parsed document lives only from preview to Import, and after a failed import (including a failure to pick the destination profile) until its Retry snackbar, which no longer waits indefinitely, is gone; Retry and its release are keyed by the request that failed, so a stale snackbar never imports a later file.
- An import keeps a post the device already stores over the file's snapshot (`resolveCodexShareImportPost`: stored, then snapshot, then the provider), and the import transaction merges each post with the stored row winning and the file only filling gaps (`RoomCodexLikesRepository.importCodex` through `SharedPosts.restore`, as `restoreItems` does), so importing never rewrites another Codex's posts, even when the row changes while the import resolves. Imported post ids must match `[A-Za-z0-9_-][A-Za-z0-9._~-]*`; imports can only name built-in and Custom Site sources, whose ids already fit, so no stored id or cache key changes.
- Incoming files count as Codex imports only for `content` URIs whose resolved type is `application/json` or `text/json`; the manifest filter no longer lists `file`, the type lookup runs off the main thread, the reader refuses non-`content` URIs itself, and no persistable read grant is taken. App Lock needs nothing new: locked, the app content is not composed, so the incoming URI waits and the preview appears after unlock.
- Cross-source parity: site links work for every Custom Site of every protocol family; Codex files carry posts from every source, Custom Sites included.

## Consequences

Older builds answer a site link with "Update Theoria Codex", as ADR 0240 provides. A site that needed the sender's headers or key probes as blocked or as needing a key on the receiver, who recovers it through the add form's existing browser check, header fields and key entry. A preview or an unsubmitted add form is lost if the process dies; nothing was written, and the reader reopens the link or file. Retrying a failed read means reopening the file. The hosted page (`site/open/index.html`) does not know the `site` type until a separate change; until then, a reader without verified App Links sees its update notice, while `theoriacodex://open/#…` and verified links open the app. Imported post ids from a future source with other characters would need this rule widened.

## Applies to

- `core-domain/src/main/kotlin/com/theoriacodex/domain/links/TheoriaShareLink.kt`: `TheoriaShareLink.CustomSite`, `TheoriaShareLinks.encode`, `TheoriaShareLinks.parse`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/encoding/DisplayText.kt`: `cleanDisplayText`
- `core-data-android/src/main/kotlin/com/theoriacodex/data/android/room/RoomCodexLikesRepository.kt`: `RoomCodexLikesRepository.importCodex`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/PortableDocuments.kt`: `DocumentTooLargeException`, `readBoundedDocument`
- `app-logic/src/main/kotlin/com/theoriacodex/app/customsites/CustomSitesController.kt`: `CustomSitesController.requestSetup`, `SitesRequest.Add`
- `feature-settings/src/main/kotlin/com/theoriacodex/app/settings/sites/CustomSitesViewModel.kt`: `CustomSitesViewModel`
- `feature-settings/src/main/kotlin/com/theoriacodex/app/settings/sites/CustomSiteForms.kt`: `ShareSiteButton`, `EditSitePage`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexShareModels.kt`: `readCodexShareFile`, `codexSharePostId`, `resolveCodexShareImportPost`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/transfer/CodexTransferService.kt`: `CodexTransferService.read`, `CodexTransferService.import`, `CodexImportDocument`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/transfer/CodexImportViewModel.kt`: `CodexImportViewModel`, `CodexImportState`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/transfer/CodexImportHost.kt`: `CodexImportHost`
- `app/src/main/java/com/theoriacodex/app/ui/SharedSiteLinks.kt`: `openSharedSite`
- `app/src/main/java/com/theoriacodex/app/ui/TheoriaAppSupport.kt`: `isCodexImportUri`
- `app/src/main/AndroidManifest.xml`

## Guarded by

- `core-domain/src/test/kotlin/com/theoriacodex/domain/links/TheoriaShareLinkTest.kt`: `a custom site link carries only its canonical https address (ADR 0243)`, `shared titles lose direction overrides as well as control characters (ADR 0243)`
- `feature-settings/src/test/kotlin/com/theoriacodex/app/settings/sites/CustomSitesViewModelTest.kt`: `a shared site opens prefilled without contacting it until Check, and cannot interrupt a save (ADR 0243)`
- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomCollectionStorageTest.kt`: `an imported Codex keeps a post's stored copy (ADR 0243)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/CodexShareModelsTest.kt`: `import keeps a stored post over the file's snapshot and asks a provider last (ADR 0243)`, `imported post ids cannot leave a request path or a cache file name (ADR 0243)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/transfer/CodexImportWorkflowTest.kt`: `complete snapshots import without entering a provider and each bad document has its own answer (ADR 0243)`, `importing never rewrites a post another Codex already holds (ADR 0243)`, `nothing is imported until the preview is confirmed, and cancelling it writes nothing (ADR 0243)`, `a newer file replaces one still being read, and a file opened during an import is ignored (ADR 0243)`, `retry imports the retained document into the same target only for its own failure (ADR 0243)`, `retry after the destination could not be chosen picks it again (ADR 0243)`
- Left to prose: that the manifest admits only `content` JSON files is checked on a device by `MainActivityIntentFilterDeviceTest.codexImportFilterAcceptsOnlyContentJson` (device tests cannot carry this record's tag in their names); that the Share icon sits in the site page header and that the type lookup runs off the main thread are checked by reading the code and on a device.
