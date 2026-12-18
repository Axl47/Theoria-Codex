# 0108. Disposable media caches are cleared by their owners, cached bodies that cannot decode are evicted, and downloads stage before publishing

Status: Accepted

## Context

Images, videos, GIFs and Pixiv animations each have a cache with its own owner. Cached images are served without revalidation, and a body that is not an image would fail every later load.

## Decision

- `MediaCacheMaintenance` lets disposable owners clear their own stores; pinned offline media is deliberately separate and never cleared there. `clear` returns false when an active animation kept its archive so callers can offer another clear later.
- `UndecodableImageEviction` drops the disk entry a load read when that load fails with an exception that is neither an `IOException` nor an HTTP error (such as an HTML error page sent with 200), so the next load downloads the file again; a failure reported as an `IOException` keeps the entry, as a network failure does, except an `ImageDecoder.DecodeException` for malformed or incomplete data (ADR 0237) and an `UndecodableImageException`, both of which are undecodable. A truncated file that Android still draws in part, as it does a half-downloaded JPEG or PNG, is not a failed load and stays cached. `AnimatedWebPDecoder` throws `UndecodableImageException` when the WebP library parses no frame from the bytes. A source it cannot read, a file over its size limits and a parsed file that fails later (the library reports running out of memory as a wrong canvas size) stay plain `IOException`s, since downloading the same file again would not help. The library draws a frame whose pixels it cannot decode as empty and reports nothing, so such a file stays cached. A spool GIF that fails to decode is discarded from the spool through the same eviction (ADR 0237). What it removes is the write of the entry that was there when the fetch returned a file, known by its metadata file (identity, time and size; the data file is patched in place for GIF frame delays), so a late error leaves a body written since, and a response Coil could not cache removes nothing. A GIF served from the spool removes the entry present at that moment, since the spool does not record which write seeded its file; the worst case is one more download. The check holds a snapshot, which keeps any new writer out until the removal is done, and leaves an entry being rewritten alone. A load that failed before a fetch returned read no entry and removes nothing. A removal that fails with an `IOException` stays inside the eviction, for every image: the load reports its own failure once, instead of Coil reporting it again with the removal's exception, and the cached body stays.
- `copyCachedMediaBytes` copies Coil's raw disk entry keyed by the normalized URL that `MediaRequestFactory.imageRequest` loads, without decoding or networking, never writes Coil metadata, and returns false unless an entry of 1 to `maxBytes` exists.
- The Viewer's GIF spool (ADR 0233) writes each download to a part file of its own and publishes it under its final name only once every byte is committed, so prefetch can warm an entry without holding it in memory and no reader sees a partial file as complete. `clear` (`MediaSpool.clear`) deletes every idle entry and keeps one a reader or a transfer is using, which then completes whole. `warmRemoteViewerGif` reuses Coil's raw entry when a feed image already warmed it and bounds the download by `GIF_DOWNLOAD_TIMEOUT_MS`, leaving room for large files on slow links (the connection read timeout catches stalls).

## Consequences

A poisoned cache entry costs one failed load, not a permanently broken image. Offline copies survive any cache clear.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/media/MediaCacheMaintenance.kt`: `MediaCacheMaintenance`, `clear`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/UndecodableImageEviction.kt`: `UndecodableImageEviction`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/MediaRequestFactory.kt`: `copyCachedMediaBytes`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/ViewerGifBytes.kt`: `warmRemoteViewerGif`, `clearViewerGifCache`, `GIF_DOWNLOAD_TIMEOUT_MS`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/spool/MediaSpool.kt`: `MediaSpool.clear`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/spool/SpoolEntry.kt`: `SpoolEntry.finish`

## Guarded by

- `media-kit/src/test/kotlin/com/theoriacodex/app/media/UndecodableImageEvictionTest.kt`: `a cached body that fails to decode is dropped while network and HTTP failures keep the cache (ADR 0108)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/MediaRequestFactoryTest.kt`: `cached bytes are copied from the entry keyed by the normalized url, only within the size bounds (ADR 0108)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/spool/MediaSpoolTest.kt`: `a clear deletes every idle file, the current page's included, and keeps a file still arriving, which completes whole (ADR 0108)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/spool/MediaSpoolRetentionTest.kt`: `a clear that finds a key purging returns only after that purge ends (ADR 0108, 0236)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/PixivUgoiraArchiveCacheTest.kt`: `clearing the disposable cache while an archive downloads keeps it and reports false, so the owner can clear again later (ADR 0108, 0112)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/spool/MediaSpoolLookTest.kt`: `an open look pins its file against retention and a clear, and lets it go when it closes (ADR 0108, 0236)`
- Left to prose: that `MediaCacheMaintenance` never clears offline copies holds because it has no reference to them, and `MediaCacheMaintenance.clear` passing on the Pixiv client's answer has no host test (it reaches the context's video and image singletons); that `copyCachedMediaBytes` never writes Coil metadata, that `warmRemoteViewerGif` reuses Coil's entry, and the length of `GIF_DOWNLOAD_TIMEOUT_MS` are not guarded; not yet guarded, testable in media-kit once the timeout can be injected: that a viewer GIF download stops at that bound (the fill runs on the IO dispatcher, so only a two-minute real-time test could show it today).
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/UndecodableImageEvictionTest.kt`: `an ImageDecoder failure on malformed or incomplete data drops the cached body and discards the spool file, one reading the source keeps both, and any other failure keeps the spool file (ADR 0108, 0237)`, `a failed removal of the cached body stays inside the listener, so the load reports once and the spool file is still discarded (ADR 0108, 0237)`, `a truncated image the platform decoder refuses leaves the disk cache, so the next load downloads it again (ADR 0108)`, `an animated WebP its own decoder cannot read leaves the disk cache, and a whole one stays (ADR 0108)`, `a decode error removes only the cached body its own load read, however the entry changed since (ADR 0108)`, `a rewrite of the same size and a response the cache did not take are not the body a load read (ADR 0108)`, `a load that failed before any fetch returned, or whose lookup failed, removes nothing and fails only for its own reason (ADR 0108)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/spool/MediaSpoolDiscardTest.kt`: `a clear keeps a doomed file a reader holds and counts its bytes until the last close, which deletes it (ADR 0108, 0237)`, `a clear waits for a burial that is still deleting a file no reader holds (ADR 0108, 0237)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/spool/MediaSpoolRejectTest.kt`: `a clear that finds a drain waits for the discard a rejection starts when the drain hands its queued open over (ADR 0108, 0237)`
