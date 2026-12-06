package com.theoriacodex.app.imagelookup

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import com.theoriacodex.app.media.localPictureHash
import com.theoriacodex.app.vision.PICTURE_INPUT_PX
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

internal sealed interface LookupPicture {
    data class Shared(val uri: Uri) : LookupPicture

    class Grabbed(val png: ByteArray) : LookupPicture
}

internal sealed interface ImageLookupRequest {
    class Open(val picture: LookupPicture) : ImageLookupRequest

    class Close : ImageLookupRequest
}

internal object IncomingImages {
    private val pending = MutableStateFlow<ImageLookupRequest?>(null)
    private val picks = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    val offered: StateFlow<ImageLookupRequest?> = pending.asStateFlow()
    val pickRequests: SharedFlow<Unit> = picks.asSharedFlow()

    fun offer(picture: LookupPicture) {
        pending.value = ImageLookupRequest.Open(picture)
    }

    fun supersede() {
        pending.value = ImageLookupRequest.Close()
    }

    fun take(request: ImageLookupRequest): Boolean = pending.compareAndSet(request, null)

    fun drop() {
        pending.value = null
    }

    fun requestPick() {
        picks.tryEmit(Unit)
    }
}

internal fun Intent.isImageShare(): Boolean = action == Intent.ACTION_SEND && type?.startsWith("image/") == true

internal fun Intent.sharedImageUri(): Uri? {
    if (!isImageShare()) return null
    return getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        ?: clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
}

internal fun isSharedContent(uri: Uri): Boolean = uri.scheme == ContentResolver.SCHEME_CONTENT

internal class IncomingPicture(val bitmap: Bitmap, val hash: Long?)

internal suspend fun readIncomingPicture(context: Context, picture: LookupPicture): IncomingPicture? {
    val source = when (picture) {
        is LookupPicture.Shared -> picture.uri.takeIf(::isSharedContent)?.let { ImageDecoder.createSource(context.contentResolver, it) } ?: return null
        is LookupPicture.Grabbed -> ImageDecoder.createSource(picture.png)
    }
    val bitmap = withContext(Dispatchers.IO) {
        runCatchingPreservingCancellation {
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                val width = info.size.width
                val height = info.size.height
                require(width > 0 && height > 0) { "The picture has no size" }
                val scale = minOf(1f, PICTURE_INPUT_PX / max(width, height).toFloat())
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSize(max(1, (width * scale).roundToInt()), max(1, (height * scale).roundToInt()))
            }
        }.getOrNull()
    } ?: return null
    val hash = runCatchingPreservingCancellation {
        when (picture) {
            is LookupPicture.Shared -> localPictureHash(context, picture.uri)
            is LookupPicture.Grabbed -> localPictureHash(context, picture.png)
        }
    }.getOrNull()
    return IncomingPicture(bitmap, hash)
}
