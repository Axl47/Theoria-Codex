# 0074. Media policy decides from what the media offers, not from source names

Status: Accepted

## Context
Feed cards are small and often on metered networks, while series episodes expose HLS or DASH addresses that name no media type. Quality and kind decisions must apply to every source.

## Decision
- `mediaKind` treats any ref with streams as video, since stream addresses often name no type in their location.
- `withVideoQuality` selects a rendition without changing gallery identity or canonical download metadata, and does nothing for local files or refs without variants.
- `feedPreviewLocation` always previews the Data saver rendition on a metered network regardless of Viewer quality; unmetered feeds keep the default stream. Cards still autoplay together.
- `replacingPostSnapshot` updates one card without admitting posts or changing order and keeps the listing's comment hint, which detail responses seldom repeat.
- `ugoiraFrameSampleSize` trades preview resolution for bounded complete playback of long animations and keeps export quality.
- `MediaStorageBreakdown` categories are disjoint stores (downloads live in the public Downloads folder); percentages share the total of all managed media.
- Delivery plans upgrade quality from the media's renditions and size, never from lists of sources. `DeliveryPlanSourceParityTest` pins this for card and Viewer plans, with and without lighter renditions. Two source-based exceptions exist, each guarded against its own expected plan: `postPreviewImageCandidate` starts a Pixiv card from the medium rendition, because Pixiv's square preview crops the artwork and the medium image keeps its framing (no media field records that a preview is cropped, and Pixiv posts saved before the parser switched to the medium preview still hold the square one, so the media cannot express this); and a source whose presentation sets `cardsStayOnPreview` (rule34.xxx) never steps a card up, as [0105](0105-feed-media-delivery.md) records. `delivery_plans_ignore_source_names` allows only the Pixiv branch by its exact text and rejects any other source or `isCustom` test in either plan.
- `isAnimatedPost` and `postFormat` decide from the media alone. A site that lists only videos (Iwara, Rule34Video, Rule34Gen) carries a JPEG thumbnail and no media until the post is opened, so its adapter sets `isAnimated` on that listing preview, and a listing marked animated counts as animated; any other source can mark its listings the same way. A running time counts too, because sources set `durationMs` only for time-based media; saved posts keep the listing they were saved from, so Iwara and KVS posts saved before their listings were marked still count through the duration their listing carried. A KVS post saved from an RSS latest feed and never opened carries neither, and reads as a still until it is opened. `postFormat` calls an animated post a video unless a GIF preview or an animated image file makes it an animation, since a marked listing thumbnail cannot animate by itself. Such a thumbnail still shows as the video's loading poster in the Viewer. Its Pixiv ugoira check names Pixiv but agrees with the media kind, since the ugoira mime type already makes `mediaKind` return ugoira from any source; no source key changes the answer.

## Consequences
New sources get delivery optimizations automatically if their media offers variants or streams.

## Applies to
- `app-logic/src/main/kotlin/com/theoriacodex/app/media/PostMediaPolicy.kt`: `mediaKind`, `isAnimatedPost`, `postFormat`
- `app-logic/src/main/kotlin/com/theoriacodex/app/media/VideoQualityPolicy.kt`: `withVideoQuality`, `feedPreviewLocation`
- `app-logic/src/main/kotlin/com/theoriacodex/app/media/PostSnapshotUpdates.kt`: `replacingPostSnapshot`
- `app-logic/src/main/kotlin/com/theoriacodex/app/viewer/UgoiraDecodePolicy.kt`: `ugoiraFrameSampleSize`
- `app-logic/src/main/kotlin/com/theoriacodex/app/media/MediaStorageBreakdown.kt`: `MediaStorageBreakdown`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/PostMediaTest.kt`: `PostMediaTest`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/PostMedia.kt`: `previewMediaDeliveryPlan`, `mediaDeliveryPlan`, `hasLighterRenditions`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/viewer/ViewerLoadingPreview.kt`: `viewerLoadingPreviewLocation`

## Guarded by

- `app-logic/src/test/kotlin/com/theoriacodex/app/media/PostMediaPolicyTest.kt`: `a ref with streams is video even when its address and mime name no type (ADR 0074)`, `a listing marked animated is animated before its media is known (ADR 0074)`, `no source key decides whether a post is animated (ADR 0074)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerScreenImagePipelineTest.kt`: `a video's thumbnail shows while it loads, even when the listing marked it animated (ADR 0074)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/media/VideoQualityPolicyTest.kt`: `network defaults and explicit choices select renditions of one item (ADR 0074)`, `offline media and unavailable resolution retain usable media (ADR 0074)`, `feed cards use the smallest sensible stream only on metered networks (ADR 0074)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/media/PostSnapshotUpdatesTest.kt`: `a snapshot replaces its own card in place, admits nothing and keeps the listing's comment hint (ADR 0074)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/viewer/UgoiraDecodePolicyTest.kt`: `a long animation decodes smaller to fit its playback budget while short ones and exports keep resolution (ADR 0074)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/media/MediaStorageBreakdownTest.kt`: `every category, downloads included, shares one byte accurate total (ADR 0074)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/DeliveryPlanSourceParityTest.kt`: `the Viewer plan for the same media is the same for every source (ADR 0074, 0105)`, `the card plan for the same media is the same for every source but Pixiv and rule34xxx (ADR 0074, 0105)`, `a card without lighter renditions keeps its preview and falls back to the original for every source (ADR 0074)`, `Pixiv cards start from the medium rendition, which keeps the artwork's framing (ADR 0074)`, `a source whose cards stay on the preview never steps up, though its Viewer does (ADR 0074)`
- `scripts/tests/test_check_architecture.py`: `test_reports_a_delivery_plan_that_decides_from_a_source_adr_0074_adr_0105`, `test_reports_a_preview_candidate_that_decides_from_a_source_id_adr_0074`, `test_allows_only_the_named_pixiv_medium_first_exception_adr_0074`, `test_reports_a_source_decision_anywhere_in_post_media_adr_0074`, `test_requires_the_lighter_rendition_call_inside_media_delivery_plan_adr_0074`
- Left to prose: that the storage categories are disjoint stores, with downloads in the public Downloads folder, is unguarded because it is file layout decided where each store writes; that cards still autoplay together under the feed previews is unguarded because it is playback on a device.
