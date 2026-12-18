# 0314. The offline catalog loads from an index that each copy's manifest confirms

Status: Accepted

## Context

ADR 0213 took the offline catalog's first scan off the startup gate, but the scan still ran at every launch: it listed every download folder, decoded every manifest and read the length of every page. On an emulator, a library of 300 chapters with 20 pages each took about 570 ms (median of seven), and a Viewer opened at launch, keep-offline decisions, Series download states and the Offline sheet waited for it. The cost grew with every download, although nothing but this store changes the folder.

## Decision

- The store keeps `catalog-index.json` inside the offline folder: one entry per usable copy with its folder, post id, owners, page count, bytes, lead pages relative to the folder, and the size and modified time of the manifest it was read from. Folders without a usable copy and partial episode folders are never indexed; they are read at each load as before.
- A load reads the index and lists the folder once. A folder whose manifest still has the recorded size and modified time, whose name is its post's digest, and whose lead pages stay inside it is taken from the index without decoding anything. Every other folder takes the scan's path: a manifest that changed or disappeared, a folder the index does not know, staging and partials. Entries whose folders are gone drop out. The disk wins, and the load writes the corrected index.
- The index records the rules its entries were judged by: the manifest version, the post storage schema and the folder's absolute path. A missing index, one that does not decode, has another version or other rules, or repeats a folder, or whose entry lists other than its first `OFFLINE_LEAD_PAGES` pages, means a scan of that folder or of all of them, as before this record, followed by a new index. The index is written to a temporary file and moved over the old one, so a kill leaves either index whole or a stray temporary file that the next load deletes. It is not synced: after a power cut a torn file fails to decode and costs one full scan.
- The index on disk is current or absent, and absent while no usable copy exists. It is written once, when the store's lock is released, after any operation that changed a usable copy: a save, an owner added, a removal of one post or a batch, `clear`, a load or `refresh` whose result differs from the index, and a `find` or `retain` that found a copy broken. It is written even when the operation failed part way, from what the catalog then holds. A lookup, a miss, and a save that is stopped or only touches partials write nothing. A write that fails deletes the index, so the next load scans.
- Every operation changes a folder's manifest at most once, and only to add or remove an owner, so the manifest's size changes; a save or retain for an owner the copy already has leaves the manifest alone. A kill between that change and the index write therefore always shows as a stamp that no longer matches.
- `find` and `retain` put what they read into the catalog either way, so a copy they find good or broken is listed as the disk says.
- Page lengths are checked when a copy is used: `find` and `retain` read the manifest and every page, and a copy that fails leaves the catalog and the index. `refresh`, behind the Offline sheet and the storage summary in Settings, still scans every page. Nothing rescans in the background.
- The snapshot stays null until the first load, and ADR 0213's waits stay: a missing index still means a full scan, and the waits now cost milliseconds.
- The index is a disposable cache, so ADR 0038's fail-closed rule means rebuilding it. Change its version whenever what `readRecord` accepts changes, so a cached verdict never outlives the rule that made it.

## Consequences

Startup and the first Viewer tap no longer depend on page count, only on one folder listing and one metadata read per copy; on an emulator, 300 chapters of 20 pages load in about 50 ms instead of 400 to 570 ms, as the opt-in `OfflineCatalogLoadDeviceTest` measures. Each change re-encodes the whole index, about 0.4 KB per copy, so deleting many chapters at once goes through one batch removal, which holds the store's lock for the whole batch as removing an owner always did. A page damaged outside the app stays listed as available until that copy is opened or retained, or the Offline sheet or the storage summary refreshes it, where ADR 0022 checked it at every load. An older build ignores the file and counts it as offline bytes; what it changes in the folder changes a manifest's size or modified time or the listing, which the next load of this build reads again, unless it rewrites one manifest to the same size within one kernel clock tick of this build's last index write. The index lives in the offline folder, so it shares that folder's exclusion from backups and device transfer, and profiles never see it: copies belong to owners, not profiles.

## Applies to

- `core-data/src/main/kotlin/com/theoriacodex/data/repository/OfflineCatalogIndex.kt`: `OfflineCatalogIndex`, `IndexedCopy`, `ManifestStamp`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/OfflineMediaStore.kt`: `loadCatalog`, `restore`, `scanFolder`, `locked`, `find`, `retain`, `removeOwner`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/SeriesDownloads.kt`: `delete`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/OfflineMediaCatalog.kt`: `restore`, `indexed`, `takeChanged`

## Guarded by

- `core-data/src/test/kotlin/com/theoriacodex/data/repository/OfflineCatalogIndexTest.kt`: `a restarted store loads its catalog from the index without decoding a manifest (ADR 0314)`, `a missing, unreadable, unknown, outdated, duplicated or half-written index is rebuilt from the folders (ADR 0314)`, `an index entry naming a page outside its folder or the wrong number of lead pages is read from its manifest (ADR 0314)`, `an empty catalog leaves no index, whether its copies vanished, its index broke or it was cleared before loading (ADR 0314)`, `the disk wins over the index for an edited, deleted or unindexed copy, and the index repairs itself (ADR 0314)`, `a copy found broken when it is opened or retained leaves the index (ADR 0314)`, `a failed index write removes the index, so a change it missed is read again even when the manifest keeps its size and time (ADR 0314)`, `each change writes the index once, even the first after a restart or a batch, and a lookup, a miss or a stopped save writes nothing (ADR 0314)`, `adds, removals, kills, failed index writes and restarts in any order always load what a scan of the folder finds (ADR 0314)`
- Left to prose: changing the index version when `readRecord`'s own checks change is a rule for authors; the manifest version, post schema and folder are checked by the index itself.
