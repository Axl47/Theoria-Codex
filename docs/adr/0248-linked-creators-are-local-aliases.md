# 0248. Linked creators are local aliases

Status: Accepted

## Context

The same person posts under different profiles on different sources. Following and checking each profile
separately splits their posts across several pages, several Followed entries and several new-post counts. The
owner links profiles by hand; nothing is detected automatically and nothing is sent to a source, because follows
are local actions.

A follow already carries its own marks and check time, and 2A's check units are built from follows. Moving or
merging those records on link or unlink would lose or invent marks, so the link must sit beside the follows.

## Decision

`AppSettings.creatorAliases` holds ordered groups of two to eight profiles that each have an uploads query. A
profile is in at most one group and the first member is the primary. `normalizeCreatorAliases` is the only
place that repairs a list: it drops unusable profiles and groups, merges groups that share a profile, and drops a
later group whole when the union would pass the cap, so applying it twice changes nothing.

Linking and unlinking edit only that list. They never add, remove or change a follow, its marks or its check
time, so unlink separates the profiles exactly as they were. Following a group follows its missing members with
blank marks in one transaction; unfollowing removes every followed member and one Undo restores them together or
not at all. A group counts as followed only when every member is. Link and unlink offer no Undo.

A group opens one Creator page whose feed fetches one page from every supported member and interleaves them
round-robin by member order, merging by post id only. The cursor is a length-prefixed list of member keys and
tokens, so a member without a next page drops out of it. A member that fails while others succeed stays listed
as failed until the next refresh; if every attempted member fails the request fails as a single profile's would.
The page is named by the group key, which is the length-prefixed concatenation of the members' follow keys, and a
single profile keeps its plain query hash. A page shows Uploads only while it is merged.

Backups write version 7 only when aliases exist, so alias-free backups stay readable by older builds. The
reader rejects `creatorAliases` below version 7 and rejects a document whose group count normalization would
change. A restore appends imported groups after local ones and runs the same normalization.

## Consequences

Linking never touches check or mark data, so the Inbox can build a unit per group from the follows it already has.
A restore can leave an imported group unlinked when it would merge past the cap. Adding automatic detection later
only has to write this list.

## Applies to

- `core-data/src/main/kotlin/com/theoriacodex/data/repository/CreatorAliases.kt`: `normalizeCreatorAliases`, `creatorGroupKey`, `linked`, `unlinked`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/CreatorGroupFollows.kt`: `followMembers`, `linkCreators`, `unlinkCreator`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/ProfileBackupCodec.kt`: `PROFILE_BACKUP_VERSION`
- `app-logic/src/main/kotlin/com/theoriacodex/app/creator/MergedCreatorPaging.kt`: `loadMergedCreatorPage`, `mergeGroupPosts`

## Guarded by

- `core-data/src/test/kotlin/com/theoriacodex/data/repository/CreatorAliasesTest.kt`: `group keys cannot be forged by joining profile keys (ADR 0248)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/CreatorAliasesTest.kt`: `normalization holds its invariants and is idempotent for random input (ADR 0248)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/CreatorAliasesTest.kt`: `linking and unlinking never touch a follow record, and group follows start with blank marks (ADR 0248)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/CreatorAliasesTest.kt`: `a group follow at the cap fails whole (ADR 0248)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/CreatorAliasesTest.kt`: `aliases round trip a backup, an alias-free backup keeps its older version, and an older version refuses aliases (ADR 0248)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/CreatorAliasesTest.kt`: `restoring merges aliases with the local ones and is idempotent (ADR 0248)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/creator/MergedCreatorPagingTest.kt`: `every member contributes round robin and every post appears once across pages (ADR 0248)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/creator/MergedCreatorPagingTest.kt`: `a failing member is reported and dropped from the cursor while others continue (ADR 0248)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/creator/MergedCreatorPagingTest.kt`: `a replaced group's late page is dropped (ADR 0248)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/creator/LinkedCreatorsTest.kt`: `following a linked creator follows every member blank, and one tap unfollows all with one undo (ADR 0248)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/creator/LinkedCreatorsTest.kt`: `a partly followed group follows the rest on the next tap (ADR 0248)`
