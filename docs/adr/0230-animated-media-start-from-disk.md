# 0230. Animated media start from disk: Ugoira plays before full validation, its downloads queue by priority, and GIFs and animated WebP decode from their files

Status: Accepted

## Context

Three start paths did work before the first frame that did not need to happen there, or held whole files on the Java heap:

- A Pixiv ugoira download was `fsync`ed and then inflated entry by entry to measure it before frame 1 could decode. Feed cards, the Viewer, prefetch and export shared three download slots first come, first served, so a prefetch could hold the slot the open Viewer page needed. The 30-second load deadline also covered decoding, so a slow decode failed and dropped frames that were already on screen.
- Coil's `ImageDecoderDecoder` rewrites GIF frame delays through `FrameDelayRewritingSource`, a streaming wrapper that loses the file path, so the platform decoder got the whole GIF as a byte array that stays on the heap for as long as the drawable lives. `AnimatedWebPDecoder` copied each animated WebP into a byte array the same way.

## Decision

- A fresh ugoira archive is checked from its central directory only (`checkUgoiraArchiveStructure`): safe, unique names that match the metadata, and declared sizes within `UGOIRA_MAX_FRAME_EXPANDED_BYTES` per frame and `UGOIRA_MAX_TOTAL_EXPANDED_BYTES` in total, read one entry at a time so a hostile directory is rejected at its first bad entry. Decoding then enforces the same limits on the bytes actually inflated (`readUgoiraFrame` per frame, `decodeUgoiraFrames` in total), so an archive that lies about its sizes stops at the limit instead of exhausting memory. The full inflate (`validateUgoiraArchive`) runs only for a cached archive that lost its sidecar after a failed decode, and for an offline copy before `copyArchiveForOffline` reports success, since offline playback never downloads a replacement. Archives are not `fsync`ed: a file torn by power loss fails the structure check or its decode, and a failed decode leads to that full validation and a new download.
- The load deadline (`withFirstFrameDeadline`) runs until the first frame is published, including any wait for a download slot. The first frame and the deadline settle which came first atomically, so a load that timed out never publishes a frame and a published frame is never failed by the deadline. Decoding after that reads a local file and cannot stall on the network, so it is never cut short.
- `UgoiraArchiveSlots` grants the three download slots by `UgoiraArchivePriority`: the open Viewer page and export (the user is waiting on both) before feed cards on screen, before prefetch (Viewer warm-up and offline copies); equal priorities go first come, first served. A shared download takes the highest priority among everyone waiting for it, so a Viewer joining a queued prefetch lifts it. A waiter that newer requests have overtaken `UGOIRA_SLOT_MAX_BYPASSES` times goes next, so neither a visible card nor a prefetch is starved however many Viewer requests arrive. Viewer priority follows the size bucket, so the Viewer's preloaded neighbour shares it with the open page. The download timeout starts once a slot is granted, so time in the queue counts only against the load deadline above.
- `FileBackedGifDecoder` runs before Coil's decoder for every GIF, whatever its source. When the GIF is a file inside Coil's disk cache directory, it rewrites each graphic control delay under `GIF_MIN_DELAY_CS` to `GIF_REPLACEMENT_DELAY_CS` in that file (`patchTinyGifFrameDelays`), the same rule Coil's rewriting and browsers apply, and lets Coil decode with `enforceMinimumFrameDelay = false`, which hands `ImageDecoder` the file. The patcher walks GIF blocks without decoding image data, so a byte sequence that only looks like a delay inside a comment or pixel data is never touched. The walk and the writes share one open file, so a cache entry replaced meanwhile cannot receive offsets from the old one; only delay bytes change, so the file stays a valid GIF at every moment for readers holding it open, its size and Coil's size accounting stay the same, and a second pass finds nothing to change. `PreparedGifFiles` remembers checked files by path, size and modification time, so a file is walked once per process. A GIF that needs its delays changed but is not in the cache (a saved or offline file, which is user data) keeps Coil's in-memory rewriting.
- `AnimatedWebPDecoder` maps the file read-only (`mapAnimatedWebPFile`) and hands the mapping to `WebPDrawable`. A source without a file is first copied to a temporary file that stops at `MAX_ANIMATED_WEBP_BYTES` and is deleted once mapped (`mapSpooledAnimatedWebP`). The mapping keeps the pages readable after Coil closes or deletes the file.
- The Vertical Reader needs no change: it opens only galleries whose pages are all still images (`verticalReadingAvailable`), so it never prefetches a GIF.

## Consequences

The first ugoira frame waits only for the download and one entry, and a playing animation is never failed by the deadline. A playing GIF or animated WebP holds its file through a descriptor or mapping instead of tens of megabytes of heap, which matters most when many cards autoplay at once. Anything that copies Coil's raw GIF entry (an offline save, the paged Viewer's store) gets the rewritten delays, which play the way browsers and the feed show them. The block walk duplicates the one in the standalone streaming GIF decoder; they should share one walker once both are in use. Feed GIFs stay on the platform's `AnimatedImageDrawable` rather than a software decoder to keep memory low while many cards play.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/PixivUgoiraClient.kt`: `PixivUgoiraClient.withFirstFrameDeadline`, `PixivUgoiraClient.archiveFor`, `PixivUgoiraClient.loadArchiveOrThrow`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/PixivUgoiraArchive.kt`: `checkUgoiraArchiveStructure`, `validateUgoiraArchive`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/PixivUgoiraFrames.kt`: `decodeUgoiraFrames`, `readUgoiraFrame`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/PixivUgoiraTransport.kt`: `PixivUgoiraTransport`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/UgoiraArchiveSlots.kt`: `UgoiraArchiveSlots`, `UgoiraArchivePriority`, `archivePriority`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/GifFrameDelays.kt`: `findTinyGifFrameDelays`, `patchTinyGifFrameDelays`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/FileBackedGifDecoder.kt`: `FileBackedGifDecoder`, `PreparedGifFiles`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/AnimatedWebPDecoder.kt`: `AnimatedWebPDecoder`, `mapAnimatedWebPFile`, `mapSpooledAnimatedWebP`, `animatedWebPByteBufferLoader`
- `app/src/main/java/com/theoriacodex/app/TheoriaApplication.kt`: `TheoriaApplication.newImageLoader`

## Guarded by

- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/PixivUgoiraClientTest.kt`: `a fresh archive shows its first frame before its later entries are inflated (ADR 0230)`, `a waiting viewer download goes before waiting cards and prefetches, and lifts a prefetch it joins (ADR 0230)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/UgoiraArchiveSlotsTest.kt`: `a waiting card is overtaken by at most three newer viewer requests (ADR 0230)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/PixivUgoiraArchiveCacheTest.kt`: `an offline copy of an archive with a damaged frame fails and leaves no copy (ADR 0230)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/PixivUgoiraArchiveTest.kt`: `the structure check rejects oversized frames and archives from the central directory, before inflating anything (ADR 0230)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/GifFrameDelaysTest.kt`: `patching rewrites only delays under 20 ms to 100 ms and leaves every other byte alone (ADR 0230)`, `patching twice changes nothing the second time (ADR 0230)`, `a file that may not be written reports it needs patching and stays untouched (ADR 0230)`, `a truncated GIF patches the frames it reaches and a non-GIF is refused (ADR 0230)`, `only GIFs inside the patchable directory are rewritten for file playback (ADR 0230)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/AnimatedWebPDecoderTest.kt`: `decoder input is mapped from its file off the heap, up to the limit and not one byte more (ADR 0230)`, `a streamed source is spooled up to the limit and its temporary file never outlives the mapping (ADR 0230)`
- `app/src/test/java/com/theoriacodex/app/media/AnimatedWebPDecodeIntegrationTest.kt`: `a large animation decodes from its file without copying the file onto the heap (ADR 0230)`
- `app/src/androidTest/java/com/theoriacodex/app/media/AnimatedFileDecodeDeviceTest.kt`: `cachedGifWithTinyDelaysPlaysAtOneHundredMillisecondsFromItsFile_adr_0230`, `animatedWebPDecodesItsFramesFromAMappedFile_adr_0230`, `fixtureUgoiraPlaysAtItsOwnFrameDelays_adr_0230`
- Left to prose: that the platform `ImageDecoder` reads a patched GIF from its file and that playback speed matches Coil's old rewriting can only be shown on a device, so the device test above runs after merge; that a power-torn archive is recovered relies on the guarded decode-failure path, as no test can tear a write.
