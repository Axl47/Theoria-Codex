# 0006. One file or picture shown once: posts are deduplicated by ID, MD5 and a banded perceptual hash

Status: Accepted

## Context

Mixed-site feeds list the same file on several sites. Resizes, re-encodes and other sites' thumbnails of one image stayed within 4 bits of a 64-bit perceptual hash in the visual-similarity spike, and a booru child post often hashes like its parent.

## Decision

- `SAME_PICTURE_MAX_DISTANCE` is 4 bits. A match means "show once", never "delete".
- `PictureHashIndex` splits the 64 bits into five bands (13, 13, 13, 13, 12), one more than the allowed differing bits, so two hashes within distance 4 agree exactly on at least one band and only entries sharing a band are compared. Not thread-safe.
- `distinctByFile` keeps the first post per ID, per `contentHash` and per picture within the distance, checked in that order (ID, then MD5, then picture). A gallery (`Post.isGallery`: more than one page, or a length the listing does not name) is never folded by picture: translations of one gallery on nhentai and Hitomi share a cover, and folding them hid every language but one. Galleries still fold by ID and MD5, stay in the picture index, and single pictures within the distance still fold under a gallery's card. Because a gallery takes no picture match at all, it cannot reach another card through a third post's picture either. A post is remembered as it passes each check, so one rejected on a later check has still registered its ID, and a post rejected as a picture duplicate has also registered its MD5; a later post with that MD5 is then rejected too. `plusDistinctFiles` keeps already-shown posts even if they copy each other, and appends only incoming posts that are not copies of any shown or earlier incoming post.
- `Post.fileHash` is `contentHash` when reported, else an MD5 found in booru file, sample or thumbnail URLs, so stored and liked posts are recognized without storing a hash. Only the last two non-empty path segments of a URL are searched (file name first, then its folder), for a run of exactly 32 hex digits bounded by non-hex characters. Longer hex runs (SHA-1/SHA-256 names) and query strings do not count, and tokens earlier in the path, such as a signed link's `/get_file/1/<token>/123/123_720p.mp4/`, are skipped; there is no token-specific check, so a 32-hex token inside the last two segments would count.
- A source whose file addresses end in the file's MD5 but whose listing reports no hash sets `contentHash` from `fileHash` when it builds the post, because `distinctByFile` reads only `contentHash`. Rule34 Paheal does this. Danbooru and Gelbooru already set the hash from their API; Pixiv, nhentai, Hitomi, Iwara and the two video sites have no MD5 in their addresses.
- `ImageRef` separates the roles of its URLs. `videoVariants` are alternate full-video renditions of one item and never hold previews. `progressiveUrls` are lighter renditions of `url`, lightest first, shown before `url` and then replaced by it. `thumbnailUrl` is a small still of the item: it stands in for choosing a page and paints before an animated preview loads (ADR 0105), and is never shown as the item itself. `fallbackUrls` are equivalent copies of `url` (mirrors, other formats, other shards), tried only when `url` fails and never shown as a lighter step. `fileHash` searches `url`, then `fallbackUrls`, `progressiveUrls` and `thumbnailUrl`, original first, and skips `videoVariants`: renditions are re-encodes whose names carry no original MD5, so a match on one would be wrong rather than missing.
- `contentHash` is saved with the post (older posts lack it). `pictureHash` is computed by the app from the still preview and is null when the preview was not hashed in time or is too flat. `commentHint` and `originUrl` are live listing data. The stored post record never holds `commentHint`, `originUrl` or `pictureHash`; `FirstPageStore`'s cache keeps `commentHint` and `pictureHash`, and visual signatures (ADR 0017) keep `pictureHash` by post id.
- `keepingListingDataOf` keeps listing-only fields when a resolved or stored post replaces a listed one.
- `galleryLengthUnknown` marks a gallery listing that names neither pages nor count; both arrive with the post's lookup.
- In `Codex.kt`, tags with the same source and `groupIndex` (`CodexAutomaticTag`) are alternatives; separate groups are required.

## Consequences

Cross-site copies collapse without a server-side key. Raising the distance risks hiding distinct pictures; lowering it shows resized copies twice.

Keeping galleries out of picture folding shows one gallery listed on both nhentai and Hitomi as two cards, shows a gallery next to a single picture of its cover that came first, and no longer folds Pixiv multi-page works into one another. Fold records are recomputed on every load, so a first page cached under the old rule needs no migration: its hidden translations come back as cards at the next refresh, and New marks count a translation as new only when it is newer than the last post the search knew.

## Applies to

- `core-domain/src/main/kotlin/com/theoriacodex/domain/model/PictureHash.kt`: `SAME_PICTURE_MAX_DISTANCE`, `PictureHashIndex`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/model/Post.kt`: `Post.contentHash`, `Post.pictureHash`, `Post.fileHash`, `md5InUrlPath`, `ImageRef`, `VideoVariant`, `keepingListingDataOf`, `distinctByFile`, `plusDistinctFiles`, `galleryLengthUnknown`, `isGallery`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/model/Codex.kt`: `CodexAutomaticTag.groupIndex`
- `core-sources/src/main/kotlin/com/theoriacodex/sources/rule34/Rule34PahealSourceAdapter.kt`: `pahealPost`

## Guarded by

- `core-domain/src/test/kotlin/com/theoriacodex/domain/model/PictureHashTest.kt`: `pictures match at 4 differing bits and not at 5 (ADR 0006)`, `the banded index finds every hash within the allowed distance (ADR 0006)`, `the banded index never matches a hash beyond the distance (ADR 0006)`
- `core-domain/src/test/kotlin/com/theoriacodex/domain/model/DistinctByFileTest.kt`: `the first post for each file and each ID stays, in order (ADR 0006)`, `a post rejected as a copy still registers what it passed (ADR 0006)`, `already-shown copies stay and only new files are appended (ADR 0006)`, `a stored copy that replaces a listed post keeps the listing's data (ADR 0006)`, `a Paheal post whose hash comes from its file address folds into the same file on rule34 (ADR 0006)`, `galleries that share a cover never fold by picture, whatever their source (ADR 0006)`, `single pictures still fold by picture across sources and under a gallery's card (ADR 0006)`, `a gallery never folds through a picture that folded under another card (ADR 0006)`, `a cached page folded under the old rule gets its hidden translations back on the next refresh (ADR 0006)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/NewPostMarksTest.kt`: `a translation a fold used to hide counts as new only when newer than the last known post (ADR 0006)`
- `core-sources/src/test/kotlin/com/theoriacodex/sources/rule34/Rule34PahealSourceAdapterTest.kt`: `a picture's or video's md5 in its file address becomes the post's content hash (ADR 0006)`
- `core-domain/src/test/kotlin/com/theoriacodex/domain/model/FileHashTest.kt`: `booru file, sample and thumbnail URLs name the original's MD5 (ADR 0006)`, `a reported hash wins and the original file comes before lighter renditions (ADR 0006)`, `tokens that are not a bounded 32-digit path segment never count (ADR 0006)`, `only the file name and then its folder are searched (ADR 0006)`, `the original address is searched first, then its fallbacks, lighter renditions and thumbnail (ADR 0006)`, `a hash only in a video rendition's address is never taken (ADR 0006)`
- `core-data/src/test/kotlin/com/theoriacodex/data/storage/PostStorageRecordsTest.kt`: `the stored post record keeps the file hash and never the comment hint, origin or picture hash (ADR 0006)`, `a gallery of unknown length keeps its flag, and other records stay as they were (ADR 0006, 0038)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/media/PerceptualHashTest.kt`: `a solid or nearly solid picture has no hash (ADR 0006, 0075)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/PreviewPictureHasherTest.kt`: `a listing waits for its previews only as long as the budget, and the next listing has the late hashes (ADR 0006, 0111)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/PostMediaTest.kt`: `a page shows its renditions lightest first, then its url, tries copies only on failure and never shows its thumbnail (ADR 0006)`
- `core-sources/src/test/kotlin/com/theoriacodex/sources/nhentai/NhentaiGalleryParserTest.kt`: `a listing with no pages, cover or page count is a gallery of unknown length (ADR 0006, 0044)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/CodexLikesPolicyTest.kt`: `automatic tag groups require every group while accepting alternatives (ADR 0006, 0018)`
- Left to prose: the URL roles are guarded where the delivery plan orders a page's candidates, but how the Viewer swaps between those candidates (`feature-viewer`) is not; "show once, never delete" and `PictureHashIndex` not being thread-safe are rules for its callers; that the banded index compares only candidates sharing a band, and the band widths, are a cost property, while the matches it must and must not return are guarded both ways.
