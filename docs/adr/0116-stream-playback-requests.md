# 0116. A playback request fixes the stream type, headers, tracks and subtitle loading from what the media offers

Status: Accepted

## Context

Series episodes come from extensions with HLS and DASH manifests, separate audio and subtitle files at addresses that name no format, and expiring links with their own headers. A host may also answer only the extension's own HTTP client, which holds the site's cookies, passes its bot check and has interceptors that sign requests.

## Decision

- `streamType` decides by the request's mime when present, else by the path extension (`.m3u8`, `.mpd`; query ignored). `streamMimeType` normalizes HLS spellings (`application/vnd.apple.mpegurl`, `audio/mpegurl`) to the `application/x-mpegURL` Media3 recognises. Formats the app does not play as such (SmoothStreaming, RTSP) are progressive files, so they fail as an ordinary player error instead of a missing media source. Separate audio takes its own extension's type, else the main stream's, since an extension's HLS episode often names its audio playlist with no extension (`separateAudioType`).
- `StreamMediaSourceFactory` merges children in the order video, audio, subtitles; Media3 prefixes each track group id with its child's index, which is how `separateAudioIndex` and `playbackTracks` label separate audio. Every child reads through the request's data source factory so it carries the stream's headers.
- Subtitles are side-loaded and loaded only once selected; a failed one ends its track, not the video. Media3's own side loading (`MediaItem.subtitleConfigurations`) downloads every subtitle file before playback starts and one dead link fails the player. `SideLoadedSubtitleRenderersFactory` supplies a text renderer that decodes whole files as they arrive (Media3's fails playback on undecoded side-loaded files). `SniffingSubtitleDecoder` decodes in the format the first bytes show (WebVTT header, SSA/ASS, TTML, SRT cue; UTF-8 or UTF-16 by byte order mark), else the format's own name, since extension streams serve subtitles at addresses with no or the wrong extension; the extension is only a fallback. A file it cannot place or parse shows no subtitles and playback goes on. The decoder runs on the renderer's decoder thread once the file arrives, and again after a seek. The detection lives in core-domain's `SubtitleTypes`, so episode downloads keep a subtitle by the same rule (ADR 0255).
- `Player.clearTrackChoices` undoes subtitle and audio choices so the player's next video starts on Media3's own choice. `selectSubtitle` and `selectAudio` ignore ids the video does not offer.
- `viewerPlayback` is the one place the Viewer's player and prefetcher get a stream from, so both name the same location, headers and cache identity. A series episode's `streams` play the stream labelled `streamLabel`, else the first (its source's preferred one), outside the shared cache, with exactly that stream's headers: the extension host already gave a stream without headers of its own its source's, and `requestHeaders` here has none for an extension source ([0293](0293-source-id-is-builtin-custom-site-or-extension.md)). A label that vanishes after links are refetched falls back to the first (`viewerStream`).
- Episodes stay out of the shared video cache because it is one small budget (`VIDEO_PLAYBACK_CACHE_MAX_BYTES`) sized for short clips: one episode would evict the videos fetched ahead for the Feed. A cached episode would also save little, as its link expires. Reconsider only if scrub previews are wanted for episodes.
- An extension's episode is fetched by that extension's own client. `AniyomiStreams` gives every stream a private header naming its source (`STREAM_SOURCE`), set over anything the extension wrote under that name so it cannot name another source. A header, not an address tag like a picture's ([0059](0059-extension-image-tags.md)), because a playlist names its own segments and keys, and every request a stream causes carries the stream's headers: playlists, segments, keys, separate audio, subtitles, the connection warm-up, clips and downloads. The player knows nothing about it.
- `ExtensionImages`, which sits before everything that reaches the network on the app's media clients, always takes the header off, then gives the request, with its method and other headers such as `Range`, to `SourceImages.stream`. Redirects are followed inside the extension's client, after the header is gone. When the source is not on, or has no client of its own, the app's client sends the request, still without the header.
- The request runs on a copy of the extension's client without its whole-call time limit. That limit counts the body, and a single-file episode is one call read for as long as the episode plays. The copy keeps the client's cookies, interceptors, connections and read timeout, so a silent server still fails.

## Consequences

One request describes exactly one playable stream. Adding a stream format means extending `streamType` and the source factory together. Anything that sends a stream's headers must use one of the app's media clients, or the private header leaves the app.

An episode's connection, timeouts, redirects and protocol are the extension client's. Media timing cannot see that connection, so it names no protocol for an episode and counts its start as a warm connection. A site's request limit that an extension sets for its whole client also counts the episode's requests.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/VideoMediaSources.kt`: `streamMimeType`, `streamType`, `StreamMediaSourceFactory`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/SideLoadedSubtitles.kt`: `SideLoadedSubtitleRenderersFactory`, `SniffingSubtitleDecoder`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/model/SubtitleTypes.kt`: `subtitleMimeType`, `sniffedSubtitleMimeType`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/PlaybackTracks.kt`: `playbackTracks`, `clearTrackChoices`, `separateAudioIndex`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/VideoPlaybackRequest.kt`: `viewerPlayback`, `viewerStream`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/VideoPlaybackInfrastructure.kt`: `VIDEO_PLAYBACK_CACHE_MAX_BYTES`
- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/AniyomiStreams.kt`: `streamHeaders`
- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/ExtensionImages.kt`: `STREAM_SOURCE`, `intercept`, `streamed`, `SourceImages.stream`
- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/AniyomiSeriesSource.kt`: `AniyomiMedia`

## Guarded by

- `extension-host/src/test/kotlin/com/theoriacodex/extensionhost/ExtensionStreamsTest.kt`: `an episode is fetched by its extension's own client, and the header naming the source never leaves the app (ADR 0116)`, `an episode whose extension is not on is asked for by the app's client, still without the header naming the source (ADR 0116)`, `an extension cannot name another source in its own stream headers (ADR 0116)`, `an episode's byte range reaches the server unchanged through its extension's client (ADR 0116)`, `an episode that takes longer than its extension's call limit is not cut off (ADR 0116)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/VideoStreamPlaybackTest.kt`: `an HLS episode sends its headers with every request it causes, across a redirect and relative addresses (ADR 0116)`, `an episode outside the cache never writes to it, while a post still does (ADR 0116)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/VideoPlaybackRequestTest.kt`: `an episode plays the stream with the remembered label, else its source's first, outside the cache (ADR 0116)`, `a stream sends exactly its own headers, and none of its source's when it has none (ADR 0116)`
- Left to prose: stream types, separate audio, side-loaded subtitles and track choices have tests in `:media-kit` (`VideoStreamPlaybackTest` and the subtitle tests) that do not carry this record's tag yet; that a real host accepts the extension's client for an episode, and that playback runs past the old call limit and resumes after a seek, shows only on a device.
