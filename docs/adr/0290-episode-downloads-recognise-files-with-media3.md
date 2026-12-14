# 0290. Episode downloads keep what Media3 reads

Status: Accepted

## Context

Two judges decided what an episode download kept: hand-written checks on a file's first bytes in core-data (container signatures, a document test on every segment, a playlist header test, a subtitle detector) and Media3, which plays the copy. They disagreed both ways (#860). A valid MP4 whose padding box used the 64-bit size form was refused (S17). An error page that opened with a comment and held a `tt` element was kept as a subtitle that showed nothing (S19), and `[503]` at an `.srt` address as an empty one (S20). Audio renditions were read by regular expressions over the raw playlist, so a group set through a variable, or a commented-out `EXT-X-MEDIA` line, picked the wrong audio or none (S16). A child playlist could not resolve `EXT-X-DEFINE:IMPORT`, a key given inline as a `data:` address was refused, and one variant that failed lost the whole stream even when another would have saved (#861 a, d, e). Patching each sniffer would keep two judges, and core-data is plain Kotlin with no Media3 dependency, so the judgement sits behind `SeriesTransport`.

## Decision

- A direct file is kept only when Media3's progressive extractors read it. The first of `DefaultExtractorsFactory`'s extractors whose sniff accepts the file is read, following its seeks (an MP4 indexed at its end), until every track it announces has a format, the file ends, or 4 MiB have been read. A file no extractor accepts, one that throws, or one that ends before announcing its tracks is refused. The saved type is the container type of the video track's format, and the track rule (video always, audio too when the stream offers its audio separately) reads the announced track types.
- An HLS segment is judged by `DefaultHlsExtractorFactory`, the factory that plays it, not by the progressive one: when nothing sniffs it falls back to a transport stream, so a final segment of fewer than five packets, which no sniff accepts, still reads. A fragmented MP4 segment is read after its init segment's bytes through the same extractor and must yield a sample. Each init segment, capped at 1 MiB, is held in memory once per attempt and fetched by whichever task first needs it, so a segment never reads an init file the store is renaming and no task waits on another's slot. The first video segment and the first segment of a separate audio rendition also carry the track rule. A refused segment rejects its variant.
- A variant follows the Download quality as before, and when refused gives way to the next candidate under the same rule; the stream is skipped only when none passes. A variant whose `CODECS` names a video codec the device lists no decoder for is never fetched, using Media3's soft match, so a Dolby Vision profile with an AVC or HEVC base counts as decodable. A missing, audio-only or unknown codec counts as decodable.
- "Is this a playlist" is `HlsPlaylistParser` parsing it. Audio renditions come from its parsed multivariant playlist: those with an address from its renditions, and one muxed into the video from its muxed audio format, which Media3 keeps for a single address-less rendition per playlist. A media playlist is parsed with its multivariant playlist as parent, so imported variables resolve.
- A subtitle is kept as the first candidate type, its sniffed type and then each address's, for which Media3's subtitle parser produces at least one cue without throwing.
- A key given as a `data:` address is decoded by Media3's `DataSchemeDataSource` under the key size cap and never requested; a malformed one is an unsupported address.
- One text check stays: the `EXT-X-KEY` scan that marks a playlist protected. Media3 drops key methods it cannot play from its model, so the model cannot say a playlist is protected. The scan can only refuse a stream, so a commented-out key line or a variable in a key attribute fails closed.
- A partial answer must be consistent in itself: its first byte at or before its last, and its last byte inside the total it declares (S21). Media3 does not check this, so the transport does.
- Free space is checked inside each try of asking the source for an entry, so space lost during a retry pause fails the entry without asking again (S18).

## Consequences

The player and the downloader agree on what a file is: a copy that saves plays, and a file the player reads is not refused for its first bytes. A file Media3 cannot read is refused even where the platform extractor could open it. Recognition reads up to 4 MiB of each saved file from disk after it is written. A refused variant costs the requests made for it before the next one is tried. Every `SeriesTransport` answers `recognise`, `segment`, `subtitle` and `decodable`, the app's fixture stack included; core-data's tests decide against a fake, while media-kit's Robolectric tests exercise Media3 itself. Revisit if Media3 ships a file-probing API in an artefact this app depends on.

## Applies to

- `core-data/src/main/kotlin/com/theoriacodex/data/repository/SeriesTransport.kt`: `SeriesTransport`, `MediaFile`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/EpisodeDownloads.kt`: `EpisodeDownloads`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/EpisodePlaylists.kt`: `variantsToTry`, `HlsLayout`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/SeriesDownloads.kt`: `fetchChapter`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/Media3FileProbe.kt`: `Media3FileProbe`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/SeriesHttpTransport.kt`: `SeriesHttpTransport`, `muxedRendition`, `supportedKey`

## Guarded by

- `media-kit/src/test/kotlin/com/theoriacodex/app/media/Media3FileProbeTest.kt`: `an MP4 with a 64-bit padding box is recognised with its tracks, and one indexed at its end is read by seeking there (ADR 0290)`, `a web page, JSON, a comment-led page with a tt element, a playlist or a cut-off file is not a media file (ADR 0290)`, `a fragmented segment is recognised through its init segment, and an error page in its place is not (ADR 0290)`, `a transport-stream segment is read as the player's HLS extractors read it, however short and whatever bytes lead it (ADR 0290)`, `a JSON array at a subtitle address and a comment-led error page are dropped, and real WebVTT, SubRip, ASS and TTML are kept (ADR 0290)`, `a video codec the device lists no decoder for is not decodable, while audio, unknown and missing codecs are (ADR 0290)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/SeriesHttpTransportTest.kt`: `audio renditions come from the parsed playlist, so a variable group and a commented-out line read correctly (ADR 0290)`, `a child playlist resolves variables imported from its parent (ADR 0290)`, `an inline data key is read without a request, within the same size cap (ADR 0290)`, `a partial answer that ends at or past the total it declares is refused (ADR 0290)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/EpisodeVariantsTest.kt`: `the next variant is tried when the chosen one fails recognition, and the stream is skipped only when none passes (ADR 0290)`, `a variant the device cannot decode is never fetched (ADR 0290)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/EpisodeDownloadsTest.kt`: `a direct file Media3 cannot read is skipped for the next stream, where the base saved it (ADR 0290)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/SeriesDownloadsTest.kt`: `free space lost during a retry pause fails the entry without asking the source again (ADR 0290)`
