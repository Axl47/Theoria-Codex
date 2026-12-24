# 0357. Updates compile at install from a profile inside the APK

Status: Accepted

## Context

Every release carries a baseline profile, the list of code worth compiling ahead of time, in `assets/dexopt/`. Android does not read that copy while installing: ProfileInstaller hands it over at the first launch, and the phone compiles it on its next idle, charging night. Until then an updated app ran uncompiled. The worst frame of the series, reader and deck journey was about 44 ms that way against 30 ms compiled ([0199](0199-macrobenchmark-journeys.md)).

Android compiles at install when the profile arrives with the APK, in the binary format Android 12 introduced. It takes it from a `.dm` file in the same install session, or from `assets/art-profile/baseline.prof` in the APK itself. The system installer screen the updater opens accepts one APK, so a `.dm` would need the updater to run its own `PackageInstaller` session: a new path through confirmation, cancellation, storage and process death for the one feature that delivers every fix.

## Decision

- The APKs an updater installs (`release`, `personalRelease`, `releaseAcceptance`) carry the profile at `assets/art-profile/baseline.prof`. `EmbedInstallProfileTask` copies the Android 12 format AGP already produces for the variant's final code, so the profile and the code come from one build. The updater is unchanged, and any other installer gets the same result.
- The generated profile belongs to the `release` source set, so `personalRelease` and `releaseAcceptance` add it by name. Without it they had only the libraries' rules, and the acceptance lane tested a different profile from the one that ships.
- A profile Android cannot use costs nothing but the compilation: Android installs the app and ignores it.
- Because that failure is silent, `scripts/verify_install_profile.py` makes Android's comparison on the host: format, the checksum of every dex file, and a minimum number of classes, which catches committed rules that no longer name the app's code. It runs in the R8 release part on both APKs, whose result every release needs, and in the Release workflow on the signed APK.
- The release acceptance lane reads `dumpsys package dexopt` right after installing, on both supported Android versions, and fails unless the app was compiled by the install.
- Measurement builds carry no install profile. Android would compile them at install, and a benchmark that asks for no profile would silently get one.
- `assets/dexopt/` and ProfileInstaller stay: Android's profile path at first launch is unchanged.

## Consequences

An update takes a few seconds longer to install, because Android compiles during it (about 7 s against 1.5 s on the Android 16 emulator). The task reads AGP's internal `CompileArtProfileTask.dexMetadataDirectory`, so an AGP upgrade that moves it fails the build. The path inside the APK is ART's own convention rather than a documented API; if a future Android stops reading it, the acceptance lane fails and updates fall back to compiling overnight.

## Applies to

- `app/build.gradle.kts`: `EmbedInstallProfileTask`
- `scripts/verify_install_profile.py`: `verify`, `MINIMUM_CLASSES`
- `scripts/verify_release_acceptance_device.sh`: `dexopt_state`

## Guarded by

- `scripts/tests/test_verify_install_profile.py`: `test_accepts_only_a_profile_made_from_the_packaged_code_adr_0357`, `test_refuses_a_missing_unreadable_or_empty_profile_adr_0357`, `test_refuses_a_profile_whose_rules_no_longer_name_the_apps_classes_adr_0357`
- `scripts/check.sh`: `scripts/verify_install_profile.py`
- `scripts/tests/test_release_acceptance_preflight.py`: `test_an_install_that_left_the_code_uncompiled_fails_before_any_launch_adr_0357`
- Left to prose: that measurement builds carry no install profile is the build-type list in `app/build.gradle.kts`.
