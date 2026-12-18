# 0033. All saved data uses one kotlinx Json configuration that keeps Gson-era behaviour

Status: Accepted

## Context

Saved data was written by Gson before kotlinx.serialization replaced it. Older builds, backups and hand-edited files must keep loading, and older builds must read what the current one writes.

## Decision

- `DurableJson` is the shared configuration for files, Room payloads, exports, and fixed-shape network, asset and developer-copy JSON; there are four exceptions. (`core-stubs`, which only tests use, is not saved data and reads its bundled fixtures with its own `Json`.) Series backup memos are checked as JSON objects with plain `Json` (`storedMemo`), which was strict while `DurableJson` was lenient; both now accept the same text, so moving it onto `DurableJson` would change nothing. `DeviceExtensionChoices` reads and writes `extension_choices.json` with kotlinx's defaults and `ignoreUnknownKeys`, and moving it onto `DurableJson` would change the file it writes and what it accepts. `RepoReader` decodes extension repo indexes with its own `Json { ignoreUnknownKeys = true }`, because extension-host does not depend on core-data. A Smart Codex rule is read with its own strict `SmartRuleJson`, which refuses unknown keys, nulls on required fields and lenient text, because a rule this build did not write must stay unreadable rather than widen into a broader rule ([0257](0257-smart-codices-as-live-library-views.md)). Each flag preserves Gson behaviour:
  - `ignoreUnknownKeys`: newer files and retired fields are not rejected.
  - `encodeDefaults`: backup validation requires defaulted keys to be present, as Gson wrote them.
  - `explicitNulls = false`: Gson omits nulls, and some readers treat a present key as data.
  - `coerceInputValues`: a stored null on a defaulted field repairs to the default instead of resetting the store.
- Stored text must be strict JSON, so `isLenient` is off (#486). The reason first given for it, that Gson accepted quoted primitives such as "5" for an Int, was wrong: kotlinx accepts those anyway. What it really admitted was unquoted keys and strings and a bare number or boolean in a `String` field. Gson and kotlinx only ever wrote strict JSON, every golden file from shipped versions and every store and backup test pass without it, and the network payloads read with `DurableJson` (GitHub releases, Pixiv ugoira metadata) put only strings in `String` fields. Such text is now malformed like any other, so a store file holding it is set aside.
- `decodeEachOrSkip` drops list elements whose decoding throws `SerializationException`, so one malformed entry never hides well-formed neighbours; any other exception propagates.
- `storedVersion` reads a top-level integer version without decoding the rest, so the DataStore-backed stores refuse a newer build's file whatever its shape.

## Consequences

Changing a flag changes how every stored file loads; the golden-file tests pin the effect.

## Applies to

- `core-data/src/main/kotlin/com/theoriacodex/data/storage/DurableJson.kt`: `DurableJson`, `decodeEachOrSkip`, `storedVersion`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/SmartCodexRuleCodec.kt`: `SmartRuleJson`

## Guarded by

- `core-data/src/test/kotlin/com/theoriacodex/data/repository/DataStoreGoldenTest.kt`: `settings null on a defaulted boolean repairs to the default (ADR 0033, 0034)`, `settings unknown and retired keys are ignored (ADR 0033)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/BackupGoldenTest.kt`: `a backup written now is the document the Gson codec wrote (ADR 0024, 0033)`
- `detekt-rules/src/test/kotlin/com/theoriacodex/detekt/StoredJsonUsesDurableJsonRuleTest.kt`: `building or calling kotlinx's Json in an expression is reported (ADR 0033)`, `Json as a type, inside a string, or a different Json is not reported (ADR 0033)`, `a suppression on one declaration excuses only that declaration (ADR 0033)`
- `detekt-rules/src/test/kotlin/com/theoriacodex/detekt/TheoriaRuleSetProviderTest.kt`: `the Theoria rule set runs every Theoria rule once (ADR 0002, 0032, 0033, 0316)`
- `config/detekt/detekt.yml`: `StoredJsonUsesDurableJsonRule: active: true excludes: ['**/DurableJson.kt', '**/core-sources/src/**', '**/core-stubs/src/**', '**/extension-host/src/**', '**/app/src/releaseAcceptance/**']`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/ReadingPositionRepositoryTest.kt`: `malformed entries do not discard valid positions (ADR 0021, 0033)`
- `core-data/src/test/kotlin/com/theoriacodex/data/storage/DurableJsonTest.kt`: `a record check that fails while decoding a list element is not skipped (ADR 0033)`, `stored text that is not strict JSON is refused (ADR 0033)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/DataStoreOpenFailureTest.kt`: `a store a newer build wrote fails to open, keeps its file, and opens on retry once readable (ADR 0021, 0032, 0033)`
- Left to prose: the Detekt rule `StoredJsonUsesDurableJsonRule` reports `Json(DurableJson) { }` as well, because a derived configuration can override any flag, so a format that needs other flags is a new decision in this record; `storedMemo`, `DeviceExtensionChoices`' `json` and `SmartRuleJson` are each excused by a suppression on that one declaration. The rule sees what Detekt analyses, main sources and Android modules' debug sources, so test, test-fixture and instrumented-test code may build its own `Json` to inspect output; `app/src/releaseAcceptance` is excluded for the same reason, since its release acceptance checks parse written files into JSON trees to compare them and store nothing; it resolves `Json` through imports alone, so it misses a typealias of `Json`, a `Json` instance handed in from code it does not see, and Java sources; it covers every module except `:core-stubs` (test fixtures), `:core-sources` and `:extension-host`, the last two of which parse provider and extension-repository formats with their own `Json` instances, so whether those instances follow this record is unguarded.
