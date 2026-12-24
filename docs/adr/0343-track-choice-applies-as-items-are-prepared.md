# 0343. The track selector applies the episode's track choice to each playlist item as it is prepared

Status: Accepted

## Context

The Viewer kept the user's audio and subtitle choice by label (ADR 0167) and applied it after a player reported an
item's tracks, as overrides on that item's track groups; the pool chose a stream's first separate audio the same way
(`FirstSeparateAudio`). An override names one `TrackGroup`, so it never reaches the next episode buffered behind the
current one (ADR 0228), and applying it once that item plays shows the wrong subtitle for a moment or reselects and
rebuffers its audio. Changing selection before the item plays is no better: while item 1 plays, a change to its own
selection makes ExoPlayer drop what it buffered after it (#1147). So episodes with a chosen track or separate audio
could not roll on (#1321). Media3's label preferences do not cover it: separate audio carries its label only on the
item's tag, not in its `Format`, and they cannot express the locale default.

## Decision

- Every player's track selector (`PlaybackTrackSelector`) holds a `PlaybackTrackChoice` and resolves it for each item
  when ExoPlayer selects that item's tracks, which for a queued item is when it is prepared. Labels come from the same
  function as the tracks the Viewer shows (`trackLabel`, `uniqueTrackLabels`), so a label means the same track in both.
- Audio: the chosen label if the item offers it, else its first separate audio, else Media3's pick. Subtitles: Off
  shows none; otherwise the chosen label if offered, else Media3's pick, else the track naming the choice's locale,
  else the first; an item with no subtitle the device can show keeps Media3's pick. A pick Media3 already makes, such
  as an adaptive group holding the chosen track, is kept as is.
- `MappingTrackSelector.selectTracks` is final, so a forwarding `TrackSelector` hands the inner
  `ChoosingTrackSelector` the choice and the item's separate-audio labels, read from the timeline, once before each
  selection, so audio and subtitles of one item never resolve against two different choices. A test checks that it
  forwards every method Media3 can call.
- The Viewer's subtitle choice is the selector's own type (`PlaybackTrackChoice.Subtitle`: Default, Off, Labelled), so
  `ViewerActiveTracks` only passes `ViewerEpisodeChoice` to the followed `ExoPlayer` (`chooseTracks`); a new choice
  invalidates the selection. It passes it again on every tracks change, which restores it on a player the pool
  cleared and handed back to the same page. Pool release clears it. Overrides set through
  `selectSubtitle`/`selectAudio` still win.

## Consequences

The next episode buffers and starts with the chosen tracks, so every episode can roll on (ADR 0228). A choice changed
while item 1 plays still reselects it and re-buffers the queued item, as a changed choice did before. A player that is
not followed by the Viewer, such as a neighbouring page preloading, has no choice until it becomes the active page.
Moving to a Media3 version whose `DefaultTrackSelector` exposes the period to `selectAudioTrack`/`selectTextTrack`
would let the forwarding selector go.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/PlaybackTrackChoice.kt`: `PlaybackTrackChoice`, `chooseTracks`, `PlaybackTrackSelector`, `ChoosingTrackSelector`, `subtitleIndex`, `audioIndex`, `defaultSubtitleIndex`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/PlaybackTracks.kt`: `trackLabel`, `uniqueTrackLabels`, `clearTrackChoices`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerEpisodeControls.kt`: `ViewerActiveTracks`

## Guarded by

- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/ViewerEpisodeHandoffTest.kt`: `a chosen subtitle or audio language, or separate audio, is on the next episode from its first moment, so it rolls on with them (ADR 0228, 0343)`, `whenever the choice changes around a roll-on, the next episode ends on it, and never starts on another once it was set first (ADR 0228, 0343)`, `a player given back forgets its track choice before another video takes it (ADR 0343)`, `a rolled-on episode shows its own subtitles from its start, and a subtitle delay never holds it back (ADR 0224, 0343)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/PlaybackTrackChoiceTest.kt`: `every item gets the subtitles and audio chosen on the last, by label (ADR 0343)`, `with no choice, the subtitle in the device's language shows, else the first, unless Media3 shows one (ADR 0343)`, `a chosen subtitle the item lacks shows its default instead of none (ADR 0343)`, `the Viewer's selector hands every call Media3 can make on to the one that chooses (ADR 0343)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerEpisodeScreenTest.kt`: `an episode with a chosen subtitle and audio language rolls on into the next with them, without pausing or seeking (ADR 0228, 0343)`
- `media-kit/src/androidTest/kotlin/com/theoriacodex/app/viewer/EpisodeHandoffDeviceTest.kt`: `anEpisodeWithAChosenSubtitleAndAudioRollsOnIntoTheNextAlreadyOnThem_adr_0343`
- Left to prose: an item whose subtitles the device cannot show keeps Media3's pick, and Off shows none even then; no
  fixture offers a subtitle Media3 can pick but the renderer does not handle.
