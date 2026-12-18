# 0310. The offline catalog loads from an index that each copy's manifest confirms

Status: Accepted

## Context

ADR 0213 took the offline catalog's first scan off the startup gate, but the scan still ran at every launch: it listed every download folder, decoded every manifest and read the length of every page. On an emulator, a library of 300 chapters with 20 pages each took about 570 ms (median of seven), and a Viewer opened at launch, keep-offline decisions, Series download states and the Offline sheet waited for it. The cost grew with every download, although nothing but this store changes the folder.

## Decision

- The store keeps `catalog-index.json` inside the offline folder: one entry per usable copy with its folder, post id, owners, page count, bytes, lead pages relative to the folder, and the size and modified time of the manifest it was read from. Folders without a usable copy and partial episode folders are never indexed; they are read at each load as before.
- A load reads the index and lists the folder once. A folder whose manifest still has the recorded size and modified time, whose name is its post's digest, and whose lead pages stay inside it is taken from the index without decoding anything. Every other folder takes the scan's path: a manifest that changed or disappeared, a folder the index does not know, staging and partials. Entries whose folders are gone drop out. The disk wins, and the load writes the corrected index.
- A missing index, one that does not decode, has another version or repeats a folder means a full scan, as before this record, followed by a new index. The index is written to a temporary file that is synced and moved over the old one, so a kill leaves either index whole or a stray temporary file that the next load deletes.
- The index is written once at the end of each locked operation that changed a usable copy: a save, an owner added, a removal, `clear`, a load that repaired it, and a `find` or `retain` that found a copy broken. A lookup, a miss, and a save that is stopped or only touches partials write nothing. A failed write is ignored; the stamps keep the next load correct.
- Page lengths are checked when a copy is used: `find` and `retain` read the manifest and every page, and a copy that fails leaves the catalog and the index. `refresh`, behind the Offline sheet, still scans every page. Nothing rescans in the background.
- The snapshot stays null until the first load, and ADR 0213's waits stay: a missing index still means a full scan, and the waits now cost milliseconds.
- The index is a disposable cache, so ADR 0038's fail-closed rule means rebuilding it. Change its version whenever what `readRecord` accepts changes, so a cached verdict never outlives the rule that made it.

## Consequences

Startup and the first Viewer tap no longer depend on page count, only on one folder listing and one metadata read per copy. A page damaged outside the app stays listed as available until that copy is opened or retained, or the Offline sheet is refreshed. An older build ignores the file and counts its few kilobytes as offline bytes; whatever it changes in the folder changes a manifest or the listing, which the next load of this build reads again. The index lives in the offline folder, so it shares that folder's exclusion from backups and device transfer, and profiles never see it: copies belong to owners, not profiles. A manifest rewritten to the same size within the same millisecond after a failed index write would be missed; no operation writes such a manifest, because each changes the owners.

## Applies to

- `core-data/src/main/kotlin/com/theoriacodex/data/repository/OfflineCatalogIndex.kt`: `OfflineCatalogIndex`, `IndexedCopy`, `ManifestStamp`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/OfflineMediaStore.kt`: `loadCatalog`, `restore`, `scanFolder`, `changingCopies`, `persistIndex`, `find`, `retain`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/OfflineMediaCatalog.kt`: `restore`, `indexed`, `takeChanged`

## Guarded by

- `core-data/src/test/kotlin/com/theoriacodex/data/repository/OfflineCatalogIndexTest.kt`: `a restarted store loads its catalog from the index without decoding a manifest (ADR 0310)`, `a missing, unreadable, unknown or half-written index is rebuilt from the folders (ADR 0310)`, `the disk wins over the index for an edited, deleted or unindexed copy, and the index repairs itself (ADR 0310)`, `a copy found broken when it is opened or retained leaves the index (ADR 0310)`, `each change writes the index once, and a lookup, a miss or a stopped save writes nothing (ADR 0310)`, `adds, removals, kills and restarts in any order always load what a scan of the folder finds (ADR 0310)`
- `media-kit/src/androidTest/kotlin/com/theoriacodex/app/media/OfflineCatalogLoadDeviceTest.kt`: `aFreshStoreLoadsAFewHundredChaptersAndMatchesAFullScan_adr_0310`
- Left to prose: changing the index version when `readRecord`'s rules change is a rule for authors.
