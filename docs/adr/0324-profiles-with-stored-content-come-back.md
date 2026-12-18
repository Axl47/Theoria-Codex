# 0324. A profile that still owns Codices or likes is recreated at startup, under the name its Likes Codex records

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

The same step gives a default profile that still has its default name the name its Likes Codex records. In use the
two agree: only the active profile can be renamed, and its Likes Codex is renamed with it. The app shows nothing
before startup finishes, so once this step has run, making the profile active, which renames its Likes Codex after
the profile, no longer replaces the recorded name with the default one. A bare "Likes" records no name, since a
restored like creates its Likes Codex under it.

## Consequences

No Codex, like or statistic is moved or rewritten; the person renames or deletes a recovered profile as any other.
What only the settings file held (favorite tags, hidden tags, follows, and any name no Likes Codex records) is still
lost. So is a name its Likes Codex holds with a number after it ("Likes (Art) 2", when another Codex already had
the name), the name of any profile but Main that was called "Main" in any case, whose Likes Codex is a bare "Likes",
and a name this step could not restore because it failed and activation renamed the Likes Codex first. A reset
on a version before this step lost Main's name at the next start and Alt's when it was next made active.

A default profile under its default name also takes a "Likes (name)" that reached its Likes Codex another way: a
restore that adds the Likes Codex of a default profile never made active, a name typed into the Likes Codex by
hand, or a crash between renaming the profile back to its default name and renaming its Likes Codex. Each gives
back a name the person used.

A profile whose deletion left a Codex behind would return instead of staying hidden. Restoring an older backup
keeps the recovered name, as a restore never renames a profile that exists.

A profile that kept only statistics stays hidden. Statistics are recorded for the active profile, and making a
profile active creates its Likes Codex, which cannot be deleted, so only a failure to create it leaves statistics
alone. Statistics alone are also not proof of a profile: those under `profile-main` with no Main profile are
legacy statistics that startup gives to the first profile (`claimOrphanedMainLegacyStatistics`).

## Guarded by

- `app/src/test/java/com/theoriacodex/app/di/StrandedProfileStartupTest.kt`: `profiles lost with a corrupt settings file come back with their Codices and likes (ADR 0324)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/StrandedProfilesTest.kt`: `recovered names never repeat and ignore a suffixed Likes name (ADR 0324)`
- `app/src/test/java/com/theoriacodex/app/di/StrandedProfileStartupTest.kt`: `renamed default profiles come back under the names their Likes Codices record (ADR 0324)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/StrandedProfilesTest.kt`: `a default profile under its default name takes the name its Likes Codex records (ADR 0324)`, `a name the settings hold is kept over a Likes Codex that disagrees (ADR 0324)`, `a generated name never repeats a recorded one, padded or later in order (ADR 0324)`

## Applies to

- `core-data/src/main/kotlin/com/theoriacodex/data/repository/StrandedProfiles.kt`: `reclaimStrandedProfiles`
- `app/src/main/java/com/theoriacodex/app/di/TheoriaAppContainer.kt`: `awaitDurableStores`
