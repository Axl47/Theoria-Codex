# 0058. The real-extension device harness reports text only and measures extensions without the app's browser

Status: Accepted

## Context

Provider feeds are poorly moderated and can show sexualized depictions of minors, so provider media must never be shown, saved or described.

## Decision

- Harness tests report counts, types, sizes and timings as text only; they never play, show or save media, and describe a response by its leading bytes rather than content type. They run against the module's own test package with the host installed without the app's WebView, so sites behind a browser check fail as they would before any check is passed (`NoCookies`, `NoBrowser`).
- They are skipped unless an APK is named (`animeApk` / `extensionApk`), or a source number for the challenge probe (`challengeProbe`). No CI job runs this module's device tests, so they need no entry in the intended skips ([0286](0286-emulator-lane-reports-what-it-ran.md)).
- `ChallengeProbeTest` gathers the evidence [0050](0050-source-host-outages-and-challenges.md)'s open question needs: for one installed source, whether a page below the site's root and the root itself are challenged, and whether clearing either in the hidden browser lets the page through. It is the one harness test with a browser: it sends through the shipping `ChallengePass` with a WebView of its own, because this module may not depend on media-kit's, and keeps cookies in the test package's own store, emptied before each question. It prints the host, yes or no, and the HTTP status, never a path, title or page.
- Covers are fetched all at once as well as singly because a feed asks for every cover on screen together and some sites answer differently.

## Consequences

Apart from the probe, harness results cannot establish behavior that depends on the app's browser cookies.

## Applies to

- `extension-host/src/androidTest/kotlin/com/theoriacodex/extensionhost/Harness.kt`: `Harness`, `NoCookies`, `NoBrowser`
- `extension-host/src/androidTest/kotlin/com/theoriacodex/extensionhost/AnimeHarnessTest.kt`: `AnimeHarnessTest`
- `extension-host/src/androidTest/kotlin/com/theoriacodex/extensionhost/ExtensionHarnessTest.kt`: `ExtensionHarnessTest`
- `extension-host/src/androidTest/kotlin/com/theoriacodex/extensionhost/ChallengeProbeTest.kt`: `ChallengeProbeTest`

## Guarded by

- Left to prose: the harness is device-only androidTest code run by hand against a named APK; reporting text only and never playing, showing or saving media is a safety rule enforced by review and AGENTS.md (a denylist of media APIs would miss as much as it caught); the host is installed with the harness's own `NoCookies` and `NoBrowser`, and extension-host depends on neither the app nor media-kit, so the app's WebView store cannot be reached from it; skipping without `animeApk`, `extensionApk` or `challengeProbe` and fetching covers both together and singly are how the harness is written, with nothing to assert outside a device run.
