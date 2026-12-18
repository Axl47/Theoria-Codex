# 0340. app-logic, core-domain and core-data import no platform or adapter types

Status: Accepted

## Context

`app-logic`, `core-domain` and `core-data` are plain JVM modules: their state reducers, contracts and stored formats
run in fast host tests and are shared by every screen and source. Gradle alone does not keep them that way. Lifecycle
and Room publish JVM artifacts, as does Coil 3, so one added dependency would compile, and a shared module that
imports a built-in adapter (`com.theoriacodex.sources`) would serve that source instead of what every source offers.

## Decision

- Main code in `app-logic`, `core-domain` and `core-data` imports nothing from `android`, `androidx.compose`,
  `androidx.lifecycle`, `androidx.room`, `androidx.media3`, `coil`, `coil3` or `com.theoriacodex.sources`.
- `PlatformFreeImportRule` reports such an import in Detekt; `config/detekt/detekt.yml` scopes it to the three
  modules' `src/main`. Other AndroidX packages, such as annotations and DataStore, stay allowed.
- Android-backed storage lives in `core-data-android`, and screens and players in the kits and features.

## Consequences

A type these modules need from the platform goes behind an interface they own, implemented in an Android module.
Adding a module to the platform-free set is one entry in the rule's `includes`.

## Applies to

- `detekt-rules/src/main/kotlin/com/theoriacodex/detekt/PlatformFreeImportRule.kt`: `PlatformFreeImportRule`, `ForbiddenImportRule`
- `config/detekt/detekt.yml`: `PlatformFreeImportRule`

## Guarded by

- `detekt-rules/src/test/kotlin/com/theoriacodex/detekt/PlatformFreeImportRuleTest.kt`: `an Android, Compose, lifecycle, Room, Media3, Coil or source adapter import is reported (ADR 0340)`, `domain, data, coroutine and other AndroidX imports are not reported (ADR 0340)`
- `config/detekt/detekt.yml`: `includes: ['**/app-logic/src/main/**', '**/core-domain/src/main/**', '**/core-data/src/main/**']`
