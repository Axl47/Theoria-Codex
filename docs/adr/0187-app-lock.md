# 0187. The app lock gates the whole app behind a device-owner check and fails open only without a screen lock

Status: Accepted

## Context

The lock protects an app that can show private content. It must not lock its owner out, must not leave content readable behind the prompt, and must not be switched by a backup. Picture-in-picture keeps playing while the app is not in front.

## Decision

- `AppLockSession` tracks whether this run has passed the lock. Time away starts at pause and ends at resume; more than `APP_LOCK_GRACE_MS` (60 s) away locks again. Picture-in-picture counts as away, since it keeps playing but must not hand back the whole app later.
- `AppLockViewModel` is scoped to the activity, so an unlock survives rotation and ends with the process: a fresh start is always locked. The choice is stored in its own `app_lock` SharedPreferences file, not the settings store, so exporting or restoring a backup never switches it.
- The first read runs on the injected `io` context. `enabled` is null until the read finishes and the app counts as locked until then. `preferences` is set together with `enabled`; writes to it only queue, so `update` runs on the main thread, in call order, and outlives the ViewModel. `update` does nothing before the choice is read, and unlocks the session so switching the lock on leaves the app open.
- `appLockViewModel()` returns the one lock shared by the app root and Settings.
- `AppLockGate` composes its content only while unlocked, so nothing plays or can be read behind the lock; saved UI state is kept in a saveable state holder and restored on unlock. While `enabled` is null it shows nothing: neither the content nor a prompt its owner may have switched off. While the lock is on or not yet known, the app is left out of the recent-apps preview (`setRecentsScreenshotEnabled`).
- `AppLockScreen` asks once each time the app comes to the front (on resume after start, and not while in picture-in-picture); after a cancel the Unlock button asks again.
- `confirmDeviceOwner` accepts a weak biometric or the screen lock. Only a device with no screen lock reports `NO_SCREEN_LOCK`, and `AppLockScreen` treats that as passed so the device cannot shut its owner out. A missing activity or keyguard, or a prompt that cannot be shown right now, counts as cancelled, so the lock holds and can be tried again.
- Notifications live outside the gate, so while the lock is on they name no series, chapter, episode or post: new-chapter, download and clip notices fall back to counts and generic titles. Each notice reads the stored choice through `appLockEnabled`, which reads on `Dispatchers.IO` so a notice posted from the main thread never reads disk there. A chapter download reads it for each notice it posts, and a clip reads it after any lookup, so turning the lock on mid-download takes effect at the next notice. Notices post through `postPrivately`, which reads the choice again after posting and clears a titled notice if the lock turned on meanwhile. Turning the lock on also clears the new-chapter, download and clip notices already showing (`hidePrivateNotices`); a foreground progress notice cannot be cleared and is replaced redacted at its next update. An ordinary post download reads the choice as it hands the file to Android's download manager and, while the lock is on, asks for a generic title and description and for no completion notice: tapping that notice opens the file in another app without asking for the device owner. Its progress notice stays, and tapping it opens nothing; a failed download then shows only in the app's download queue. Switching the lock on, and every app start with it already on, rewrites each download the manager holds that still asks for a completion notice to the same generic title and progress-only notice (`hidePostDownloadNotices`), and a download handed over as the lock was switching on is rewritten right after. The download manager redraws a notice already posted only while one of its downloads is running, so the rewrite ends by deleting a row that does not exist, which makes it redraw them all. It writes the owner's own rows under `content://downloads/my_downloads`, columns Android does not publish, so a release that stops accepting them leaves those notices as they were. While the lock is on, text the app copies is marked sensitive, so the system keeps it out of clipboard previews. That covers text copied from a text field or a selection too: `AppLockGate` gives its content a clipboard that marks each copy sensitive, reading the choice at the moment of the copy. It must be an `AndroidClipboard`: Compose's text toolbar unwraps the platform clipboard and crashes on any other kind. The share sheet's own Copy is Android's: it builds a new clip from the shared text and never marks it, and no share option hides Copy alone, so text shared through the sheet and copied there can still show in the preview. Removing it would mean sharing the text in a form some apps cannot read, or stopping text sharing while the lock is on. Image and file shares have no Copy. The stored choice lives in media-kit (`appLockPreferences`) so post downloads can read it.
- A notification action that would hand content to another app is gated like the app itself. A saved clip's notice opens `ClipShareActivity`, which reads the choice at the tap, asks through `confirmDeviceOwner` while the lock is on and only then opens the share sheet; it asks even within the grace period, since it cannot see the app's session. It runs in its own empty task, so the tap never brings the app forward; it is see-through so that no splash screen flashes, and paints itself opaque before asking, so nothing on screen shows behind the prompt. Leaving it (`onStop`) drops the request, and it handles configuration changes itself, so a rotation does not restart the prompt.
- `AppLockRow` asks for the same proof when the lock is switched on or off. With no screen lock the app lock already does nothing, so it may still be switched off but cannot be switched on. The row is inside the gate, so it shows only once the stored choice is known.

## Consequences

An owner without a screen lock gets no protection and no lockout. A cancelled prompt leaves the app locked. Changing the grace period or moving the choice into the settings store (and so into backups) changes what a restore can do to the lock.

## Applies to

- `app/src/main/java/com/theoriacodex/app/applock/AppLock.kt`: `APP_LOCK_GRACE_MS`, `postPrivately`, `hidePrivateNotices`, `AppLockSession`, `AppLockViewModel`, `appLockViewModel`, `AppLockGate`, `AppLockClipboard`, `AppLockScreen`, `confirmDeviceOwner`
- `app/src/main/java/com/theoriacodex/app/settings/AppLockRow.kt`: `AppLockRow`
- `app/src/main/java/com/theoriacodex/app/series/SeriesNotifications.kt`: `notifySeriesUpdate`, `downloadProgressNotification`, `failedNotice`, `waitingNotice`
- `app/src/main/java/com/theoriacodex/app/media/EpisodeClipService.kt`: `notifyClipSaved`, `notifyClipFailed`
- `app/src/main/java/com/theoriacodex/app/media/ClipShareActivity.kt`: `ClipShareActivity`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/AppLockSetting.kt`: `appLockPreferences`, `appLockOn`, `appLockEnabled`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/PostDownloadService.kt`: `enqueuePostDownloadId`, `hidePostDownloadNotices`, `hidePostDownloadNotice`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/PostClipboard.kt`: `copyTextToClipboard`, `markSensitive`

## Guarded by

- `media-kit/src/test/kotlin/com/theoriacodex/app/media/PostDownloadsTest.kt`: `every download still asking for a completion notice loses it and its title, and one refusal stops no other (ADR 0187)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/PostDownloadsTest.kt`: `a download handed over as the lock was switching on is rewritten and the notices redrawn (ADR 0187)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/PostDownloadsTest.kt`: `a refused rewrite of a late hand-off redraws nothing (ADR 0187)`
- `app/src/test/java/com/theoriacodex/app/applock/AppLockNotificationsTest.kt`: `switching the lock on, and a later start with it on, hide the notices of earlier downloads (ADR 0187)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/PostClipboardTest.kt`: `copied text is marked sensitive only while App Lock is on (ADR 0187)`
- `app/src/test/java/com/theoriacodex/app/applock/AppLockGateTest.kt`: `text copied from a text field is marked sensitive while the lock is on, through a clipboard Compose can unwrap (ADR 0187)`
- `app/src/androidTest/java/com/theoriacodex/app/media/PostDownloadNoticeDeviceTest.kt`: `hidingNoticesTakesAFinishedDownloadsNoticeOffTheShade_adr_0187`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/PostDownloadsTest.kt`: `with app lock on, a download hides the title and page address and asks for no completion notice (ADR 0187)`
- Left to prose: that Android removes a progress-only notice when the download ends and that tapping it opens nothing; checked on an emulator, never in a test.
