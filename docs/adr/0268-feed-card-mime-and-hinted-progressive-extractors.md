# 0268. Feed cards pass known MIME types and progressive playback uses MIME-hinted extractors

Status: Accepted

## Context

Two issues remained in progressive video startup after [0267](0267-video-cache-index-uses-wal-normal-sync.md):

1. **Feed cards and look-ahead dropped the post's MIME type (issue #897).** `SearchVideoPreview`, `FeedPreviewPlayerPool.acquire`, and `feedCardVideoRequest` bound feed videos using only `location` and `headers`, omitting `mime` (even when `ImageRef` or the metered `VideoVariant` knew it). On progressive URLs without an extension (or with a misleading one), Media3 still played them by falling back to sniffing every built-in extractor, paying extra work; and an extensionless adaptive stream whose MIME identified HLS or DASH disagreed between the Viewer and feed/look-ahead. Separately, `KvsVideoSourceAdapter` labelled every KVS video URL `video/mp4`, which would force an `.m3u8` or `.mpd` URL onto progressive playback once feed cards began forwarding MIME.
2. **Every progressive load instantiated all ~22 Media3 extractors.** Media3 1.11.1's `DefaultExtractorsFactory.createExtractors(uri, responseHeaders)` is `synchronized`, ignores `MediaItem.localConfiguration.mimeType`, never sees HTTP `Content-Type` on `SimpleCache` hits (`CacheDataSource.getResponseHeaders()` returns an empty map when reading from disk), instantiates every built-in extractor on every progressive load (its FLAC/MIDI extension checks are cached statically per process, while the ~22 extractor objects and factory lock still run per load), and sniffs `FragmentedMp4Extractor` ahead of `Mp4Extractor` for regular progressive MP4s. In Perfetto after [0267](0267-video-cache-index-uses-wal-normal-sync.md), the two entering cards' `ExoPlayer:Loader` threads still spent 40.1 ms total CPU (`18.7 ms` and `21.4 ms`) before handing tracks to the decoder.

## Decision

- **Shared feed-preview request with normalized MIME parity.** Extract `ImageRef.feedPreviewMedia(metered)` and `ImageRef.playbackLocation()` in `VideoQualityPolicy.kt` so `feedPreviewLocation` and `VideoPlaybackRequest.kt` share one rendition-selection and blank-`localPath` rule. Add `ImageRef.feedPreviewPlayback(source, metered): VideoPlaybackRequest?` alongside `ImageRef.viewerPlayback`, preserving the chosen rendition's normalized `mime` (via `streamMimeType`) and source headers before the request becomes an identity. Both `SearchCardMedia`/`SearchVideoPreview` and `FeedVideoLookaheadEffect.feedCardVideoRequest` call `feedPreviewPlayback`, and `FeedPreviewPlayerPool.acquire` accepts `mime: String? = null` (normalized via `streamMimeType`) so feed cards, look-ahead, and the pool produce the exact same `VideoPlaybackRequest`, cache-eligibility check (`usesSharedCache`), and cache key (`videoCacheKey`) for a given `(media, source, metered)` input. (`SearchCardMedia`/`SearchVideoPreview` still caches its initial metered check per `(media, sourceKey)` while look-ahead observes network changes—pre-existing behavior—so a mid-session network switch can leave an already-composed card on the prior rendition until its media updates.) Key `SearchCardMedia`'s `videoPlaybackFailed` state to the effective `VideoPlaybackRequest` so a refresh supplying a corrected MIME at the same URL recovers.
- **Preserve adaptive MIME in KVS, cached snapshots, and `PostMediaPolicy`.** Teach `MediaMime.inferMimeFromUrl` to recognize `.m3u8` (`application/x-mpegURL`), `.mpd` (`application/dash+xml`), percent-encoded last path segments, and trailing slashes, use `inferMimeFromUrl(url) ?: "video/mp4"` in `KvsVideoSourceAdapter` and `Rule34KvsParser`, and classify adaptive manifest MIMEs and extensions as `PostMediaKind.VIDEO` in `PostMediaPolicy` so KVS `.m3u8`/`.mpd` URLs keep HLS/DASH routing instead of being forced onto progressive playback and the shared cache. In `feedPreviewMime` (called by `ImageRef.feedPreviewPlayback`), preserve explicit HLS/DASH MIME types and check Media3's URI-only inference (`streamType(uri, null)`) before forwarding a progressive MIME hint so any adaptive manifest URL (including `.m3u8`, `.mpd`, percent-encoded segments, and `.ism/Manifest(format=...)` in older `FirstPageStore` or saved-post snapshots) keeps HLS/DASH routing and stays off the shared cache. Explicit MIME overrides in `StreamMediaSourceFactory`/`streamType` remain unchanged.
- **Lazy MIME-hinted progressive extractor.** Replace `ProgressiveMediaSource.Factory(dataSourceFactory)` in `StreamMediaSourceFactory` with a `ProgressiveMediaExtractor.Factory` creating `HintedProgressiveMediaExtractor(mediaItem.localConfiguration?.mimeType)`.
  - It resolves the container hint in priority order: `MediaItem` `mimeType` (mapping `video/quicktime` and `video/x-m4v` to `FileTypes.MP4` in addition to `FileTypes.inferFileTypeFromMimeType`), then HTTP `responseHeaders`, then `uri`.
  - For `FileTypes.MP4` it allocates and sniffs `Mp4Extractor` first (matching the common non-fragmented progressive case), then `FragmentedMp4Extractor`, using `DefaultExtractorsFactory`'s default subtitle parser and GOP sample-dependency flags. For `FileTypes.MATROSKA` (WebM/MKV) it allocates and sniffs `MatroskaExtractor`.
  - All candidate sniffs share one `DefaultExtractorInput` so buffered peek bytes are never lost if sniffing falls through. Only when no hinted extractor matches (such as a mislabelled MIME or an unrecognized error page) does it lazily instantiate `DefaultExtractorsFactory` and continue sniffing the remaining untried extractors from byte 0, preserving [0265](0265-rejected-video-responses-say-what-they-were.md) error reporting without duplicate extractor names.
- Everything lives in shared `app-logic`, `core-sources`, `media-kit`, and `feed-kit` code with no source-specific opt-outs, so every video source (Custom Sites included) benefits equally.

## Consequences

On the owner's Samsung S24+ (Android 17, 64 Mbps loopback, 150 ms connect, 100 ms TTFB, alternating against `origin/main` at `701550792`):
- `feedPrefetchedEnter` (n=5 alternating):
  - Placement to first frame (`feed_prefetched_enter_ttff_ms`): **121 ms** `[112..142]` -> **108 ms** `[99..139]` (-13 ms).
  - Scroll start to first frame (`feed_prefetched_enter_scroll_ttff_ms`): **160 ms** `[155..167]` -> **141 ms** `[129..192]` (-19 ms, 4 of 5 runs below base minimum).
  - Active callback to first frame (`feed_prefetched_enter_active_ttff_ms`): **56 ms** `[43..84]` -> **50 ms** `[43..66]` (-6 ms); app-recorded `firstFrame=` (`feed_prefetched_enter_recorded_ttff_ms`): **61 ms** `[48..90]` -> **56 ms** `[49..77]` (-5 ms); `2/2` `PREFETCH` starts and `2/2` reused players on all runs.
  - Perfetto (`step4-mime-feedPrefetchedEnter.pftrace` vs `step3-wal-feedPrefetchedEnter.pftrace`) confirmed `ExoPlayer:Loader` CPU across the two entering cards dropped from **40.1 ms** (`18.7 ms` + `21.4 ms`) to **30.8 ms** (`14.9 ms` + `15.9 ms`).
- `feedStandingStart` (n=5 alternating):
  - Last card first frame (`feed_standing_last_frame_ms`): **622 ms** `[564..886]` -> **581 ms** `[554..608]` (-41 ms; runs 2-5: 613.5 -> 574.5 ms).
  - Median first frame (`feed_standing_ttff_ms`): **561 ms** -> **547 ms** (-14 ms); app-recorded `firstFrame=`: **481 ms** -> **460 ms** (-21 ms); `request_ms`: **277 ms** -> **244 ms** (-33 ms); `lease_ms`: **142 ms** -> **126 ms** (-16 ms); `0` rebuffers.
- `mp4Faststart` (n=3 alternating):
  - `mp4_faststart_ttff_ms`: **496 ms** `[468..573]` -> **455 ms** `[451..491]` (-41 ms); `mp4_faststart_first_motion_ms`: **741 ms** `[719..800]` -> **679 ms** `[671..707]` (-62 ms, zero overlap); `peak_rss_mb`: 490.25 -> 490.43 MB.
- `feedToViewer` (n=3 alternating): `feed_preview_ttff_ms` **569 -> 550 ms**, `viewer_ttff_from_feed_ms` **238 -> 221 ms**, `viewer_time_to_playing_from_feed_ms` 361 -> 364 ms, `feed_bytes_after_viewer_open_mb` 0 -> 0.
- `feedScroll` (n=5 alternating): `feed_scroll_visible_ttff_ms` **544 -> 532 ms**, `feed_scroll_ttff_ms` 502 `[404..533]` -> 515 `[474..544]`, `feed_scroll_back_playing_ms` 482 -> 488 ms, `feed_scroll_entered_active_ttff_ms` 159 -> 163 ms (all within spread; both variants had occasional 1/2-prefetch runs), `0` rebuffers.
- Note: bench fixtures use `.mp4` URLs, so the measured speedup reflects skipping unused extractor allocations and sniffing `Mp4Extractor` before `FragmentedMp4Extractor`; extensionless cached URLs (issue #897) additionally avoid sniffing unrelated containers first.

## Applies to

- `app-logic/src/main/kotlin/com/theoriacodex/app/media/PostMediaPolicy.kt`: `mediaKind`
- `app-logic/src/main/kotlin/com/theoriacodex/app/media/VideoQualityPolicy.kt`: `feedPreviewMedia`, `playbackLocation`, `feedPreviewLocation`
- `core-sources/src/main/kotlin/com/theoriacodex/sources/media/MediaMime.kt`: `inferMimeFromUrl`
- `core-sources/src/main/kotlin/com/theoriacodex/sources/rule34/KvsVideoSourceAdapter.kt`: `KvsVideoSourceAdapter`
- `core-sources/src/main/kotlin/com/theoriacodex/sources/rule34/Rule34KvsParser.kt`: `videoVariants`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/VideoPlaybackRequest.kt`: `feedPreviewPlayback`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/FeedPreviewPlayerPool.kt`: `FeedPreviewPlayerPool.acquire`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/VideoMediaSources.kt`: `StreamMediaSourceFactory`, `HintedProgressiveMediaExtractor`, `hintedProgressiveFileType`, `feedPreviewMime`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/search/SearchResultCard.kt`: `SearchCardMedia`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/search/FeedMediaComponents.kt`: `SearchVideoPreview`, `rememberFeedVideoLeaseWanted`, `rememberFeedPreviewPlayerState`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/search/FeedVideoLookaheadEffect.kt`: `feedCardVideoRequest`

## Guarded by

- `core-sources/src/test/kotlin/com/theoriacodex/sources/rule34/Rule34VideoSourceAdapterTest.kt`: `resolve and search preserve adaptive manifest MIME on HLS and DASH URLs (ADR 0268)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/VideoPlaybackRequestTest.kt`: `feed preview playback normalizes rendition mime, matches metered selection and skips blank local paths (ADR 0268)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/FeedVideoLookaheadWindowTest.kt`: `look-ahead builds the same normalized request as feed cards including adaptive MIME (ADR 0268)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/SearchCardResolutionTest.kt`: `a failed video card retries when a refresh fixes its MIME at the same address (ADR 0268)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/HintedProgressiveMediaExtractorTest.kt`: `known MP4 and QuickTime MIME selects Mp4Extractor without creating fallback extractors (ADR 0268)`, `fragmented MP4 with MP4 hint selects FragmentedMp4Extractor without fallback and reads tracks (ADR 0268)`, `known WebM MIME selects MatroskaExtractor without creating fallback extractors (ADR 0268)`, `mislabelled MIME falls back to DefaultExtractorsFactory from byte zero and reads samples (ADR 0268)`, `unrecognized HTML body with MP4 hint still fails cleanly without duplicate extractor names (ADR 0268)`, `feed preview player pool normalizes MIME onto MediaItem with cache key and prepares progressive video (ADR 0268)`, `adaptive feed MIME skips shared cache and routes through HlsMediaSource (ADR 0268)`, `cached posts with legacy video mp4 label on HLS and DASH URLs route adaptively and skip shared cache (ADR 0268)`, `hinted file type prefers MIME then response headers then URI (ADR 0268)`
- Left to prose: real-device loader CPU reduction and progressive startup medians are measured on the owner's phone via `feedPrefetchedEnter`, `feedStandingStart`, `mp4Faststart`, and Perfetto traces.
