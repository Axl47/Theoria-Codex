# 0125. Copies of a post on other sites are grouped in memory from hashes learned this session

Status: Accepted

## Context

A copy of a liked, saved or watched post on another site should count as liked, saved or watched.

## Decision

- `FileMirrorIndex` groups posts known this session that share a file hash or a picture hash; copies of copies form one group. A gallery is never grouped by picture (`Post.pictureToMatch`, ADR 0006): because groups chain, one cover repost would otherwise join every translation. A stored picture hash (`learnPictures`) arrives without its post, so it waits until the post is learned and is used only if that post is not a gallery. A post learned again as a gallery leaves the picture index; links it already made stay until it is forgotten. Feeds call `learn`; `BrowsingMetadataViewModel` teaches the stored library, watch history and stored picture hashes. Nothing is persisted.
- `FileCopyLookup.find` adds the post's file on the user's other sites by file hash, and keeps an answer only when its file hash equals the requested one, because some sites ignore the hash term and list unrelated posts.
- A stored post can lack hashes a listing has, so it stays open to a later listing that has them.
- `links` grows when two known posts are first found to be copies, so readers of `withCopies` re-read then.
- Posts the library and watch history teach (`learn(stored = true)`, `learnPictures`) stay for the session, including posts watched after it started. Listed posts are kept for the last `MAX_LISTED_POSTS` (4,000) listed; the oldest is forgotten with its hashes, so a group it linked keeps its other members, and listing it again links it again. Forgetting a linked post publishes a new `links` revision, as a new link does, so sets built from `withCopies` drop it.

## Consequences

Copy detection is only as good as what was stored this session or listed among the last 4,000 posts; a copy linked only through a forgotten listing is found again once that listing returns.

## Applies to

- `feed-kit/src/main/kotlin/com/theoriacodex/app/post/FileMirrorIndex.kt`: `FileMirrorIndex`, `learn`, `learnPictures`, `links`
- `media-kit/src/main/kotlin/com/theoriacodex/app/source/FileCopyLookup.kt`: `FileCopyLookup`, `find`

## Guarded by

- `feed-kit/src/test/kotlin/com/theoriacodex/app/post/FileMirrorIndexTest.kt`: `galleries that share a cover, and a single picture of that cover, are never copies of each other (ADR 0006, 0125)`, `a stored picture hash that arrives after its post links it, unless the post is a gallery (ADR 0125)`, `a listing learned as one picture and then as a gallery stops matching by its cover (ADR 0125)`, `listed posts past the cap are forgotten oldest first, with their hashes, while stored posts stay and their sets announce the change (ADR 0125)`
