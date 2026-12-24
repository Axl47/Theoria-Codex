# 0105. Feed cards load the preview first, step up only to a downscaled rendition, and expiring media links are refreshed

Status: Accepted

## Context

Feed cards render at most half the screen wide, many cards autoplay at once, and remote animated images must download completely before their first frame. Downloading originals just to downsample wastes data and bandwidth.

## Decision

- `previewMediaDeliveryPlan` paints the poster first and swaps to the animation once it is ready; the card asks for both at once ([0352](0352-feed-animations-start-sooner.md)). When the card's preview is itself the animation and its ref names a still thumbnail (`ImageRef.thumbnailUrl`), the thumbnail is the poster and the preview becomes the animation upgrade (`stillPosterOrNull`), with no still quality upgrades in between; a saved copy still plays at once. Stored posts keep that thumbnail (`PostStorageRecord.previewThumbnailUrl`). The Viewer's loading preview uses the same thumbnail (`viewerLoadingPreviewLocation`), and so does every reader that needs one still of a post, through `postStillImageCandidate`: the picture hash, the picture tagger, the host reachability check and the For You verdict log. Screens that draw a post's preview as a still (the action sheet, the Viewer's accent colour, post strip and page overview, download tiles, statistics thumbnails, a Codex cover's cached pointer) read `stillPreview`. None downloads a whole animation for one frame. Hitomi's animated covers carry their card thumbnail that way, and media recovery rebuilds it on the refreshed thumbnail server, so they keep the post's shape (`full` and `media` unchanged) and its lookups. Quality upgrades stop at the largest downscaled rendition (Gelbooru sample, Pixiv large); originals stay failure fallbacks left to the Viewer: a card tries one only when every earlier candidate failed. An original with no lighter rendition is the step up only when the post says it is small (`FEED_SMALL_ORIGINAL_MAX_EDGE_PX`, 1280), which is when boorus skip generating a sample. `feedOriginalLocations` lists originals that have a smaller rendition so they never count as quality upgrades.
- `animatedImageLocations` offers only the animated URL and its animated mirrors: a static sample must never replace a playing animation.
- Sources can opt out of the step-up with `cardsStayOnPreview` (a sample on every card would download far more than the previews the feed was tuned around). The Viewer still steps up. Media requests use the source's own User-Agent (Danbooru's CDN challenges generic browser agents).
- `postMotion` offers the picture tagger a post's video at the lightest listed rendition (the model reads 448 px squares, as metered feeds pick), or its Pixiv animation. Animated GIF, WebP, APNG and AVIF images give null and keep their still: they are short loops whose first frame the preview shows, and the platform cannot step through WebP, APNG or AVIF frames.
- `requiresLazyMediaResolution` asks a post's source for its media again in four cases: the post names no media address at all, whatever its source; its listing marked a clip as a stand-in for the real file, whatever its source ([0320](0320-stand-in-clips-are-marked-by-their-listing.md)); it holds a remote video link that may have expired; or it names fewer pages than its page count. A copy saved on the phone counts as an address, so it plays without the network. An episode's streams are fetched as it opens; their expiring links come back through the Viewer's media recovery.
- Each adapter says whether the last two cases apply to it, through two `SourceCapabilities` fields with no default, so a new source does not compile until it answers. Custom Sites answer through the adapter of their family, and an extension's links always count as expiring. `mediaLookupSources` collects the answers of the available adapters into the `MediaLookupSources` the Viewer and downloads are given; a source whose adapter is gone, such as a removed Custom Site, is in neither set, because there is nobody to ask.
- `mediaLinksExpire` is true for every built-in but Pixiv and nhentai, which keep their earlier behavior. Whether their saved video links fail in practice has not been measured.
- `listingOmitsPages` is true for nhentai and Hitomi. A Hitomi listing names only its cover on purpose, since naming the pages means working out an address for each page of every gallery listed. A short page list alone does not trigger a lookup, because a source whose lookup returns the same short list would be asked again on every open.

## Consequences

Cards stay light and deterministic across sources; changing a source's rendition list changes what its cards load without touching the plan.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/media/PostMedia.kt`: `previewMediaDeliveryPlan`, `stillPosterOrNull`, `postStillImageCandidate`, `stillPreview`, `FEED_SMALL_ORIGINAL_MAX_EDGE_PX`, `feedOriginalLocations`, `animatedImageLocations`, `postMotion`
- `core-sources/src/main/kotlin/com/theoriacodex/sources/hitomi/HitomiPostMapper.kt`: `toPost`, `recoverPostMedia`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/FileBackedCacheRepository.kt`: `FileBackedCacheRepository`
- `core-data/src/main/kotlin/com/theoriacodex/data/storage/PostStorageRecords.kt`: `PostStorageRecord.previewThumbnailUrl`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/viewer/ViewerLoadingPreview.kt`: `viewerLoadingPreviewLocation`
- `media-kit/src/main/kotlin/com/theoriacodex/app/source/SourceMetadata.kt`: `SourcePresentation.cardsStayOnPreview`, `SourcePresentation.userAgent`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/LazyMediaResolution.kt`: `requiresLazyMediaResolution`, `hasRefreshableRemoteMedia`, `MediaLookupSources`
- `media-kit/src/main/kotlin/com/theoriacodex/app/source/SourceOperationalCapabilities.kt`: `mediaLookupSources`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/adapter/SourceAdapter.kt`: `SourceCapabilities.mediaLinksExpire`, `SourceCapabilities.listingOmitsPages`

## Guarded by

- `media-kit/src/test/kotlin/com/theoriacodex/app/media/PostMediaTest.kt`: `gelbooru preview upgrades to its sample but leaves the original to the Viewer (ADR 0105)`, `pixiv preview uses saved aspect preserving progressive image (ADR 0105)`, `every source treats a first page's original as a card fallback and steps a small original up (ADR 0105)`, `remote gif paints its poster first and never upgrades to a static sample (ADR 0105)`, `animated gif with blank preview never upgrades to a static sample jpeg (ADR 0105)`, `animated mirrors are alternatives for a single upgrade (ADR 0105)`, `media requests carry the source's own agent (ADR 0105)`, `motion reads the lightest video rendition with the source's headers, or the local copy (ADR 0105)`, `a Pixiv animation plays from its archive, while stills and animated images keep their still (ADR 0105)`, `an animated preview that names a thumbnail paints the thumbnail first, then upgrades to the animation (ADR 0105)`, `a post's still is its animated preview's named thumbnail, never the animation (ADR 0105)`
- `core-sources/src/test/kotlin/com/theoriacodex/sources/hitomi/HitomiFacetHydrationSourceAdapterTest.kt`: `an animated cover keeps its animation and names its thumbnail, so a card paints the thumbnail first (ADR 0105)`, `an animated cover's thumbnail moves with its animation when recovery changes servers (ADR 0105)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/FileBackedCacheRepositoryTest.kt`: `a thumbnail pointer records the still the app names for the post (ADR 0105)`
- `app/src/androidTest/java/com/theoriacodex/app/journeys/AnimatedCoverStillJourneyTest.kt`: `theHoldMenuAndTheViewerDrawAnAnimatedCoverFromItsNamedStillWhileItsCardAnimates_adr_0105`
- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomPayloadGoldenTest.kt`: `an animated cover keeps its still poster through the row (ADR 0105)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerScreenImagePipelineTest.kt`: `an animated cover shows its still thumbnail while the Viewer loads, never the animation (ADR 0105)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/DeliveryPlanSourceParityTest.kt`: `the Viewer plan for the same media is the same for every source (ADR 0074, 0105)`, `the card plan for the same media is the same for every source but Pixiv and rule34xxx (ADR 0074, 0105)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/LazyMediaResolutionTest.kt`: `saved links are refreshed for every source but Pixiv and nhentai, and a saved copy never is (ADR 0105)`, `a post whose listing named no media address resolves whatever its source (ADR 0105)`, `fewer pages than the post's count resolves only a source that says its listing omits pages (ADR 0105)`, `a chapter or episode resolves until its pages or streams are named (ADR 0105)`
- `app/src/test/java/com/theoriacodex/app/ui/routes/ViewerRestorationWorkflowTest.kt`: `a restored Viewer still knows which sources' saved links expire (ADR 0105)`
- `scripts/tests/test_check_architecture.py`: `test_reports_a_delivery_plan_that_decides_from_a_source_adr_0074_adr_0105`
- Left to prose: that an episode's streams are fetched as it opens and its expiring links come back through the Viewer's media recovery is not yet guarded, testable in feature-viewer; whether the poster-then-animation swap looks right is judged on a device.
