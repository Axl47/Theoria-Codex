# 0335. Each DataStore owns its job and closes itself, and a reopen waits for the file's last store to let go

Status: Accepted

## Context

DataStore allows one active store per file and releases that claim from a completion handler on its scope's job,
which can trail `cancel()` while a write is in flight; a reopen in that window threw "There are multiple
DataStores active for the same file" (#370). [0032](0032-datastore-open-and-recovery.md) kept the rule by
convention: open stores in a helper scope and wait for its completion handlers when closing it. The helper
accepted any scope, including one that hosts other work or the caller's own, where closing cancelled the caller
and then waited out its timeout.

## Decision

- `openDecodedJsonDataStore` gives every store its own `SupervisorJob`, a child of the passed scope's job, and
  otherwise keeps the passed scope's context, so DataStore still runs on the caller's dispatcher (IO in the app, a
  test scheduler in host tests). Cancelling the passed scope still ends the store, but nothing else runs in the
  store's job. A store keeps its parent from completing until it is closed, so a structured scope such as
  `coroutineScope { }` or `runTest`'s own must close what it opened.
- `AsynchronousStore.close()` cancels that job and waits, on IO and under `NonCancellable`, for a completion
  handler registered on it when the store is built, after DataStore registered its release. Handlers run in
  registration order, so it fires after DataStore's release and after every write the store started has finished.
  The wait is bounded at `DATASTORE_CLOSE_TIMEOUT` and a timeout is an `IllegalStateException` naming the file.
  Closing again returns at once, and closing from the scope the store was opened in cancels only the store. An
  open, read or write after closing, or an open or write the close cuts short, fails with "is closed" (an
  `IllegalStateException`, recorded as `FAILED` when a close cuts an open short) when its caller is still active,
  instead of passing DataStore's cancellation to a caller nobody cancelled. A caller that is already cancelled gets
  its own cancellation, so work a closing screen or view model cancelled stays quiet.
- `FileLeases` holds, per absolute normalized path, the store that currently holds the file. A store takes the slot at
  its first open, under its open lock, just before DataStore claims the file, so a store that was built and never
  opened holds nothing. While another store holds the slot, the opener waits on IO until that store's close signal
  fires, which is after DataStore released the file, then takes the slot itself; the slot frees from the same signal.
  Every read and write opens first (`JsonDataStore.awaitReady`, which `update` also goes through), and the wait is
  bounded at `DATASTORE_CLOSE_TIMEOUT`: past it the open fails with "still held by an earlier store", recorded as
  `FAILED` like any other open failure, which Retry repeats. Whether the slot was won is settled outside the bounded
  wait, and an open that ends any other way (timed out, cancelled, or its store closed while it waited, which fails
  with "is closed" at once) leaves the slot as it found it, so it blocks nobody. A reopen therefore needs nothing from
  its caller; `close()`'s own wait matters only to code that reads, copies or deletes the file itself after it
  returns.
- The path is normalized but not resolved through symlinks, as `AtomicJsonFileStore` names its files, so it works
  before the file exists; every store reaches its file by one spelled path.
- `DataStoreStatisticsRepository.close` first flushes its write-behind cell, so revisions still waiting for their
  timed write are written before the store closes, and the timed write that comes later finds nothing to write.
  Only a direct `close()` flushes: a store ended by cancelling its scope (`withDataStoreScope`, or its parent) skips
  the cell, so such a caller runs `WriteBehind.flushAll` first. Either way, writers stop before the close; a
  revision recorded after the flush is acknowledged and then lost. Nothing shipped closes this store.
- A write in flight when its store closes keeps the meaning it had under the helpers: it lands whole, since
  DataStore replaces the file through a temporary one, or its caller gets the failure. No shipped code closes a
  store: the app's stores live under the application scope for the whole process.

## Consequences

Two stores held open on one file at once fail after the bound instead of at once. If DataStore ever registered
its release later than at construction, `close()` could return before the file is free;
`DataStore lets go of a file before completion handlers registered after the store was built run` fails if it
does.

## Applies to

- `core-data/src/main/kotlin/com/theoriacodex/data/repository/StatisticsRepositories.kt`: `DataStoreStatisticsRepository`
- `core-data/src/main/kotlin/com/theoriacodex/data/storage/DataStoreStorage.kt`: `AsynchronousStore`,
  `JsonDataStore.awaitReady`, `JsonDataStore.update`, `JsonDataStore.close`, `openDecodedJsonDataStore`,
  `FileLeases`, `DATASTORE_CLOSE_TIMEOUT`

## Guarded by

- `core-data/src/test/kotlin/com/theoriacodex/data/storage/DataStoreLeaseTest.kt`: `a reopen while the last store is still releasing waits for it and then reads what it wrote (ADR 0335)`, `a reopen at any moment of the last store's close never collides and keeps every write it acknowledged (ADR 0335)`, `a reopen fails with a clear error when the last store on its file never closes (ADR 0335)`, `a store that was built but never opened does not hold its file (ADR 0335)`, `a store whose open gave up waiting or was cancelled does not hold its file for the stores after it (ADR 0335)`, `closing a store twice is harmless, opening or using it after fails clearly, and the file reopens with its value (ADR 0335)`, `a caller cancelled before it reaches a closed store gets its own cancellation, not "is closed" (ADR 0335)`, `a store closed while its open waits fails to open with a clear error instead of its caller's cancellation (ADR 0335)`, `closing a store from the scope it was opened in neither hangs nor cancels that scope (ADR 0335)`, `closing a store whose write never ends fails instead of hanging (ADR 0335)`, `DataStore lets go of a file before completion handlers registered after the store was built run (ADR 0335)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/StatisticsWriteBehindTest.kt`: `closing a statistics store writes the revisions still waiting and leaves its scheduled write nothing to do (ADR 0335)`
- Left to prose: that the path is spelled one way for every store of a file; a store reached through a symlink would skip the wait and meet DataStore's own error instead.
