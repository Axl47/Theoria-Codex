# 0246. Shared pictures stay on the device

Status: Accepted

## Context

Sharing or picking an image to find where it came from could be done by uploading it to a reverse-image service.
The owner's requirement is the opposite: find exact or near copies in the Library and search the enabled sites
from the picture's predicted tags, without the image leaving the phone. The incoming image arrives as a content
address whose read grant belongs to the activity that received it, and its bytes can be large, animated, or
typed loosely by the sending app.

Library picture hashes are computed from a small still decoded through Coil's `BitmapFactoryDecoder`; a hash
taken through a different decoder or size can differ by more bits than the same-picture threshold.

## Decision

An image arrives only through `SEND` with an `image/*` type, through the system photo picker, or as a page or frame grabbed by Look up in a series chapter's or episode's info sheet. `MainActivity`'s
`IncomingDeliveries` takes it before the link and Codex-import routes and offers it to `IncomingImages`, so it is
never classified as a link or an import and never stored in saved state: a lookup that the process outlives is
dropped rather than replayed. A fresh share leaves the Activity's intent before it is offered, and a share the
system redelivers to a restored Activity leaves it during restoration, because AndroidX hands the intent's extras to
every Activity-scoped ViewModel created afterwards as its saved state's starting values. An `image/*` share without a picture goes nowhere.

The latest delivery wins across both routes, as a second link already replaced a first. An image clears a link or
Codex file still waiting in the activity, and withdraws a Codex file still being read or awaiting confirmation; a
running import is never withdrawn. A link or Codex file replaces a waiting image and closes an open lookup sheet
(`ImageLookupRequest.Close`), and a link also withdraws a Codex file awaiting confirmation. Any newer picture, link or
file withdraws, as soon as it arrives, one the shell has accepted but not yet opened, even while the app is locked or
that link is still opening. A Pixiv sign-in callback is not a delivery: `IncomingDeliveries` recognises it
(`isPixivAuthorizationCallback`) and hands it straight to its own saved slot in the shell, locked or not, so it
replaces nothing and no later delivery replaces or cancels it. The same callback handed over twice is one value, which
does not restart its token exchange. A picture shared from another app counts as entering from outside, as a
link does, so no update offer competes with its lookup. Nothing is queued, and the shell opens a link it has
accepted without checking for a waiting image. Handing a link to the shell clears the activity's slot only if the slot
still holds that link's address, so a newer link with a different address is never cleared by an older hand-off. An intent with no delivery, such as a launcher tap, changes nothing, and a rebuilt
activity restores its waiting link from saved state instead of reading its intent again. Each offer is its own delivery,
claimed once, and an offer still waiting when the activity finishes is dropped with the grant. The shell reads it
after App Lock opens, inside the activity that holds the grant; a profile change looks the open picture up again
in the new profile.

A grab enters through the same `IncomingDeliveries.image` as a share, so it clears a link waiting in the activity and follows the same latest-wins rules from the moment its bytes arrive; a later share, pick, link or file replaces it. It carries its own immutable PNG bytes (`LookupPicture.Grabbed`, at most 1080 px on the long edge) rather than an address, so the picture decoded, hashed and refreshed is always that grab's own, and nothing is written to disk or saved state. A manga page is grabbed from the image cache only, never the network, from that page's own addresses (never the series cover the chapter carries as its preview); any cached copy of the page's own address is the right picture whether or not it has painted yet. The grab is of the page the user tapped Look up on, even if they move on before it finishes; a second tap replaces it, and leaving the Viewer cancels it. Look up is offered only when the picture engine exists.

`readIncomingPicture` opens only `content` addresses or a grab's own bytes, decodes at most `PICTURE_INPUT_PX` on its longest side
(animated images give their first frame where the platform decoder reads them), and hashes the same address (or the grab's bytes) with
`localPictureHash`, which uses the Library's own still decode, so identical bytes give identical hashes. The
bitmap goes only to that hash and to `PictureTagger.analyzePicture`, which runs the local model without storing
or remembering anything. The hash and embedding go only to the Library similarity engine ([0245](0245-library-likeness.md)). The lookup's dependencies are function values over pictures, hashes, embeddings and post ids, so nothing that can reach the network is handed to it. `OnDeviceImageImportRule` only stops the lookup package from naming a network client, image loader, app container or source adapter type; the host composable still holds the shell, so the boundary that keeps the picture local is those function values and `localPictureHash`'s network-disabled decode, not the rule. Saved matches show only previews already on the phone, preferring a downloaded copy, so no request reveals which post matched before the person opens one. Only the predicted
tags the person selects leave the device, as an ordinary tag search; per-site term limits decide which single
sites are offered, and character tags lead so a trimmed unified search keeps them.

## Consequences

Matching depends on what the Library has indexed; sites that do not use the tagger's vocabulary may return
little for its tags, as for any unified tag search. Process death during a lookup loses it, and the person
shares again.

Grabbed pictures add no holder: they ride the activity's `IncomingDeliveries` and `IncomingImages` like shares. Latest-wins is enforced across four holders (the activity's `IncomingDeliveries`, `IncomingImages`, the shell's saved
pending link and the Codex import prompt), with known limits, all shared with earlier releases or not competing for
the screen. The Codex import prompt lives in the shell's graph, so a newer delivery that arrives while the app is
locked withdraws it only when the shell next runs. A file arriving while an import is running is dropped. A link handed back after adding a Custom Site is held outside all four and still opens. Locking
closes an open lookup.
Holding the shared picture in code that has a network client or image loader would need this
record revisited. Moving the lookup into a module with no network dependency would make the boundary a compile-time one;
it was not needed for this feature.

## Applies to

- `app/src/main/java/com/theoriacodex/app/MainActivity.kt`: `IncomingDeliveries`, `imagePicker`, `onDestroy`
- `app/src/main/java/com/theoriacodex/app/ui/IncomingDeliveryRule.kt`: `ShellDeliveries`
- `app/src/main/java/com/theoriacodex/app/appshell/AppShellViewModel.kt`: `withdrawIncomingUri`, `openIncomingUri`
- `app/src/main/java/com/theoriacodex/app/appshell/IncomingUriWorkflow.kt`: `IncomingUriWorkflow`, `acceptSignIn`
- `app/src/main/java/com/theoriacodex/app/imagelookup/IncomingImages.kt`: `IncomingImages`, `ImageLookupRequest`, `isImageShare`, `sharedImageUri`, `readIncomingPicture`
- `app/src/main/java/com/theoriacodex/app/imagelookup/ImageLookupViewModel.kt`: `ImageLookupViewModel`
- `app/src/main/java/com/theoriacodex/app/imagelookup/IncomingImages.kt`: `LookupPicture`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerPictureGrab.kt`: `ViewerPictureGrabber`, `pageGrabLocations`, `cachedPagePicture`, `LocalPictureLookUp`
- `app/src/main/java/com/theoriacodex/app/imagelookup/ImageLookupTags.kt`: `lookupTags`, `sourcesFitting`
- `app/src/main/java/com/theoriacodex/app/imagelookup/ImageLookupSheet.kt`: `FoundContent`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/ui/components/PostActionSheet.kt`: `PostThumbnail`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/PreviewPictureHasher.kt`: `localPictureHash`, `stillDecoding`
- `vision-kit/src/main/kotlin/com/theoriacodex/app/vision/PictureTagger.kt`: `analyzePicture`
- `detekt-rules/src/main/kotlin/com/theoriacodex/detekt/PlatformFreeImportRule.kt`: `OnDeviceImageImportRule`

## Guarded by

- `app/src/androidTest/java/com/theoriacodex/app/SharedPayloadSavedStateDeviceTest.kt`: `aPictureSharedToAClosedAppNeverReachesSavedState_adr_0246`
- `app/src/androidTest/java/com/theoriacodex/app/SharedPayloadSavedStateDeviceTest.kt`: `aPictureSharedToARunningAppNeverReachesSavedState_adr_0246`
- `app/src/test/java/com/theoriacodex/app/imagelookup/ImageLookupIntakeTest.kt`: `a shared image goes to the image lookup, not to the link or Codex import routes (ADR 0246)`
- `app/src/test/java/com/theoriacodex/app/ui/DeliveryOrderingTest.kt`: `whatever order images, grabbed pages or frames, links and Codex files arrive in, around App Lock, only the latest is shown (ADR 0246)`
- `app/src/test/java/com/theoriacodex/app/ui/DeliveryOrderingTest.kt`: `the review's orders end on the latest delivery alone (ADR 0246)`
- `app/src/test/java/com/theoriacodex/app/ui/DeliveryOrderingTest.kt`: `a newer delivery withdraws an accepted link as it arrives, even behind App Lock or while the link is opening (ADR 0246)`
- `app/src/test/java/com/theoriacodex/app/ui/DeliveryOrderingTest.kt`: `a sign-in callback is not a delivery, so it replaces nothing and nothing replaces it, locked or not (ADR 0246)`
- `app/src/test/java/com/theoriacodex/app/IncomingDeliveryRuleTest.kt`: `a restored activity takes its waiting link from saved state and clears what the system redelivers (ADR 0246)`
- `app/src/test/java/com/theoriacodex/app/IncomingDeliveryRuleTest.kt`: `handing off one link never clears a newer one that arrived meanwhile (ADR 0246)`
- `app/src/test/java/com/theoriacodex/app/IncomingDeliveryRuleTest.kt`: `the latest delivery wins across images, site links, Codex files and other links, whatever arrives in between (ADR 0246)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/transfer/CodexImportWorkflowTest.kt`: `another delivery withdraws a file still being read or awaiting confirmation, never a running import (ADR 0246)`
- `app/src/test/java/com/theoriacodex/app/imagelookup/ImageLookupIntakeTest.kt`: `the reader opens only content addresses, never a file path (ADR 0246)`
- `app/src/test/java/com/theoriacodex/app/imagelookup/ImageLookupIntakeTest.kt`: `a grabbed page or frame takes the image route and clears a link still waiting in the activity (ADR 0246)`
- `app/src/test/java/com/theoriacodex/app/imagelookup/ImageLookupViewModelTest.kt`: `a grabbed page or frame is looked up again from its own bytes when the profile changes (ADR 0246)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/PictureHashParityTest.kt`: `a grabbed page or frame hashes from its bytes exactly as the same file would (ADR 0246)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerPictureGrabTest.kt`: `a second tap replaces a grab still capturing, and only the second picture is looked up (ADR 0246)`, `a page grab reads only that page's own addresses, never the series cover (ADR 0246)`
- `app/src/test/java/com/theoriacodex/app/imagelookup/ImageLookupViewModelTest.kt`: `a second picture replaces the first, and the first's late answer is never shown (ADR 0246)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/PictureHashParityTest.kt`: `a shared picture hashes exactly as the Library hashes the same bytes, and the Library's hash is unchanged (ADR 0111, 0246)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/PreviewPictureHasherTest.kt`: `a shared picture is hashed through the Library's own still decode, read locally and never cached (ADR 0246)`
- `vision-kit/src/test/kotlin/com/theoriacodex/app/vision/LibraryVisionBackfillTest.kt`: `a picture from outside the Library is analysed without being stored or remembered (ADR 0246)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/ui/components/PostThumbnailRequestTest.kt`: `a cached-only thumbnail never asks the network for its preview (ADR 0246)`
- `detekt-rules/src/test/kotlin/com/theoriacodex/detekt/OnDeviceImageImportRuleTest.kt`: `a network client, image loader or source adapter import is reported (ADR 0246)`
- `app/src/main/java/com/theoriacodex/app/imagelookup/ImageLookupViewModel.kt`: `internal class ImageLookupViewModel( private val read: suspend (LookupPicture) -> IncomingPicture?, private val analyse: suspend (Bitmap) -> PictureResult, private val copies: suspend (hash: Long?, embedding: ByteArray?, embeddingModelId: String?) -> List<LibraryCopy>, private val resolve: suspend (PostId) -> Post?, private val baseRates: suspend () -> Map<String, Double>, private val modelId: () -> String?, scopeOverride: CoroutineScope? = null, ) : ViewModel()`
- Left to prose: a delivery that arrives between the shell composing a pending link or file and its effect starting; the ordering tests settle each delivery synchronously.
- Left to prose: that the similarity engine and the search stack keep the hash, embedding and unselected tags local; they are other records' code.
