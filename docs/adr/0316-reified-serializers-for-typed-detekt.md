# 0316. Serializers are looked up with `serializer<T>()` so typed Detekt can resolve them

Status: Accepted

## Context

Detekt's typed tasks (`detektDebug`, `detektMain`) analyse source with the Kotlin Analysis API but run no compiler
plugins, so the `Foo.serializer()` that the kotlinx-serialization plugin generates does not exist for them. Every
such call was a compiler error, and so was everything typed from its result: 269 errors across seven modules,
where rules that need types (such as `UnnecessarySafeCall` and `SuspendFunSwallowedCancellation`) silently found
nothing. Detekt cannot load compiler plugins as of 2.0.0-alpha.8 (detekt/detekt#7531), and passing the plugin
with `-Xplugin` changes nothing.

## Decision

Code that Detekt analyses with types gets a plugin-generated serializer through kotlinx's reified
`serializer<Foo>()`, never `Foo.serializer()`, when `Foo` is declared in the same module. The reified function is
an ordinary library call that Detekt resolves, and the serialization plugin compiles it to the same direct
companion call. A serializer for a generic class takes its type arguments the same way
(`serializer<ProtoStore<E>>()` inside an inline function with a reified `E`). Classes from other modules resolve
from their compiled jars and need no change; `String.serializer()` and other built-ins are library functions.

## Consequences

Type-resolving rules now see stored-data codecs, and the typed Detekt tasks report zero compiler errors. A new
`Foo.serializer()` call on a same-module class brings the blind spot back without failing anything until the
check fails on a non-zero count. Revisit when Detekt runs compiler plugins.

## Applies to

- `core-data/src/main/kotlin/com/theoriacodex/data/storage/RecentSearchPayloadCodec.kt`: `RecentSearchPayloadCodec`
- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/RepoIndex.kt`: `RepoReader.protoStore`

## Guarded by

- Left to prose: the typed Detekt tasks report the count but do not fail on it; the gate that fails the check on
  a non-zero count belongs in `scripts/check.sh` beside `detekt_tasks` (#1142).
