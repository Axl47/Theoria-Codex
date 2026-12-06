# 0252. Episodes download into the series queue and play from their offline copy

Status: Accepted

## Context

An anime episode resolves to streams whose addresses and headers expire, arrive as a direct file or an HLS playlist, and come with separate subtitle files. The series download queue (ADR 0027) already owns network rules, cancellation, removal, delete-after-watching, App Lock redaction, the Library offline listing and the storage chart. A second downloader, such as Media3's download manager and cache, would keep its own index outside all of that.

## Decision

- Episodes use the same queue, lanes and offline store as chapters. The automatic lane stays manga-only, so a long episode never holds back a download the user asked for. Resolving, fetching and the decisions about them live in core-data. `SeriesTransport` is the only network and file boundary, implemented by `SeriesHttpTransport`.
- Streams are resolved when the fetch starts, never when the entry is queued. They are tried in the extension's order and the first one that can be saved wins. A stream is skipped only for a permanent reason: DASH, an unsupported or protected playlist (anything but VOD with no key or AES-128, including key methods Media3 parses away), a file with no video, or a file or playlist with no audio while the stream offers its audio separately. A timeout or server error holds the entry for later rather than falling to another stream.
- A 401, 403, 404 or 410 on any file of the attempt resolves the episode again once and starts that stream's files over. A second one holds the entry for later.
- A direct file is saved whole. For HLS, the variant follows the Download quality (Data saver takes the lowest bandwidth, otherwise the highest), plus the group's default audio rendition when the audio is separate. Every segment and init segment is saved as its own decrypted file. The store's `$index.<ext>` names are fixed before fetching, so local playlists, and a local multivariant playlist when the audio is separate, name them directly.
- Every external subtitle of the chosen stream is saved, within `MAX_SUBTITLES`, `SUBTITLE_MAX_BYTES` and `SUBTITLES_MAX_BYTES`. A subtitle that is not a subtitle is dropped, and so is one still gone after the episode is resolved again. A subtitle that fails in transit holds the episode, so a copy never commits without a subtitle a passing failure took away.
- A failed file is rewritten from scratch on each try within the attempt. An interrupted attempt is discarded with its staging folder. No partial state outlives an attempt.
- A disk too full for a file's declared length plus `SPACE_MARGIN_BYTES`, or a local write failure while free space is under that margin, makes the entry unavailable after the staging folder is gone. This applies to chapter pages too. Other failures stay retryable.
- The stored post keeps no remote address or header. `ImageRef.label` holds the stream's label on the playable file and each subtitle's language on its file. `offlineEntryMedia` turns a copy whose first file is a video or a playlist into one local stream with its subtitles. The Viewer then plays it on the same path as an online stream, without consulting the extension.
- Download progress is one fraction for chapters and episodes. Download notices name no kind, and under App Lock they show counts only.

## Consequences

A downloaded episode plays with its extension disabled or uninstalled, counts in the storage chart and the Library listing, and goes with the series' other copies. In-manifest HLS subtitles, extra audio tracks, automatic episode downloads and resuming across attempts are not supported. Adding any of them means a change here, not a second store.

## Applies to

- `core-data/src/main/kotlin/com/theoriacodex/data/repository/EpisodeDownloads.kt`: `EpisodeDownloads`, `offlineEntryMedia`, `spaceChecked`, `retryableDownloadFailure`, `downloadAttempts`, `containerMime`, `subtitleMime`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/EpisodePlaylists.kt`: `chooseVariant`, `downloadable`, `hlsLayout`, `hlsIv`, `decryptAes128`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/SeriesTransport.kt`: `SeriesTransport`, `HttpStatusException`, `LocalWriteFailed`, `NoSpaceLeft`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/SeriesHttpTransport.kt`: `SeriesHttpTransport`
- `app/src/main/java/com/theoriacodex/app/series/SeriesReader.kt`: `posts`
- `app/src/main/java/com/theoriacodex/app/series/SeriesNotifications.kt`: `downloadProgressNotification`, `failedNotice`, `waitingNotice`

## Guarded by

- `core-data/src/test/kotlin/com/theoriacodex/data/repository/SeriesDownloadsTest.kt`: `an episode saves its direct file and subtitle and opens offline as a stream, where the base failed it as unavailable (ADR 0252)`, `an episode with no downloadable stream leaves the queue as unavailable (ADR 0252)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/SeriesDownloadsInterleavingTest.kt`: `queue, copies and staging stay consistent under random interleavings, removals and process death (ADR 0027, 0252)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/EpisodeDownloadsTest.kt`: `an encrypted playlist is saved decrypted, with an explicit IV or the media sequence and rotating keys, and opens offline as one HLS stream (ADR 0252)`, `a separate audio rendition is saved beside the video with a local multivariant list naming both (ADR 0252)`, `a segment that answers 403 re-resolves the episode once and saves from the new address, where the base kept the stale one (ADR 0252)`, `a second 403 after re-resolving leaves the episode queued and cleans up, rather than failing it or asking again (ADR 0252)`, `a DASH stream and a file with no video are skipped for the next stream that is saved (ADR 0252)`, `a playlist with no audio of a stream that offers audio separately is skipped for the next stream that is saved (ADR 0252)`, `a subtitle that fails in transit holds the episode for later rather than saving it without (ADR 0252)`, `a subtitle that is gone once the episode is re-resolved is dropped and the episode and its other subtitles still save (ADR 0252)`, `a file that will not fit leaves the queue as failed and leaves no staging folder, where the base retried a full disk forever (ADR 0252)`, `a write failure on a nearly full disk fails the episode, where the base retried a full disk forever (ADR 0252)`, `a write failure with plenty of free space stays queued, as it is not a full disk (ADR 0252)`, `a manga page that cannot be written on a nearly full disk fails the chapter, where the base retried a full disk forever (ADR 0252)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/EpisodePlaylistsTest.kt`: `a fragmented playlist marks the discontinuity once and names each distinct init segment, listing a shared one once (ADR 0252)`, `only a finished, unprotected playlist with segments can be downloaded (ADR 0252)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/SeriesHttpTransportTest.kt`: `a live or sample-encrypted playlist says so (ADR 0252)`, `a body over its limit is refused, and a file that cannot be written is a local failure rather than a network one (ADR 0252)`
- `app/src/test/java/com/theoriacodex/app/series/SeriesReaderTest.kt`: `aDownloadedEpisodeOpensAsItsLocalStreamWithSubtitlesWhileItsExtensionIsGoneWhereTheBaseServedItAsPages_adr_0252`
- `media-kit/src/androidTest/kotlin/com/theoriacodex/app/viewer/EpisodeDownloadDeviceTest.kt`: `anEncryptedPlaylistWithSeparateAudioDownloadsThenPlaysAndSeeksOfflineWithItsSubtitle_adr_0252`, `aSilentPlaylistOfAStreamWithSeparateAudioIsSkippedForADirectFileThatPlaysOffline_adr_0252`
- Left to prose: notification wording under App Lock is pinned by `AppLockNotificationsTest` without a tag because that test belongs to the App Lock records.
