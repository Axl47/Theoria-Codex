package com.theoriacodex.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import com.theoriacodex.app.appshell.AppShellAction
import com.theoriacodex.app.appshell.AppShellViewModel
import com.theoriacodex.app.imagelookup.IncomingImages
import com.theoriacodex.app.imagelookup.LookupPicture
import com.theoriacodex.app.imagelookup.isImageShare
import com.theoriacodex.app.imagelookup.sharedImageUri
import com.theoriacodex.app.sourceauth.isPixivAuthorizationCallback
import com.theoriacodex.app.ui.TheoriaApp
import com.theoriacodex.app.viewer.ViewerAutoPictureInPicture
import com.theoriacodex.app.viewer.ViewerHostActivity
import com.theoriacodex.app.viewer.ViewerRotationState
import com.theoriacodex.domain.links.THEORIA_SHARE_LINK_SCHEME
import com.theoriacodex.domain.links.TheoriaShareLinkParse
import com.theoriacodex.domain.links.TheoriaShareLinks
import kotlinx.coroutines.launch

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

    private val appShell: AppShellViewModel by viewModels()
    private val deliveries = incomingDeliveries { appShell }
    private val imagePicker = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let { deliveries.image(LookupPicture.Shared(it)) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) intent?.let(deliveries::receive) else deliveries.restore(savedInstanceState, intent)
        lifecycleScope.launch {
            IncomingImages.pickRequests.collect { imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
        }
        setContent {
            TheoriaApp(
                incomingUri = deliveries.uri,
                onIncomingUriConsumed = { handled -> deliveries.consumed(handled, intent) },
                onGrabbedPicture = { png -> deliveries.image(LookupPicture.Grabbed(png)) },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.hasIncomingPayload()) (application as? TheoriaApplication)?.startupFeedPrefetch?.stop()
        setIntent(intent)
        deliveries.receive(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        deliveries.save(outState)
    }

    override fun onDestroy() {
        if (isFinishing) IncomingImages.drop()
        super.onDestroy()
    }
}

internal fun incomingDeliveries(appShell: () -> AppShellViewModel) = IncomingDeliveries(
    signInReturned = { appShell().onAction(AppShellAction.AcceptSignInCallback(it)) },
    enteredFromOutside = { appShell().onAction(AppShellAction.ExternalEntry) },
    withdrawAccepted = { appShell().withdrawIncomingUri() },
)

internal class IncomingDeliveries(
    private val signInReturned: (String) -> Unit,
    private val enteredFromOutside: () -> Unit,
    private val withdrawAccepted: () -> Unit,
) {
    var uri by mutableStateOf<Uri?>(null)
        private set

    fun receive(intent: Intent) {
        if (intent.isImageShare()) {
            val picture = intent.sharedImageUri()
            intent.retireIncomingPayload()
            picture?.let {
                image(LookupPicture.Shared(it))
                enteredFromOutside()
            }
            return
        }
        val payload = intent.incomingPayloadUri() ?: return intent.retireIncomingPayload()
        if (isPixivAuthorizationCallback(payload)) {
            intent.retireIncomingPayload()
            signInReturned(payload.toString())
            return
        }
        uri = payload
        IncomingImages.supersede()
        withdrawAccepted()
        enteredFromOutside()
    }

    fun image(picture: LookupPicture) {
        uri = null
        IncomingImages.offer(picture)
        withdrawAccepted()
    }

    fun consumed(handled: Uri, intent: Intent?) {
        if (uri != handled) return
        uri = null
        intent?.retireIncomingPayload()
    }

    fun save(state: Bundle) {
        state.putParcelable(PENDING_URI_KEY, uri)
    }

    fun restore(state: Bundle, intent: Intent?) {
        uri = state.getParcelable(PENDING_URI_KEY, Uri::class.java)
        intent?.retireIncomingPayload()
    }

    private companion object {
        const val PENDING_URI_KEY = "incoming_delivery_uri"
    }
}

internal fun Intent.hasIncomingPayload(): Boolean = isImageShare() || incomingPayloadUri() != null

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

private fun Intent.retireIncomingPayload() {
    data = null
    removeExtra(Intent.EXTRA_STREAM)
    removeExtra(Intent.EXTRA_TEXT)
    clipData = null
}

private val LINK_URL = Regex("""(?:https?|$THEORIA_SHARE_LINK_SCHEME)://\S+""", RegexOption.IGNORE_CASE)

internal fun firstLinkUrl(text: String): String? =
    text.lineSequence().map(String::trim).firstOrNull { TheoriaShareLinks.parse(it) !is TheoriaShareLinkParse.NotAShareLink }
        ?: LINK_URL.find(text)?.value?.trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '"', '\'')
