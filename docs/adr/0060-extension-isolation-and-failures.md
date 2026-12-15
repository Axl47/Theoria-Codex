# 0060. Extension code runs off the caller's thread, and its failures become source failures without leaking detail

Status: Accepted

## Context

Extension code runs in the app's process with the app's permissions, is often invoked on the main thread, can block on the network, ignore cancellation, hang, or throw anything (including `NotImplementedError` stubs and `LinkageError` for missing host API). OkHttp reports only `IOException` to its caller and lets anything else end the process. Failure messages are the extension's own text and can hold addresses or titles.

## Decision

- `ExtensionCalls.calling` runs extension calls off the caller's thread, with a deadline of `CALL_LIMIT_MS` (120 s, OkHttp's whole-call timeout for one request); a call past it fails as TIMED_OUT. Failures are reported with the failure's own message, never its class name (screens would show it). A `SourceAdapterException` thrown by the adapter passes unchanged.
- Only the caller's own cancellation is rethrown. A `CancellationException` thrown by the extension (own timeout, cancelled future) is that extension's failure, or a waiting screen would stop with no error (`extensionFailure`, `attempt`, `calling`).
- After an extension has loaded, only `VirtualMachineError` ends the process (`endsTheProcess`); every other throwable, errors included, is the extension failing.
- `failingAsIo` turns anything thrown on an HTTP client thread into an `IOException`.
- `failure` returns the extension's own `error.message` inside the `SourceAdapterException`. Only `Error`s are also written to the `Diagnostics` log (`LinkageError` as "needs host API this module lacks", others as "failed"). An `HttpException` is NETWORK (never a missing key, because the app holds no key for extension sources) except 429, which is RATE_LIMITED, and 403, which is BLOCKED like a browser check ([0220](0220-followed-check-failure-list.md)); a socket timeout, OkHttp's whole-call timeout or a coroutine timeout is TIMED_OUT; other `IOException`s are NETWORK; `LinkageError` and other `Error`s are UNKNOWN; any other exception is PARSE.
- Extension work with a time limit runs in `HostServices.detached` on 32 threads beside, not out of, the 64 IO threads, so extractors blocked on dead servers cannot starve downloads and the database. 32 covers the largest measured fan-out (18 servers plus their list). `abandonAfter` gives work a wait for a worker and a run limit that starts when the work starts running, even when its caller resumes late, so an episode queued behind dead servers still gets its full run limits while a worker that never frees gives it up (streams wait at most `LIST_LIMIT_MS`, extension calls their own limit). Work past its limit, or whose caller stops waiting, is interrupted and then cancelled, and abandoned, never joined. `Interrupter` interrupts only threads of the work's own pool while they run that work, never a thread the extension switched to (such as Main), and clears the interrupt before the thread goes back to its pool; finished work interrupts nothing. Non-stream extension calls run on 32 threads of their own (`HostServices.calls`), beside the IO pool and `HostServices.detached`. Extension calls, and the page list an image re-asks for, measure their limit on `Dispatchers.Default` (`HostServices.call`) and stream lookups on their caller, never on the pool the work runs in, so a full pool cannot stop its own timeouts. Every path runs through one boundary that also hands fatal errors to the crash handler ([0280](0280-extension-work-boundary.md)).
- Loading runs extension code (names, languages, ids, factories, settings screens) on a daemon thread of `HostServices.loads` with `limitMs`; a hung thread is abandoned and the failure names what was running. While an extension loads, any failure, a virtual machine error included, marks only that extension broken, and the others still load.
- A missing host class or method surfaces as `LinkageError` and means the extension needs more host API than this module provides.

## Consequences

Loaded code cannot be sandboxed or unloaded; this contains failure, not malice. The Suppress annotations on broad catches are deliberate and tied to these rules.

## Applies to

- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/ExtensionCalls.kt`: `ExtensionCalls.calling`, `failure`, `endsTheProcess`, `extensionFailure`
- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/ExtensionImages.kt`: `failingAsIo`
- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/AniyomiStreams.kt`: `attempt`, `abandoning`
- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/ExtensionKind.kt`: `HostServices.detached`, `HostServices.calls`, `HostServices.call`, `HostServices.loads`
- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/AbandonedWork.kt`: `abandonAfter`, `Interrupter`
- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/ExtensionRegistry.kt`: `limited`
- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/ExtensionLoader.kt`: `createSources`
- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/AniyomiKind.kt`, `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/MihonKind.kt`: `hosted`

## Guarded by

- `extension-host/src/test/kotlin/com/theoriacodex/extensionhost/ExtensionCallsTest.kt`: `an extension call runs off the caller's thread (ADR 0060)`, `a failure keeps the extension's own message, never its class name, and an adapter's exception passes unchanged (ADR 0060)`, `only a virtual machine error escapes an extension, and every other throwable is its failure (ADR 0060, 0280)`, `only errors reach the diagnostics log, and a missing host class says so (ADR 0060)`, `time-limited extension work gets 32 threads of its own beside the IO pool (ADR 0060)`, `an extension call past its deadline is a timeout, its blocked thread is interrupted, and the caller does not wait for it (ADR 0060)`
- `extension-host/src/test/kotlin/com/theoriacodex/extensionhost/AbandonedWorkTest.kt`: `work that never gets a worker is given up after its wait, and a worker that ignores interrupts does not hold the caller (ADR 0060)`, `only the work's own workers are interrupted, and finished work interrupts nothing (ADR 0060)`, `the run limit counts from when the work starts, not from when the caller gets to wait (ADR 0060)`, `a late result that finished past the run limit while the caller stalled still times out (ADR 0060)`, `an on-time failure still propagates when the caller resumes past the run limit (ADR 0060)`
- `extension-host/src/test/kotlin/com/theoriacodex/extensionhost/ExtensionLoaderTest.kt`: `any throwable while an extension is created, a virtual machine error included, rejects only that extension (ADR 0060)`
- `extension-host/src/test/kotlin/com/theoriacodex/extensionhost/MihonSeriesSourceTest.kt`: `an extension's own cancellation is its failure, and the caller's passes through (ADR 0060)`, `failures map to the reasons built-in sources report (ADR 0060)`, `a source's filter list is asked like its other calls, so its failure is the source's (ADR 0060)`
- `extension-host/src/test/kotlin/com/theoriacodex/extensionhost/AniyomiSeriesSourceTest.kt`: `a server that ignores cancellation delays neither the answer nor a caller that stops waiting (ADR 0055, 0060)`, `a virtual machine error from a server's lookup is not taken for that server's failure (ADR 0060, 0280)`, `a dead server is interrupted at its limit, and an episode queued behind it still gets its own full limits (ADR 0055, 0060)`
- `extension-host/src/test/kotlin/com/theoriacodex/extensionhost/FilePreferencesTest.kt`: `aListenersVirtualMachineErrorIsNotReportedAsItsFailure_adr_0060_adr_0280`
- `extension-host/src/test/kotlin/com/theoriacodex/extensionhost/ExtensionRegistryTest.kt`: `an extension that hangs or fails is named and the others still load (ADR 0060)`, `a virtual machine error while an extension loads, thrown or wrapped, marks only that extension broken and the others still load (ADR 0060)`
- `extension-host/src/test/kotlin/eu/kanade/tachiyomi/network/interceptor/HostInterceptorsTest.kt`: `a non-IO exception later in the chain is wrapped in IOException (ADR 0060)`, `an IOException passes through as it is (ADR 0060)`
- Left to prose: the registry handing extensions `HostServices`' own 32-thread pool rather than the IO pool is not observable without exposing the registry's services; the loading thread being a daemon, 32 covering the largest measured fan-out, and a `LinkageError` meaning missing host API are rationale; the Suppress annotations on broad catches are tied to these rules by review.
