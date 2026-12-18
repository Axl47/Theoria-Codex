# 0022. Offline copies commit through a manifest and survive undecodable data without losing owners

Status: Accepted

## Context

Offline copies are shared by several owners (a Codex, saved posts, a series) and live outside disposable caches. Downloads can be stopped, deletes can be interrupted, and a manifest from another build may not decode.

## Decision

- The manifest is the commit point. Deleting removes it first, so whatever a stopped delete leaves is never a copy; a folder with media but no manifest is deleted at reconcile.
- Downloads are staged separately, so failure or cancellation never replaces a completed copy. Every page and companion the copy keeps, whoever wrote it (a download, a copy from a local file or a media cache, an Ugoira archive), and then the staging folder are synced before the folder is promoted to a generation, so a power cut cannot leave a synced manifest naming bytes that never reached the disk. `acquire` returns the media type found and the saved file and ref take it. First-page still images double as card previews; video and ZIP keep their image preview.
- Only manifest version 3 is usable. The folder name is derived from the post id digest, each page must normalize inside the copy folder (a lexical check, since the store is app-private), and manifest lengths must match file lengths; one length read per page confirms existence and completeness. Since ADR 0314 that read happens when a copy is used or the catalog is rescanned; a load trusts the catalog index while each manifest's stamp matches.
- Owners sit at the root of every manifest version and are salvaged from an undecodable manifest, counting only JSON strings (a lenient number would become an owner that blocks deletion). A folder without a usable copy keeps its salvaged owners so removing the last one deletes it, and removing an owner only deletes after ownership is confirmed on disk. An unreadable manifest is kept, not deleted.
- `admit` captures the owner's revision before queueing or resolving. `removeOwner(owner)` and `clear` invalidate waiting work; `removeOwner(owner, id)` leaves the owner's other admitted work valid, so the caller stops that post's save before removing it. The source post is stored beside the offline post so offline paths never replace canonical media.
- Offline image refs are tracked by identity with weak keys; the stored source refs never hold the offline keys, so a mapping lasts only as long as its Viewer refs. While a Viewer holds offline refs, their mapping to the source media can outlive the deleted files. The catalog's lead pages are detached copies for the same reason, and the catalog keeps no decoded posts.
- The pending job queue is device-only intent; an unreadable queue fails so its owner can offer a retry, never silently emptied.

## Consequences

Anything that moves or renames copy files must keep the manifest last. Raising the manifest version drops older copies.

## Applies to

- `core-data/src/main/kotlin/com/theoriacodex/data/repository/OfflineMediaStore.kt`: `OfflineMediaStore`, `admit`, `save`, `stage`, `keepCompanions`, `deleteCopy`, `readRecord`, `mediaMatchesManifest`, `salvageOwners`, `OfflineRefKey`, `OfflineManifest`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/OfflineMediaCatalog.kt`: `OfflineMediaCatalog`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/OfflinePendingJobStore.kt`: `OfflinePendingJobStore.load`

## Guarded by

- `core-data/src/test/kotlin/com/theoriacodex/data/repository/OfflineMediaStoreTest.kt`: `every page and companion of a copy is on disk before the copy is promoted (ADR 0022)`, `a numeric owner never keeps a folder alive (ADR 0022)`, `a delete stopped partway leaves no copy that opens after a restart (ADR 0022)`, `a folder without a manifest is removed on load, and one with an unreadable manifest is kept (ADR 0022)`, `failed replacement and cancelled gallery leave completed bytes intact (ADR 0022)`, `a version 2 manifest is not a usable copy and a later save keeps its owners (ADR 0022)`, `a manifest whose id does not hash to its folder is rejected (ADR 0022)`, `a page outside its copy's folder is not a usable copy (ADR 0022)`, `missing truncated and incomplete media never appears available (ADR 0022)`, `a version 3 manifest whose post cannot be decoded keeps its valid owners (ADR 0022)`, `removing the last owner of an undecodable copy deletes it, even after a restart (ADR 0022)`, `clear or owner removal invalidates an already running acquisition (ADR 0022)`, `removing one post from an owner keeps its other posts, another owner's copy and its admitted work (ADR 0022)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/SeriesDownloadsTest.kt`: `a page whose address names no type is saved under the type its fetch found (ADR 0022)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/OfflinePendingJobStoreTest.kt`: `saved requests reload and an unreadable queue fails instead of dropping work (ADR 0022)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/OfflineMediaStorePartialsTest.kt`: `a resumed episode's new file and its folder are on disk before the copy is promoted (ADR 0022, 0298)`
- Left to prose: weak-key lifetime of offline refs needs garbage-collector control a host test does not have, and that the catalog keeps detached lead pages and no decoded posts is a memory rule with nothing observable to assert.
