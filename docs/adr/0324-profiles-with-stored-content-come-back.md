# 0324. A profile that still owns Codices or likes is recreated at startup

Status: Accepted

## Context

Profiles live only in the settings file; Codices and likes live in the database and name their profile. When a
corrupt settings file is set aside, startup continues on the defaults, so every added profile vanishes while
its Codices and likes stay: no screen shows them, and a backup refuses to encode a Codex with no profile, so
export fails until an older backup is restored.

## Decision

Once pending restores and profile deletions have finished, startup adds back every profile that a stored Codex
or like names and the settings do not hold, under its old id, named after its Likes Codex ("Likes (name)") or
else "Recovered profile". Its statistics, keyed by that id, show again. The step runs on every start, not only
after a recovery, so an install that lost its settings on an earlier version is repaired too. It costs two
small queries, and a failure is reported rather than blocking startup.

## Consequences

Nothing is moved or rewritten; the person renames or deletes the recovered profile as any other. What only the
settings file held (favorite tags, hidden tags, follows, and any name no Likes Codex records) is still lost. A
profile whose deletion left a Codex behind would return instead of staying hidden. Restoring an older backup
keeps the recovered name, as a restore never renames a profile that exists.

## Guarded by

- `app/src/test/java/com/theoriacodex/app/di/StrandedProfileStartupTest.kt`: `profiles lost with a corrupt settings file come back with their Codices and likes (ADR 0324)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/StrandedProfilesTest.kt`: `recovered names never repeat and ignore a suffixed Likes name (ADR 0324)`

## Applies to

- `core-data/src/main/kotlin/com/theoriacodex/data/repository/StrandedProfiles.kt`: `reclaimStrandedProfiles`
- `app/src/main/java/com/theoriacodex/app/di/TheoriaAppContainer.kt`: `awaitDurableStores`
