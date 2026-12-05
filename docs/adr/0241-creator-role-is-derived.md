# 0241. A creator's role is derived, never stored

Status: Accepted

## Context

Booru sources attach the account that uploaded a post as its creator profile, while other sources attach the artist. Features that credit artists, such as Wrapped's top creator, must tell the two apart. Storing a role would change the bytes of every stored post, offline manifest, backup and followed creator, whose goldens pin them, and posts saved before the field existed would still read as artists.

## Decision

`CreatorProfile.role` is computed from fields every profile already stores: an uploads query using the booru `user:` metatag, or a profile URL on a booru account page, marks an uploader; anything else is an artist. No storage format carries a role, so old and new records agree.

## Consequences

A source that attaches an uploader must give it a `user:` uploads query or an account-page profile URL. A source that needs another uploader shape extends the derivation instead of adding a stored field.

## Applies to

- `core-domain/src/main/kotlin/com/theoriacodex/domain/model/Post.kt`: `CreatorProfile.role`, `CreatorRole`
- `app-logic/src/main/kotlin/com/theoriacodex/app/statistics/WrappedRecapTags.kt`: `wrappedTopCreator`

## Guarded by

- `core-sources/src/test/kotlin/com/theoriacodex/sources/gelbooru/GelbooruSourceAdapterTest.kt`: `search maps creator metadata and marks the account an uploader (ADR 0241)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/statistics/WrappedRecapTagsTest.kt`: `a Gelbooru uploader account never wins top creator, whether known by its user query or its account page (ADR 0241)`
