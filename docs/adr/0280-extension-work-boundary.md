# 0280. All extension code runs through one time-limited boundary, and a fatal error reaches the crash handler where it is thrown

Status: Accepted

## Context

[0060](0060-extension-isolation-and-failures.md) lets only a `VirtualMachineError` end the process, but four paths enforced it with four wrappers: source calls, stream lookups, the registry's loads and settings, and the HTTP and preference callbacks. Each rethrew the error to its caller and relied on nothing upstream catching it. Past a time limit the caller had already left, so a fatal error raised there was stored in an abandoned task nobody read, and the process went on with memory in an unknown state (#541). The same audit found that abandoned calls still wrote the host's caches when they finished, ordering streams and reading a source's headers had no limit, a second request for a page waited uncancellably on a monitor held across `getImageUrl`, and opening an extension's settings ran every source's hook in turn, each with the full limit, while holding the registry lock (#788).

## Decision

- `ExtensionWork.limited` is the one wrapper: `abandonAfter` on one of the three lanes 0060 sized, with `guarded` inside the work. Source calls and the page lookups an image asks for run on `HostServices.calls` and are timed on `Dispatchers.Default` (`HostServices.call`); stream lookups run on `HostServices.detached`; loads and settings hooks run on `HostServices.loads`, a cached pool of daemon threads. Each lane's dispatcher is shared by the whole process.
- `guarded` hands the first throwable in the failure's cause chain that its rule accepts to `HostServices.fatal`, on the thread that raised it, before rethrowing. The walk is bounded, so a cause cycle ends, and stops at a `CancellationException`: a job cancelled because a fatal error happened elsewhere is handed over where that error was thrown. A fatal error wrapped by reflection, a future or the loader is still found. `fatal` defaults to `endTheProcess`, which gives the error to the thread's uncaught-exception handler; on Android that reports the crash and ends the process. A fatal error therefore ends the process whether or not anyone is still waiting, and whatever catches it upstream no longer matters.
- `failingAsIo` (`UncaughtExceptionInterceptor`, `ExtensionImages.intercept`) and the preference listener catch in `FilePreferences` call `fatal` before rethrowing. They exist before any `HostServices`, so each takes `fatal` in its constructor with the same default; `UncaughtExceptionInterceptor` keeps the public no-argument constructor extensions call ([0056](0056-extension-binary-compatibility.md)). `extensionFailure` still rethrows a `VirtualMachineError`, so when `fatal` returns, which only tests do, the error is never turned into a source failure.
- An extension's load passes a rule that accepts nothing, so any failure while it loads, a fatal one included, stays that extension's load problem. Ending the process during a load is safe only once the load is recorded on disk and the next start can switch that extension off; without that, an extension that always fails this way would close the app on every start. Settings hooks keep the default rule.
- Extension work returns values; the host writes its own caches (listed series, chapters, anime and episodes, page addresses, a page's image address) only after the boundary returns, on the caller's side. Work whose caller stopped waiting has no caller side, so it changes nothing.
- Ordering a server's streams (`sortVideos`) and reading the source's headers run as one limited step per emission with the per-server limit; past it, the streams are sent unsorted with each video's own headers.
- A page's image address is looked up once per page address (`imageUrls`), and each request waits for it cancellably; no monitor is held around `getImageUrl`. The page's monitor covers only storing that address and building the request from it.
- `settings` and `change` hold the registry lock only to copy the extension's sources. The hooks then run one at a time under `settingsMutex` and each listing shares one `limitMs` budget; sources the budget did not reach are left out and reported once. A `change` gets its own `limitMs` before the listing that follows it ([0319](0319-extension-settings-writes.md)). A load or listing that drops a failure logs it as skipped; a `change` passes its failure to the caller, which reports it.

## Consequences

Amends 0060: the call lane and its timing moved onto `HostServices`, and the registry's own thread pool is the loads lane. Amends [0062](0062-extension-registry-loading.md): settings no longer run under the registry lock, so an edit that copied its sources just before the extension was turned off can still reach that source once, and no lookup waits for a hung settings screen. A fatal error raised after a time limit ends the process even though the caller already reported a timeout. Revisit the load rule once loads leave a record the next start can act on.

## Applies to

- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/ExtensionWork.kt`: `ExtensionWork`, `limited`, `guarded`, `fatalCause`, `endTheProcess`
- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/ExtensionKind.kt`: `HostServices.fatal`, `HostServices.calls`, `HostServices.loads`, `HostServices.work`, `HostServices.call`
- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/ExtensionCalls.kt`: `ExtensionCalls.calling`, `extensionFailure`
- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/ExtensionImages.kt`: `failingAsIo`, `ExtensionImages.intercept`
- `extension-host/src/main/kotlin/eu/kanade/tachiyomi/network/interceptor/HostInterceptors.kt`: `UncaughtExceptionInterceptor`
- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/FilePreferences.kt`: `FilePreferences`, `announce`
- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/ExtensionRegistry.kt`: `limited`, `load`, `settings`, `change`, `settingsMutex`, `settingsLocked`, `listSettings`, `SettingsBudget`
- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/MihonImages.kt`: `imageCall`, `imageUrls`, `remember`, `unresolvedPage`
- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/MihonSeriesSource.kt`: `listing`, `details`, `entries`, `pages`
- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/AniyomiSeriesSource.kt`: `listing`, `opened`, `listed`
- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/AniyomiStreams.kt`: `ordered`, `abandoning`

## Guarded by

- `extension-host/src/test/kotlin/com/theoriacodex/extensionhost/ExtensionWorkTest.kt`: `a fatal error raised after its caller stopped waiting still reaches the crash handler (ADR 0280)`, `a fatal error wrapped by reflection, a future or the loader is handed over, and the caller still sees the wrapper (ADR 0280)`, `an ordinary failure, or a cancellation caused by a fatal error elsewhere, is not handed over (ADR 0280)`, `a failure whose causes loop is still answered (ADR 0280)`
- `extension-host/src/test/kotlin/com/theoriacodex/extensionhost/ExtensionRegistrySettingsTest.kt`: `a failed change is left to its caller to report, and only a listing logs what it skipped (ADR 0280, 0319)`
- `extension-host/src/test/kotlin/com/theoriacodex/extensionhost/ExtensionRegistryWorkTest.kt`: `settings that hang share one limit and hold up no other extension work (ADR 0280)`, `a fatal error while an extension loads is never handed to the crash handler (ADR 0280)`
- `extension-host/src/test/kotlin/com/theoriacodex/extensionhost/AbandonedCacheWriteTest.kt`: `a call its caller gave up on changes nothing the source is handed later, and a later answer does (ADR 0280)`
- `extension-host/src/test/kotlin/com/theoriacodex/extensionhost/MihonImagesTest.kt`: `two requests for one page ask its image address once, and the one that stops waiting does not stop the other (ADR 0280)`
- `extension-host/src/test/kotlin/com/theoriacodex/extensionhost/AniyomiStreamsTest.kt`: `streams are sent within the server limit, unsorted, when the source's ordering hangs (ADR 0280)`
- `extension-host/src/test/kotlin/com/theoriacodex/extensionhost/ExtensionCallsTest.kt`: `only a virtual machine error escapes an extension, and every other throwable is its failure (ADR 0060, 0280)`
- `extension-host/src/test/kotlin/com/theoriacodex/extensionhost/AniyomiSeriesSourceTest.kt`: `a virtual machine error from a server's lookup is not taken for that server's failure (ADR 0060, 0280)`
- `extension-host/src/test/kotlin/com/theoriacodex/extensionhost/FilePreferencesTest.kt`: `aListenersVirtualMachineErrorIsNotReportedAsItsFailure_adr_0060_adr_0280`
- `extension-host/src/main/kotlin/eu/kanade/tachiyomi/network/interceptor/HostInterceptors.kt`: `constructor() : this(::endTheProcess)`
- Left to prose: that `endTheProcess` ends the process is Android's default handler's behaviour and needs a device; that each lane's dispatcher is shared by the whole process and that the page's monitor encloses no `getImageUrl` are read from the code; that an edit can reach a source turned off a moment earlier is an accepted race.
