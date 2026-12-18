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

The same step gives a default profile that still has its default name the name its Likes Codex records. A bare
"Likes" records no name, since a restored like creates its Likes Codex under it. For the record to stay true,
renaming a profile renames its existing Likes Codex first and the settings second (`renameProfileAndLikes`): a
crash between them finishes a rename away from the default name at the next start; after any other rename,
activation renames the Likes Codex back and the old name stays in both. Both writes finish even when the screen that asked goes away, and a settings
write that fails puts the Likes Codex name back. Nothing else overwrites a record: a like only creates a missing
Likes Codex, and making a default profile under its default name active leaves a Likes Codex that records a name
as it is, even when this step failed. Making any other profile active, or a default one whose Likes Codex records
no name ("Likes 2"), still renames its Likes Codex after it; that runs when the active profile changes, never
because a name did, so it cannot race a rename.

## Consequences

No Codex, like or statistic is moved or rewritten; the person renames or deletes a recovered profile as any other.
What only the settings file held (favorite tags, hidden tags, follows, and any name no Likes Codex records) is still
lost. So is a name its Likes Codex holds with a number after it ("Likes (Art) 2", when another Codex already had
the name), and the name of any profile but Main that was called "Main" in any case, whose Likes Codex is a bare
"Likes". A reset on a version before this step lost Main's name at the next start and Alt's when it was next made
active.

A default profile under its default name also takes a "Likes (name)" that reached its Likes Codex another way: a
restore that adds the Likes Codex of a default profile never made active, or a name typed into the Likes Codex by
hand. Each gives back a name the person used.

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
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/ProfileRenamesTest.kt`: `a rename that stops before settings are written finishes at the next start (ADR 0324)`, `a rename back to the default name that stops halfway keeps the old name (ADR 0324)`, `a settings write that fails puts the Likes Codex name back (ADR 0324)`, `a settings write that changes nothing puts the Likes Codex name back (ADR 0324)`, `leaving the screen mid-rename still writes the settings (ADR 0324)`, `renaming a profile renames its Likes Codex and creates none (ADR 0324)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/LikesCodexSyncServiceTest.kt`: `activating a default profile under its default name keeps the name its Likes Codex records (ADR 0324)`, `activating a renamed profile brings its Likes Codex in line (ADR 0324)`
- `core-data/src/testFixtures/kotlin/com/theoriacodex/data/repository/LibraryRepositoryContract.kt`: `liking never renames an existing Likes Codex (ADR 0324)`
- `app/src/test/java/com/theoriacodex/app/ui/routes/ActiveProfileCoordinationEffectTest.kt`: `a profile rename leaves the Likes Codex to the rename itself (ADR 0324)`

## Applies to

- `core-data/src/main/kotlin/com/theoriacodex/data/repository/StrandedProfiles.kt`: `reclaimStrandedProfiles`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/ProfileRenames.kt`: `renameProfileAndLikes`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/LikesCodexSyncService.kt`: `ensureProfileCodex`
- `app/src/main/java/com/theoriacodex/app/ui/routes/DestinationStateBoundaries.kt`: `ActiveProfileCoordinationEffect`
- `core-data-android/src/main/kotlin/com/theoriacodex/data/android/room/RoomCodexLikesRepository.kt`: `toggleLikeAndSyncSystemCodex`
- `app/src/main/java/com/theoriacodex/app/di/TheoriaAppContainer.kt`: `awaitDurableStores`
