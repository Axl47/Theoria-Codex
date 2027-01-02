# 0251. Linked creators are local aliases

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

Linking and unlinking edit only that list, so linking an unfollowed profile into a followed creator leaves it
unfollowed until Follow is tapped. They never add, remove or change a follow, its marks or its check
time, so unlink separates the profiles exactly as they were. Linking a 101st group is refused rather than
dropped. Following a group follows its missing members with blank marks, and unfollowing removes every followed
member; each runs inside one settings update that also resolves the group, so a link edited meanwhile cannot split
it. One Undo restores the removed members together or not at all, and its anchor names the group, whichever member
was tapped. A group counts as followed only when every member is. Link and unlink offer no Undo.

A group opens one Creator page whose feed fetches one page from every supported member and orders them by date
([0327](0327-linked-creator-feed-in-date-order.md)), merging by post id only: a mirror of the same file on two
sources stays visible in both, so each member's own New count can clear. The cursor is a length-prefixed list of member keys and
tokens, so a member without a next page drops out of it. A member that fails while others succeed stays listed
as failed until the next refresh; if every attempted member fails the request fails as a single profile's would,
carrying every member as failed. A page that loaded nothing while a member failed shows a retry tile, not an empty
state. When the set of supported members changes, the page replaces its request once. A retry that recovers a
member clears that member's failure. Each loaded post keeps the members whose pages supplied it (`suppliers`, kept
across pages and replaced once a refresh succeeds), and a post shown on the page is recorded as seen only for those members' follows,
so two linked profiles on one source do not fill each other's seen marks.
The page is named by the group key, which is the length-prefixed concatenation of the members' follow keys, and a
single profile keeps its plain query hash. A page shows Uploads only while it is merged.

Backups write version 7 only when aliases exist, so alias-free backups stay readable by older builds. The
reader rejects `creatorAliases` below version 7, even when null, and rejects a document that normalization would
change, such as a repeated or unsupported profile, a missing uploads query or a single-member group. A restore appends imported groups after local ones and runs the same normalization.
Each member keeps its own quiet-time baseline (ADR 0250), which linking never touches, so a group that is Skipped through one member still notifies when another, quiet member posts for the first time after 60 days.

## Consequences

Linking never touches check or mark data, so the Inbox can build a unit per group from the follows it already has.
A restore can leave an imported group unlinked when it would merge past the cap. Adding automatic detection later
only has to write this list.

## Applies to

- `core-data/src/main/kotlin/com/theoriacodex/data/repository/CreatorAliases.kt`: `normalizeCreatorAliases`, `creatorGroupKey`, `linked`, `unlinked`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/CreatorGroupFollows.kt`: `toggleFollow`, `unfollowGroup`, `linkCreators`, `unlinkCreator`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/ProfileBackupCodec.kt`: `PROFILE_BACKUP_VERSION`
- `app-logic/src/main/kotlin/com/theoriacodex/app/creator/MergedCreatorPaging.kt`: `loadMergedCreatorPage`, `mergeGroupPosts`

## Guarded by

- `core-data/src/test/kotlin/com/theoriacodex/data/checks/QuietMemberComebackTest.kt`: `a quiet linked member's first post after sixty days notifies though the group is Skipped (ADR 0250, 0251)`, `linking an already Skipped creator with a quiet one still lets the quiet one's first post notify (ADR 0250, 0251)`, `a linked quiet member from before the update, in a Skipped group, notifies as a comeback on its first post after sixty days of its stored check (ADR 0250, 0251)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/CreatorAliasesTest.kt`: `group keys cannot be forged by joining profile keys (ADR 0251)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/CreatorAliasesTest.kt`: `normalization holds its invariants and is idempotent for random input (ADR 0251)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/CreatorAliasesTest.kt`: `linking and unlinking never touch a follow record, and group follows start with blank marks (ADR 0251)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/CreatorAliasesTest.kt`: `a group follow at the cap fails whole (ADR 0251)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/CreatorAliasesTest.kt`: `aliases round trip a backup, an alias-free backup keeps its older version, and an older version refuses aliases (ADR 0251)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/CreatorAliasesTest.kt`: `a backup whose alias list would need repair is refused whole, never silently fixed (ADR 0251)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/CreatorAliasesTest.kt`: `a 101st group is refused instead of being dropped (ADR 0251)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/CreatorAliasesTest.kt`: `restoring merges aliases with the local ones and is idempotent (ADR 0251)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/creator/MergedCreatorPagingTest.kt`: `every member contributes round robin and every post appears once across pages (ADR 0251)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/creator/MergedCreatorPagingTest.kt`: `every loaded post names the members that supplied it, across pages, refreshes, cancels and failures (ADR 0251)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/CreatorFollowsRepositoryTest.kt`: `a linked group's page records a shown post only for the members that supplied it (ADR 0251)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/creator/MergedCreatorPagingTest.kt`: `a failing member is reported and dropped from the cursor while others continue (ADR 0251)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/creator/MergedCreatorPagingTest.kt`: `a replaced group's late page is dropped (ADR 0251)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/creator/LinkedCreatorsTest.kt`: `following a linked creator follows every member blank, and one tap unfollows all with one undo (ADR 0251)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/creator/MergedCreatorPagingTest.kt`: `a total failure names every member so the page can show what could not load (ADR 0251)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/creator/MergedCreatorPagingTest.kt`: `a failed page names only the members still paging, and a malformed token is refused plainly (ADR 0251)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/creator/MergedCreatorPagingTest.kt`: `a retry that recovers a member clears its failure and keeps the ones left behind (ADR 0251)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/creator/MergedCreatorPagingTest.kt`: `a total failure blames sign-in whichever member comes first (ADR 0251)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/creator/CreatorProfileViewModelTest.kt`: `a source change during a linked refresh replaces that refresh (ADR 0251)`
- `app/src/test/java/com/theoriacodex/app/checks/AnnouncePassTest.kt`: `linking two followed creators changes nothing else yet leaves one unit, one alert and one notification naming the creator once (ADR 0251)`
- `app/src/test/java/com/theoriacodex/app/checks/AnnouncePassTest.kt`: `a linked creator the owner ignored is one Skipped entry naming it once (ADR 0251)`
- `app/src/test/java/com/theoriacodex/app/checks/AnnouncePassTest.kt`: `an ignored linked creator shows only a title under the app lock (ADR 0251)`
- `core-data/src/test/kotlin/com/theoriacodex/data/checks/UnitsTest.kt`: `marking one member's posts seen moves a linked creator's witness and its one unit stays one (ADR 0251)`
- `core-data/src/test/kotlin/com/theoriacodex/data/checks/UnitsTest.kt`: `a linked unit is titled after the alias primary even when only a later member is followed (ADR 0251)`
- `core-data/src/test/kotlin/com/theoriacodex/data/checks/UnitsTest.kt`: `syncing a changed member set restarts the alert so unlinking cannot revive an old count (ADR 0251)`
- `core-data/src/test/kotlin/com/theoriacodex/data/checks/UnitsTest.kt`: `syncing placeholder series and search units keeps their ignored state (ADR 0251)`
- `core-data/src/test/kotlin/com/theoriacodex/data/checks/UnitsTest.kt`: `a sync reads its units only after an announcement pass in flight has finished (ADR 0251)`
- `app/src/test/java/com/theoriacodex/app/checks/LiveUnitsSyncKeyTest.kt`: `following a non-head member of a linked creator changes the sync key though the unit id stays (ADR 0251)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/FollowedCodexFiltersTest.kt`: `a linked creator is one author option that selects every member (ADR 0251)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/creator/LinkedCreatorsTest.kt`: `undo anchors name the group, whichever member is tapped (ADR 0251)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/creator/LinkedCreatorsTest.kt`: `a group follow that would pass the limit follows nobody (ADR 0251)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/creator/CreatorProfileViewModelTest.kt`: `a linked page reloads once when its supported members change (ADR 0251)`
- `app/src/test/java/com/theoriacodex/app/ui/SearchOmniboxCommandsTest.kt`: `a linked pair is one candidate and one recent, resolved before the limit (ADR 0251)`
- `app/src/test/java/com/theoriacodex/app/ui/SearchOmniboxCommandsTest.kt`: `seen marks reach only the followed members that are rendered (ADR 0251)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/creator/LinkedCreatorsTest.kt`: `a partly followed group follows the rest on the next tap (ADR 0251)`
