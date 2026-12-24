# 0224. Subtitle size is a saved setting; subtitle delay shifts the text renderer's clock for the session

Status: Accepted

## Context

Episode subtitles are sometimes out of sync with the video, and their size suits some screens and sources but not
others. The owner wants to fix both while an episode plays and watch the subtitles change. Media3's `TextRenderer`
has no delay setting and is final. Sideloaded subtitle files enter the player as one sample at time zero
(`SingleSampleMediaSource`) and are decoded whole; subtitles inside the stream are parsed as the media is read, and
the text renderer reads at most one second ahead of the position it is given.

## Decision

- Controls: the Subtitles sheet shows a "Size and delay" row while a track is on. It closes the sheet and opens a
  floating panel at the top (`ViewerPanel.SUBTITLE_TUNING`), and the Viewer hides its chrome while the panel is open,
  even under TalkBack, so the subtitles stay visible while the episode plays. It is a chrome panel, so starting a
  clip, locking or toggling the chrome closes it, and the chrome comes back as it was. Each value has − and +
  buttons that repeat while held and turn off at their limit. A reset button shows only when a value is not the
  default. A tap outside the panel or Back closes it. Changes are sent as relative steps
  (`SubtitleAdjustment`), so fast taps never apply a stale value.
- Size: 50–200 % in 10 % steps (`SubtitleTuning`). It multiplies the system caption scale when the user has
  captions turned on in Android, so it never overrides an accessibility choice. It is global and saved in
  `ViewerSettings.subtitleSizePercent`, written as `viewerSubtitleSizePercent` only when it is not 100, so default
  settings and backups keep their bytes. A stored value is snapped to a step on read; a backup with a value outside
  50–200 is rejected.
- Delay: 0.1 s steps up to 30 s either way. A positive delay shows subtitles later. It belongs to the Viewer
  session (`ViewerEpisodeChoice.subtitleDelayMs`): it carries across episodes and ends at zero when the Viewer
  closes, since an offset fits one release of one series, not every video.
- Mechanism: the text renderer is wrapped in `DelayedTextRenderer`, a `ForwardingRenderer` that hands the renderer
  `playback position − delay` wherever Media3 passes a position (enable, reset, render, progress). A new delay is
  sent as a player message on the playback thread, followed there by a reload that reselects only the subtitle track: the Viewer's
  track selector (`SubtitleReloadingTrackSelector`) tags each text selection with a reload count, so a bumped count
  makes the text selection differ while video and audio selections stay equal. Media3 then swaps in a fresh text
  stream and re-enables the text renderer at the shifted time, and leaves the video and audio renderers and their
  buffers alone, so playback keeps going without a rebuffer, apart from the muxed-text case under Consequences. A sideloaded file is delivered again from its single sample; a
  subtitle rendition in its own HLS playlist fetches the segment at the shifted time, leaving the video's playlist alone. This
  replaced a 1 ms seek, which flushed every renderer and rebuffered the video on each change. The reload is skipped
  when the player is idle or ended; there the new delay applies from the next render. The Viewer sends a
  change after it has settled for 250 ms, so a held button causes one reload, not twenty, and only while the episode
  plays: with the legacy subtitle decoding the app uses, Media3 publishes reloaded cues only from a started renderer, so a reset while paused would blank the
  subtitle until playback resumed. A change made while paused applies on resume.
- Ending: Media3 ends a text renderer at the period end only through an `instanceof TextRenderer` call in
  `RendererHolder` (`setFinalStreamEndPositionUs`), which the wrapper does not receive. Otherwise a text renderer
  ends only once its cues run out, and it reads its end of stream only when its own clock is within a second of the
  end, so a cue past the video's end, or any positive delay, would hold the player on the last frame.
  `DelayedTextRenderer.isEnded` therefore also reports ended once playback passes the period's duration, at every
  delay. Media3 enters ENDED only on a final period, so episodes end and autoplay on time. The other lost case,
  server-side ad insertion transitions, does not apply, since no source uses it.
- Next item: when the next playlist item has subtitles too (ADR 0228, 0343), Media3 would hand them to the running
  renderer in place, and the renderer keeps the last item's cues on screen, and for sideloaded files its decoder,
  until they run out. `DelayedTextRenderer` therefore reports its stream as final, so at every period boundary, a
  loop's restart included, ExoPlayer waits for it to end (by the playback clock, as above), turns it off and on again
  for what follows, which clears every cue as a seek into the next episode would; under a positive delay the last
  delay's worth of cues is dropped there, as it is at an episode's end. It also reports an item read to its end once playback, not its own
  clock, is within the second of the end the renderer reads ahead, so a delay never holds the player at the boundary.
- Subtitles inside an HLS stream: a subtitle rendition loads in its own loader within the one HLS period, so in a Viewer
  player (`InStreamSubtitleDelaySource`) that rendition alone is started one video-playlist target duration before `playback − delay`,
  the time its renderer reads (`subtitleStartUs`). HLS loads a rendition from the segment holding its start, and a
  segmenter such as ffmpeg's writes each cue only into the segment where it begins, so the extra segment brings back
  a long cue (a sign or a lyric) that began there and is still on screen; Media3's text renderer keeps any loaded cue
  whose end is after its clock. This applies without a delay too, so a plain seek keeps such a cue, at the cost of
  at most one extra subtitle segment fetched on every seek or resume with subtitles on. Whenever Media3
  starts or resets the rendition at the playback position (preparing, a
  delay change, a subtitle switch, scrubbing ending, a seek, or HLS restarting every loader of the period), the
  period restarts it: it is turned off with every other track kept, then on again at its own time, since HLS takes one
  position for every loader in a call and leaves a rendition kept on where it was. The renderer holds a stable stream
  (`TextStream`) whose source is swapped, so after a seek the swap happens before the player resets its renderers. The
  start never crosses an HLS
  discontinuity: chunks past one take their timestamp offset from the first video chunk of that discontinuity, so a
  rendition started in an earlier one than the video would wait for an offset that never comes. It starts at the first
  of one target duration before the shifted time, the shifted time, and one target duration before the playback
  position whose own point one target duration earlier is still within the playback position's discontinuity, else at
  the playback position, so cues that began within the delay before it can be lost near a discontinuity. Starting at or just after the
  boundary was rejected: the boundaries come from the video playlist, and a subtitle segment boundary slightly later
  would land the start in the earlier discontinuity and wait the same way. Live playlists are not shifted, since their segment times
  move as the window slides.
  Only a text group without a primary group is shifted: HLS marks every track muxed into a variant (captions, in-band
  subtitles) with one, and restarting those would restart the video's loader. Media3 loads whichever loader is
  furthest behind, so under a negative delay an idle subtitle-only loader reports its next load position in playback
  time, its own time plus the delay (`SubtitleTimeLoaders`): it then loads ahead of the video instead of trailing the
  video's loaded position. While a subtitle load is running it reports its own time: a subtitle chunk past a
  discontinuity waits for the video to reach it, and reporting it as furthest behind then would stop the video from
  loading. Under a positive delay it also keeps its own time, which already trails the video, so subtitles load first
  as they do without a delay; reporting playback time there would hold a live rendition, which is not restarted, a
  delay behind the video until its segments leave the playlist window. Under a negative delay a live rendition is paced the same way; it can load only when its playlist refreshes, which can leave the video less buffer but cannot stall it. A separate subtitle-only period was rejected: each
  HLS period owns its own timestamp offsets, and WebVTT cue times are mapped through the video's. The renderer, the
  period and the loader read one delay per player (`SubtitleDelayClock`), written on the playback thread.
  A DASH subtitle adaptation set loads in its own chunk stream and gets the same wrapper and loader pacing. Raw
  WebVTT in Media3 1.11 plays correctly only as one file: its subtitle extractor reads a single file, so a set of raw
  WebVTT segments shows only the first segment it loads, with or without a delay (text inside fMP4 segments is not
  affected). A one-file set is loaded whole, but a seek inside it starts reading at the playback position, so under a
  positive delay the cues that began within the delay were skipped; the restart reloads it from the shifted time.
  DASH gets no lookback: a fresh subtitle extractor already emits the cue spanning its start time, and a lookback
  would turn every seek without a delay into a reload of the whole file. DASH tags its embedded captions with the
  video's group, as HLS does, so those stay unshifted. A static manifest has no discontinuity inside a period, since
  each period is its own Media3 period, whose positions start at zero, so a restart never reaches into the previous
  period. A dynamic manifest is not restarted; its subtitle loaders are paced like live HLS.
- Clips: a clip burns subtitles at the Viewer's size and delay when Save was pressed (`EpisodeClipTracks.subtitleTuning`).
  The burn-in reads each frame's cues at `clip start + frame time − delay`.

## Consequences

Sideloaded files have no gap because the whole file is one sample, and HLS subtitle renditions, streamed or
downloaded, show every cue at its shifted time after a seek, a delay change or a track switch. A cue that began more than
one video target duration before the restart time and is still on screen can be missing until the next cue, and in
DASH text inside fMP4 segments, any such cue that began before the restart time. Where the shifted time
would cross an HLS discontinuity, cues that began within the delay before the playback position can be lost, and
under a negative delay cues past a discontinuity arrive only once the video has loaded up to it. A looping video with a text track and a positive delay over a second
pauses on its last frame for about the delay minus a second each loop, because Media3 loops only after every
renderer has read to the end; episodes do not loop, and clip mode seeks back before the end. Text carried inside the video's own stream (CEA-608/708 captions in an HLS video playlist, or a subtitle track inside an MKV or MP4) shares the video's loader, so when its buffered samples no longer reach back to the playback position, the reload restarts that loader and the video rebuffers once, as the old seek did; no source or fixture carries such text today. Size scales text subtitles from every source; image-based subtitles (PGS, VobSub) keep their size; delay is not
remembered per series.

## Applies to

- `core-domain/src/main/kotlin/com/theoriacodex/domain/model/SubtitleTuning.kt`: `SubtitleTuning`, `SubtitleAdjustment`, `subtitleSizePercent`, `subtitleDelayMs`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/SubtitleDelay.kt`: `DelayedTextRenderer`, `SubtitleDelayClock`, `setSubtitleDelay`, `subtitleClockUs`, `SubtitleReloadingTrackSelector`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/InStreamSubtitleDelay.kt`: `InStreamSubtitleDelaySource`, `InStreamSubtitleDelayPeriod`, `VodSegments`, `subtitleStartUs`, `SubtitleTimeLoaders`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/ViewerSubtitleStyle.kt`: `applyViewerSubtitleStyle`, `viewerSubtitleTextFraction`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/EpisodeClipExport.kt`: `clipSubtitleSourceOffsetUs`, `activeAt`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/RepositoryStoreRecords.kt`: `viewerSubtitleSizePercent`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/ProfileBackupSettingsValidation.kt`: `viewerSubtitleSizePercent`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerSubtitleTuning.kt`: `ViewerSubtitleTuningPanel`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/state/ViewerStateReducer.kt`: `AdjustSubtitleDelay`

## Guarded by

- `core-domain/src/test/kotlin/com/theoriacodex/domain/model/SubtitleTuningTest.kt`: `size steps by ten percent within 50 to 200 and reset returns 100 (ADR 0224)`, `delay steps by a tenth of a second in both directions up to thirty seconds and reset returns zero (ADR 0224)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/SubtitleDelayTest.kt`: `the subtitle renderer runs behind playback by a positive delay and ahead of it by a negative one (ADR 0224)`, `subtitles end with the video at any delay, never holding playback past its end (ADR 0224)`, `a clip burns each cue in the delay later, measured from the clip's own start (ADR 0224)`, `a delay change reselects only the subtitle track, so video and audio keep their streams (ADR 0224)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/ViewerEpisodeHandoffTest.kt`: `a rolled-on episode shows its own subtitles from its start, and a subtitle delay never holds it back (ADR 0224, 0343)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/InStreamSubtitleDelayTest.kt`: `subtitles start a segment before the delay behind or ahead of playback but never across an HLS discontinuity (ADR 0224)`, `under any order of seeks, track switches, forced resets and delay changes only subtitles load from the shifted time (ADR 0224)`, `subtitle loaders are paced in playback time only under a negative delay, and load first when they trail the video (ADR 0224)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/DataStoreRepositoriesTest.kt`: `a stored subtitle size snaps to a supported step and missing means the default (ADR 0224)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/BackupGoldenTest.kt`: `a backup's subtitle size must be within 50 to 200 percent (ADR 0224)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerEpisodeControlsTest.kt`: `the subtitle sheet offers size and delay only while a track is on, and opens their panel (ADR 0224)`, `the size and delay panel steps each value, resets both from one button, and closes on a tap outside it but not on it (ADR 0224)`, `holding a step button repeats until its limit, and letting go adds no extra step (ADR 0224)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerWatchingTest.kt`: `the size and delay panel closes with the chrome, and the delay carries across episodes and sessions it replaces but starts at zero in a new one (ADR 0224)`
- `media-kit/src/androidTest/kotlin/com/theoriacodex/app/viewer/StreamPlaybackDeviceTest.kt`: `aPositiveSubtitleDelayShowsCuesLaterAndPlaybackStillEndsWithTheVideo_adr_0224`, `aNegativeSubtitleDelayChosenDuringPlaybackShowsCuesEarlier_adr_0224`, `aDelayChangeDuringPlaybackReloadsPassedCuesWithoutSeekingOrRebuffering_adr_0224`
- `media-kit/src/androidTest/kotlin/com/theoriacodex/app/viewer/InStreamSubtitleDelayDeviceTest.kt`: `aSeekShowsInStreamCuesOnTimeWithoutDelayAndTheDelayLaterWithOne_adr_0224`, `aNegativeDelayLargerThanTheBufferedVideoShowsCuesEarlyAfterASeek_adr_0224`, `aSeekKeepsALongCueThatBeganInTheSegmentBefore_adr_0224`, `aDashSeekUnderADelayShowsTheCueThatBeganWithinIt_adr_0224`, `aDashSeekWithoutADelayKeepsTheLoadedSubtitleFile_adr_0224`, `aSeekUnderADelayKeepsALongCueThatBeganInTheSegmentBefore_adr_0224`, `aDelayChangeDuringPlaybackReloadsInStreamCuesFromTheShiftedTime_adr_0224`, `aNegativeDelayPlaysAcrossAnHlsDiscontinuityWithoutStallingTheVideo_adr_0224`, `aSubtitleSwitchUnderADelayStartsTheNewTrackTheDelayBehindPlayback_adr_0224`, `anAudioSwitchUnderADelayKeepsTheSubtitlesWhereTheyWere_adr_0224`, `aPositiveDelayNeverStartsSubtitlesAcrossAnHlsDiscontinuityButShiftsWithinOne_adr_0224`, `aDownloadedCopyShowsTheCueThatBeganWithinThePositiveDelayAfterASeek_adr_0224`
- `media-kit/src/androidTest/kotlin/com/theoriacodex/app/viewer/EpisodeHandoffDeviceTest.kt`: `aRolledOnEpisodeShowsItsOwnInStreamSubtitlesAndNeverTheLastOnesCue_adr_0224`
- `media-kit/src/androidTest/kotlin/com/theoriacodex/app/viewer/EpisodeClipExportDeviceTest.kt`: `aClipBurnsSubtitlesAtTheChosenSizeAndDelay_adr_0224`
- `app/src/androidTest/java/com/theoriacodex/app/journeys/EpisodeSubtitlesJourneyTest.kt`: `aWatchedEpisodeTurnsSubtitlesOnAndKeepsTheSizeAndDelayItWasGiven_adr_0224`
- Left to prose: text muxed into the video's own stream; no source or fixture carries it.
