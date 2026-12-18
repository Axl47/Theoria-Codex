# 0316. Serializers are looked up with `serializer<T>()` so typed Detekt can resolve them

Status: Accepted

## Context

Detekt's typed tasks (`detektDebug`, `detektMain`) analyse source with the Kotlin Analysis API but run no compiler
plugins, so the `Foo.serializer()` that the kotlinx-serialization plugin generates does not exist for them. Every
such call was a compiler error, and so was everything typed from its result: 269 errors across seven modules, where
rules that need types (such as `UnnecessarySafeCall` and `SuspendFunSwallowedCancellation`) silently found nothing.
Detekt cannot load compiler plugins, neither the pinned 2.0.0-alpha.6 nor alpha.8 (detekt/detekt#7531), and passing
the plugin with `-Xplugin` changes nothing.

## Decision

Production code gets a plugin-generated serializer through kotlinx's reified `serializer<Foo>()`, never
`Foo.serializer()`. The reified function is an ordinary library call that Detekt resolves, and the serialization
plugin compiles it to the same direct companion call. A serializer for a generic class takes its type arguments
the same way (`serializer<ProtoStore<E>>()` inside an inline function with a reified `E`). Only a class from
another module would resolve in the old form, from its compiled jar, but one rule is easier to follow than one
that depends on where the class lives, and moving a record between modules then changes nothing.
`String.serializer()` and other built-ins are library functions and stay as they are. kotlinx's reified helpers,
such as `decodeFromString<Foo>()`, resolve the same way and are equally fine.

## Consequences

Type-resolving rules now see stored-data codecs, and the typed Detekt tasks report zero compiler errors.
`ResolvedForDetektRule` reports every error typed Detekt meets, so a new `Foo.serializer()` call on a same-module
class, or any other code Detekt cannot resolve, fails the check at that line. That includes code that compiles but
that Detekt's bundled Kotlin cannot read, such as a newer language feature or another compiler plugin: upgrade
Detekt or rewrite the code, never suppress the rule. A call on a class from another module resolves from that
module's jar and is left to this record. The reified form also compiles for a class that is not `@Serializable`,
where `Foo.serializer()` would not, and fails at run time instead; several readers catch that failure as unreadable
data, so a lost annotation needs a round-trip test to notice. Revisit when Detekt runs compiler plugins.

## Applies to

- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/RepoIndex.kt`: `RepoReader.protoStore`
- `detekt-rules/src/main/kotlin/com/theoriacodex/detekt/ResolvedForDetektRule.kt`: `ResolvedForDetektRule`

## Guarded by

- `detekt-rules/src/test/kotlin/com/theoriacodex/detekt/ResolvedForDetektRuleTest.kt`: `an unresolved call is reported at its line (ADR 0316)`, `code that resolves is not reported, warnings included (ADR 0316)`
- `detekt-rules/src/test/kotlin/com/theoriacodex/detekt/TheoriaRuleSetProviderTest.kt`: `the Theoria rule set runs every Theoria rule once (ADR 0002, 0032, 0033, 0316)`
- `config/detekt/detekt.yml`: `ResolvedForDetektRule: active: true`
- Left to prose: a call on another module's class resolves from its jar, so only this record keeps it reified.
