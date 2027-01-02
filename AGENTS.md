# THEORIA CODEX AGENTS DOCUMENT

## Development Rules

*Before every PR:* run the targeted unit tests for the module(s) you changed (`./gradlew :<module>:testDebugUnitTest` for Android modules; `:<module>:test` for the plain JVM ones: `app-logic`, `core-domain`, `core-data`, `core-sources`, `core-stubs`, `detekt-rules`; both skip Kover instrumentation) and let `scripts/hooks/pre-push` run the policy checks (line budgets, module layering and registration, architecture rules, the comment ban, ADR and subsystem-doc integrity) and changed-file Detekt (on a fresh clone, enable it once with `git config core.hooksPath scripts/hooks`); then push and let GitHub's Verify workflow run the full suite (unit tests with coverage, Detekt, lint, duplicates, and screenshots). Do not run `scripts/check.sh --record` locally by default: it holds ~16 GiB RAM across daemons and parallel test workers while GitHub still runs screenshots anyway. Keep `scripts/check.sh` (and `--part <name>`) for reproducing a CI failure locally or verifying offline; `--record` still works when run explicitly, and GitHub reuses the result for any commit with the same build inputs (`scripts/release_gate.py input-key`; commits that touch only Markdown outside `docs/adr/`, `docs/subsystems/` and source trees reuse their parent's). R8, release and benchmark builds (`--part release`) and emulator tests run on GitHub after merge to `main`. Bypass `scripts/hooks/pre-push` only with `--no-verify`.

The pre-push hook's changed-file Detekt (`scripts/detekt_changed.sh`) can pass code that Verify's module Detekt (`:<module>:detektDebug`, or `:<module>:detektMain` for JVM modules) fails, as seen with `SuspendFunSwallowedCancellation`; run the module task locally after changing coroutine cancellation or exception handling.

After changing `detekt-rules`, run `./gradlew --stop` before the next Detekt run: a reused Gradle daemon can keep running the old rules and report findings the source no longer has.

Keep Detekt's own `parallel` setting disabled: concurrent Kotlin 2.4 FIR/PSI traversal can hang or report missing declarations. Android Debug analysis receives its module's public `JavaCompile.destinationDirectory` after AGP registers variant tasks, so generated BuildConfig and Room Java types resolve. Run lint after multi-variant coverage/code generation finishes; otherwise lint can read Room-generated Java files while another variant regenerates them. Offline lint retains source checks while avoiding dependency-version network lookups. If a hand-run lint reports a Kotlin FIR/UAST internal resolver crash, retry it alone in a fresh process with `--offline --no-daemon`, as `scripts/check.sh` does.

Leave Kotlin's `-Xbackend-threads` unset. In Kotlin 2.4.21, and still in 2.5.0-RC, parallel code generation adds per-file statistics to a shared list without locking, so compiles fail intermittently with `ArrayIndexOutOfBoundsException` in `JvmIrCodegenFactory.invokeCodegen`. The Kotlin daemon's fallback then recompiles out of process, so the build still passes and the failure is easy to miss. Re-test it after Kotlin upgrades: it made a full compile of `:app`'s main code about a third faster.

Robolectric tests need Java 21 or newer because the Android SDK 36 sandbox refuses older JVMs, failing at class setup with `UnsupportedOperationException`. Set `JAVA_HOME` to a compatible JDK before running them; with Homebrew on a Mac: `JAVA_HOME="$(brew --prefix openjdk)/libexec/openjdk.jdk/Contents/Home"`. The Gradle daemon also needs JDK 21 itself installed (`gradle/gradle-daemon-jvm.properties`).

Robolectric runs offline against the Android runtime jar Gradle resolves (`robolectricAndroidAll` in the version catalog), never downloading it at test time. When Robolectric or a `robolectric.properties` sdk changes, set that version to the one the new Robolectric's `DefaultSdkProvider` names, or every Robolectric test fails with "Unable to locate dependency".

On macOS, a Robolectric test that reads two Room results of more than about 16 KB at the same time can freeze its JVM at 100% CPU, deaf to `jstack` and SIGTERM: each such read calls `tmpfile()`, whose signal mask is process-wide on macOS, and two overlapping calls can leave the JVM's own fault signals blocked. Run that test's readers on one `Dispatchers.IO.limitedParallelism(1)`, as `RoomLibrarySnapshotTest` does.

Gradle also needs a JDK 17 installed for the JVM modules' `jvmToolchain(17)`, and no toolchain download repository is configured. Gradle finds JDKs only in standard locations, so a JDK installed by mise or another version manager must be listed in `org.gradle.java.installations.paths` in `~/.gradle/gradle.properties`, or the check fails with "Cannot find a Java installation ... languageVersion=17".

Screenshot reference images (`app/src/test/screenshots`) are CI's Linux renders; macOS draws text differently, so a Mac can only capture screens to look at (`scripts/screenshots.sh capture`) and never records or compares references. On Linux, `capture` replaces the committed references, so restore them if you only wanted to look. After a UI change fails Verify's screenshots part, `scripts/screenshots.sh record` pulls that run's Linux renders; commit them. Screenshots use fixture posts with solid-color images, never provider media.

Fresh git worktrees lack the gitignored `local.properties`, so Android Gradle tasks fail with "SDK location not found"; copy it from the main checkout or set `ANDROID_HOME` first.

On a sandboxed workstation, a Gradle daemon in another sandbox can hold `~/.gradle`'s file-content cache lock where it cannot be stopped, so builds fail with "Timeout waiting to lock file content cache". Give the checkout its own `GRADLE_USER_HOME` (copying `caches/modules-2` and `wrapper/dists` avoids a full download) and copy `gradle.properties` into it, or the JDK 17 toolchain is not found.

Close any T3 `agent-device` session before `am instrument`: its accessibility helper holds UiAutomation, so Compose journey tests fail with "UiAutomationService already registered" or "UiAutomation not connected".

A module whose device tests use Compose or Espresso must declare `androidTestImplementation(libs.androidx.espresso.core)` itself; without it an older transitive Espresso is used, and every such test fails on Android 17 only with `NoSuchMethodException: android.hardware.input.InputManager.getInstance`.

*Smallest sufficient implementation:* Prefer the simplest design that satisfies the stated requirements. Do not expand architecture or scope without a concrete requirement.

*First-pass convergence:* Before the initial patch, identify the required data flow, UI states, error paths, acceptance checks, and validation plan. Prefer one coherent implementation pass over speculative partial patches.

*Bounded validation:* Plan one focused validation batch. Avoid repeated snapshots, equivalent selector checks, duplicate browser setup, and full revalidation unless a later patch changed the relevant behavior.

*Report retention:* Regularly prune generated reports, performance traces, recordings, and duplicate captures under `build/reports/` once the related work is complete and the evidence is no longer needed. Keep complete iteration evidence required for active acceptance or release decisions; archive anything that must be retained before pruning.

*Offline preflight:* Before a substantial offline Gradle batch, check that its required dependencies and generated artifacts are available; resolve missing prerequisites before running the batch.

*Root-cause repair:* When validation fails, identify the common cause and group related fixes into one patch instead of repairing symptoms one at a time.

*Stop after sufficient evidence:* Once the required validation passes, stop unless there is a reproducible defect, missing requirement, or explicit evidence gap. 

*Maintainability:* Long term maintainability is a core priority. If you add new functionality, first check if there is shared logic that can be extracted to a separate module. Duplicate logic across multiple files is a code smell and should be avoided. Don't be afraid to change existing code. Don't take shortcuts by just adding local logic to solve a problem.

*No code comments:* Kotlin and Java code comments, KDoc and TODOs included, are banned (`scripts/check_comments.py`); record non-obvious decisions in `docs/adr/`.

*Subsystem docs:* `docs/subsystems/` has one short doc per subsystem: what it owns, the rules a change must keep, and the records behind them. Read the doc for the area you are changing before you start (`docs/subsystems/README.md` lists them). When a change makes a line untrue, fix the line in the same change. A new record needs a link from the doc whose rule it supports (`scripts/check_subsystems.py`).

*Cross-source parity:* Performance, preloading, network and smoothness optimizations live in shared code (media delivery, Viewer prefetch, HTTP client, player pool) and apply by default to every source that can supply what they need, Custom Sites included. Decide from what a post's media offers, not from lists of source names; a source that must opt out says why where it opts out. When an optimization needs work in one source (a smaller rendition, an early video URL), check every other source in the same change and either wire it up or record why it cannot benefit.

## ExecPlans

For complex features or significant refactors, use an ExecPlan from design through implementation.

The current plan standard lives at `.docs/PLANS.md`. New ExecPlans should be standalone HTML files in `.docs/exec/<kebab-case-name>.html`. Plans are local history: `.docs/exec/` is gitignored, so never commit a plan or link one from committed files. From a worktree, write the plan to the main checkout's `.docs/exec/` (`$(git rev-parse --git-common-dir)/../.docs/exec/`), because worktrees are deleted after landing.

Keep active ExecPlans current while working: progress, decisions, surprises, validation evidence, and outcomes should reflect reality before the work is closed.

## Final Output

If working by yourself, handle creating a commit for each change or fix; if working with an orchestrator/other agents, follow their instructions on commits instead.
Use concise Conventional Commit messages that explain the change; add a body when its purpose or tradeoffs need context.

## Communication

Explain plans, questions, and completed work in plain system-level language. The user is strongest at holding how the whole app connects and flows, so focus on architecture, feature boundaries, runtime behavior, and user-visible consequences. Keep deep implementation detail available when it matters, but do not lead with it.

Keep `AGENTS.md` limited to durable product intent, safety boundaries, and acceptance or release requirements that cannot be inferred from the codebase. Add findings only when they meet that bar; leave implementation details, app flows, and resolved bug histories in code, tests, or focused documentation.

## Android Support

- Support only the latest stable Android major release and its immediate predecessor; previews do not move the support window. Currently: Android 17 (API 37) and Android 16 (API 36). Keep the minimum SDK, documentation, and test matrix aligned as this window advances.
- Prefer platform APIs available throughout that window and remove obsolete OS compatibility branches when touched. Saved-data and credential migrations may be removed once more than two releases have shipped after the last release that needed them. The app has two users, both updating daily.

## Non-obvious Constraints

- Likes and creator follows are local actions. Do not add remote bookmarks, favorites, follows, or notification subscriptions.
- Every visibly presented animated/video card must autoplay simultaneously. Performance improvements must preserve this behavior.
- UI changes follow `docs/product-constraints.md`: persistent screen space is for controls that stay useful in repeated use, and nothing adds onboarding copy.
- Agreed but unscheduled work is a GitHub issue labelled `backlog`; do not keep backlog files in the repo.

## Personal-device Safety

- Device checks run on an emulator, never on the personal phone, and are never skipped. Performance measurements are a separate lane that needs the phone (`scripts/verify_performance_device.sh`, `scripts/media_bench_device.py`, `scripts/real_data_device.sh`, `scripts/live_latency_bench.py`). `serial="$(scripts/device_target.sh --prepare)"` finds the emulator even while the phone is connected, refuses an Android version the app does not support, clears error dialogs that would swallow Back presses, cuts apps off from live providers until the emulator reboots (`THEORIA_LIVE_PROVIDERS=1` reconnects them for a check that needs a real source), and prints the serial and SDK level; record both with the result. Run it after each boot, before launching the app. With several emulators connected, name yours in `ANDROID_SERIAL`. If it reports a dialog that stayed open, restart the emulator. Leave the phone's connection alone.
- The device scripts find the emulator the same way: `DEVICE_TEST_CLASS=<class> scripts/verify_debug_device.sh app` runs one class and `scripts/repeat_device_test.sh app <class> <count>` repeats it. Before a hand-run `adb -s "$serial" install -r -t` and `am instrument`, run `scripts/verify_device_apk.py <apk> --package <application ID>` on every APK; without `--package` it expects the acceptance app.
- On the Mac, run device tests on the `theoria-search-test` AVD (Pixel 6, API 36, `google_apis` arm64-v8a, no Play Store), opened through T3 Code's `device_open`. Recreate it with those settings if it is missing.
- On the Linux workstation, run device tests on the `agent-1` to `agent-3` AVDs (Pixel 8, API 36, `google_apis` x86_64, no Play Store, KVM-accelerated), opened through T3 Code's `device_open`.
- Inside a ward, use the ward's own emulator. Drive it with T3's device tools, or with `am instrument` if they fail (close any `agent-device` session first); report the exact errors only if both fail. Package, signing and provider-media rules apply unchanged. A ward is never a reason to skip a device check.
- These AVD images have no `curl`; to fetch from a host or `adb reverse` port on the device, use `toybox nc` and keep its input open about 2 s, since it hangs up as soon as its input ends.
- The API 36 emulator draws the scaled picture of a very tall vertical-reader strip black (1080x40000; 24,000 rows draw, and a phone draws both), so keep device fixtures shorter and do not read the black as an app bug.
- Other worktrees share these AVDs, so its `com.theoriacodex.debug` data can hold a newer Room schema and fail at launch with "Saved data could not be opened safely". For checks by hand, use the isolated `releaseAcceptance` APK (`com.theoriacodex.acceptance`) instead of clearing debug data. Instrumentation tests always run on the debug app, so give them an emulator whose debug data fits this branch.
- Debug builds are signed with each machine's own `~/.android/debug.keystore`, and the personal phone's `com.theoriacodex.debug` carries the Mac's key, so a debug APK built elsewhere fails to install there with `INSTALL_FAILED_UPDATE_INCOMPATIBLE`. Build debug APKs for the phone on the Mac (delegate it from other machines) and confirm with `apksigner verify --print-certs` that the certificate matches the installed app's; never uninstall to get past the mismatch, since that wipes its data.
- Protect `com.theoriacodex` and its data. Before any device installation or test, verify every packaged APK’s application ID and signing lane; variant names are insufficient. New or changed device commands require a host-only task-graph/preflight check.
- Automated device lanes must use isolated packages. Production changes require explicit authorization; destructive actions require authorization for the exact action after explaining possible data loss. Production installs use the signed release/update path.
- Developer profile copying must remain read-only against production and excluded from public builds.
- Never alter unrelated phone packages, governors, or persistent device settings to make benchmarks pass. Never configure `SideEffectRunListener`.
- Exception: for unattended benchmark or test runs, keep the screen awake (screen timeout or `svc power stayon`) and restore the original value when the run ends.
- Provider feeds are poorly moderated and can show sexualized depictions of minors. When testing on a device, use logs and accessibility text instead of screenshots or recordings wherever feeds, search results, or the Viewer show provider media. Do not save, describe, or look at such content; if it appears, leave that screen and tell the user.

## Acceptance and Releases

- Builds, mocks, and host tests do not establish live provider authentication, hardware playback, PiP, or TalkBack behavior. Performance acceptance requires physical-device measurements, simultaneous-autoplay coverage, and retained complete iteration evidence. Calibration requires three complete runs of the same APK under matching conditions.
- Use `.codex/skills/theoria-release/SKILL.md` for releases. Approving the version and release notes authorizes the agent to start the `theoria-release` T3 workflow, which commits the release files straight to `main`, runs the Release workflow, and publishes.
- `scripts/check.sh` runs one check at a time per machine, so a second run waits for the first (`THEORIA_CHECK_SLOTS`). `.docs/DEVELOPMENT.md` lists the coverage floors; `config/quality/hotspot-budgets.json` the line budgets.
- Results are recorded per code, not per commit: the pre-PR check (`scripts/check.sh --record`, or Verify on the PR), the screenshot comparison (Verify only), the R8 release part, and the emulator tests on Android 16 and 17. PRs run only the pre-PR check and the screenshot comparison, skip each one already recorded, and only read caches.
- Every push to `main` runs the Main workflow, the only run that saves caches. It runs the pre-PR check and the screenshot comparison even when recorded, and skips the R8 release part or the emulator tests only when that result is already recorded for the same input key. Release only promotes: it requires all four results for the commit, runs any missing one itself rather than failing, and creates the tag only after everything passes.
- `models-<family>-N` prereleases (such as `models-vision-1`) hold files that shipped APKs download on demand, pinned by SHA-256. Never edit, replace or delete one; publish a new N instead. Model tags never start with `v`, so they can't be mistaken for app releases.
- Emulator tests do not run on PRs. For a risky change, such as a database migration, navigation, or playback, also run `gh workflow run device-validation.yml --ref <branch>`. A full run that passes records its result, so `main` skips the emulator tests if the branch lands with the same build inputs; a single-class probe records nothing.

Landing: PR, then green checks on a branch that is up to date with `main`, which the ruleset requires. When the PR is behind, run `gh pr update-branch <number>` and wait for Verify to pass again; then `gh pr merge <number> --merge`, and if `main` moved meanwhile, repeat. Once GitHub reports it merged, update local `main` and delete the branch and worktree. Never pass `--admin`, and don't land with T3's `pull_request_merge`: agents hold admin rights, and both merge past the ruleset, even a branch that is behind.
