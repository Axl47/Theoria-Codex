package com.theoriacodex.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.theoriacodex.app.imagelookup.IncomingImages
import com.theoriacodex.app.imagelookup.isImageShare
import com.theoriacodex.app.imagelookup.sharedImageUri
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import com.theoriacodex.app.ui.TheoriaApp
import com.theoriacodex.app.viewer.ViewerAutoPictureInPicture
import com.theoriacodex.app.viewer.ViewerHostActivity
import com.theoriacodex.app.viewer.ViewerRotationState
import com.theoriacodex.domain.links.THEORIA_SHARE_LINK_SCHEME
import com.theoriacodex.domain.links.TheoriaShareLinkParse
import com.theoriacodex.domain.links.TheoriaShareLinks

class MainActivity : ViewerHostActivity() {
    override var viewerPictureInPictureActive by mutableStateOf(false)
        private set
    private var enteringViewerPictureInPicture = false
    override val viewerAutoPictureInPicture = ViewerAutoPictureInPicture(this)
    override val viewerRotation = ViewerRotationState()
    override val keepViewerPlayingOnPause: Boolean
        get() = enteringViewerPictureInPicture || isInPictureInPictureMode || viewerAutoPictureInPicture.keepPlayingOnPause

    override fun requestViewerPictureInPicture(params: android.app.PictureInPictureParams): Boolean {
        enteringViewerPictureInPicture = true
        val entered = runCatching { enterPictureInPictureMode(params) }.getOrDefault(false)
        if (!entered) enteringViewerPictureInPicture = false
        return entered
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        viewerPictureInPictureActive = isInPictureInPictureMode
        enteringViewerPictureInPicture = false
    }

    private var incomingUri by mutableStateOf<Uri?>(null)
    private val imagePicker = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let(IncomingImages::offer) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        incomingUri = intent?.routedPayloadUri(fresh = savedInstanceState == null)
        lifecycleScope.launch {
            IncomingImages.pickRequests.collect { imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
        }
        setContent {
            TheoriaApp(
                incomingUri = incomingUri,
                onIncomingUriConsumed = {
                    incomingUri = null
                    intent?.clearConsumedIncomingPayload()
                },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        incomingUri = intent.routedPayloadUri(fresh = true)
    }

    override fun onDestroy() {
        if (isFinishing) IncomingImages.drop()
        super.onDestroy()
    }
}

internal fun Intent.routedPayloadUri(fresh: Boolean): Uri? {
    if (!isImageShare()) return incomingPayloadUri()
    if (fresh) sharedImageUri()?.let(IncomingImages::offer)
    clearConsumedIncomingPayload()
    return null
}

internal fun Intent.incomingPayloadUri(): Uri? {
    data?.let { return it }
    getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)?.let { return it }
    clipData?.let { clip ->
        for (index in 0 until clip.itemCount) {
            clip.getItemAt(index).uri?.let { return it }
        }
    }
    if (action == Intent.ACTION_SEND) getStringExtra(Intent.EXTRA_TEXT)?.let(::firstLinkUrl)?.let { return it.toUri() }
    return null
}

private val LINK_URL = Regex("""(?:https?|$THEORIA_SHARE_LINK_SCHEME)://\S+""", RegexOption.IGNORE_CASE)

internal fun firstLinkUrl(text: String): String? =
    text.lineSequence().map(String::trim).firstOrNull { TheoriaShareLinks.parse(it) !is TheoriaShareLinkParse.NotAShareLink }
        ?: LINK_URL.find(text)?.value?.trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '"', '\'')

internal fun Intent.clearConsumedIncomingPayload() {
    data = null
    removeExtra(Intent.EXTRA_STREAM)
    removeExtra(Intent.EXTRA_TEXT)
    clipData = null
}
