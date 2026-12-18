# 0012. The Room database upgrades only through explicit, tested migrations

Status: Accepted

## Context

The library database holds the user's likes, Codex collections and series progress, and has gone through many schema versions. Installed users must reach the latest schema from any schema still in the support window without losing data, and a database that cannot open must be reported rather than silently reset.

## Decision

- `TheoriaRoomDatabase` never opts into destructive fallback. Every schema bump adds a migration and a test for it.
- `openProfileLibrary` opens the database and runs pending migrations before ordinary routes or a developer import admit writes, so a database that cannot open fails at startup, where it is reported.
- The upgrade journey test opens the production factory instead of passing individual migrations to the helper, which proves the whole installed-user path is registered and Room accepts the final schema. The journey starts from schema 25, the oldest schema a registered migration starts from and the one every release from v2.0.0 to v2.3.0 shipped, and a library older than schema 25 is refused and left intact rather than wiped.

## Consequences

Upgrades are safe but each schema change costs a migration and test. Migrations stay until the schemas they upgrade from are out of the support window; removing one turns a library that old into the "Saved data could not be opened safely" screen, never a wipe.

## Applies to

- `core-data-android/src/main/java/com/theoriacodex/data/android/room/TheoriaRoomDatabase.java`: `TheoriaRoomDatabase`, `MIGRATIONS`, `create`
- `core-data-android/src/main/kotlin/com/theoriacodex/data/android/room/ProfileLibraryReadiness.kt`: `openProfileLibrary`
- `core-data-android/src/sharedTest/kotlin/com/theoriacodex/data/android/room/RoomUpgradeScenario.kt`: `RoomUpgradeScenario`

## Guarded by

- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomUpgradeJourneyTest.kt`: `registered migrations step one version at a time from 25 to the version a new library is created at, each with a scenario (ADR 0012)`, `a library older than schema 25 is refused and left intact (ADR 0012)`, `a library from a newer schema is refused and left intact (ADR 0012)`, `oldest saved library survives the entire registered upgrade and two reopens (ADR 0012)`
- Left to prose: that `openProfileLibrary` runs before ordinary routes or the developer import admit writes is call order inside `TheoriaAppContainer` and `DeveloperCopyActivity`; no host test in this module builds either, and a rule over statement order is the brittle kind, so it is unguarded. Room opens lazily anyway, so a misordered call fails late and never wipes. The registry test requires a scenario for every migration step, not that the scenario asserts what its migration does; the shared scenarios also run on an emulator, where only device validation sees them. When a migration may go is a support-window judgement.
