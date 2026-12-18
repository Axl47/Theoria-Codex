package com.theoriacodex.app.fixtures

import androidx.compose.runtime.mutableStateOf
import android.net.Uri
import android.Manifest
import android.os.Bundle
import android.view.WindowManager
import android.app.PictureInPictureParams
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityOptionsCompat
import java.util.concurrent.atomic.AtomicInteger
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.lifecycle.viewmodel.compose.viewModel
import com.theoriacodex.app.appshell.AppShellViewModel
import com.theoriacodex.app.appshell.ViewerSessionRetentionViewModel
import com.theoriacodex.app.di.TheoriaAppContainer
import com.theoriacodex.app.imagelookup.IncomingImages
import com.theoriacodex.app.imagelookup.LookupPicture
import com.theoriacodex.app.ui.TheoriaAppContent
import com.theoriacodex.app.viewer.ViewerAutoPictureInPicture
import com.theoriacodex.app.viewer.LocalPictureLookUp
import com.theoriacodex.app.viewer.ViewerHostActivity
import com.theoriacodex.app.viewer.ViewerRotationState

@OptIn(ExperimentalComposeUiApi::class)
class JourneyTestActivity : ViewerHostActivity() {
    override var viewerPictureInPictureActive by mutableStateOf(false)
    override val viewerAutoPictureInPicture = ViewerAutoPictureInPicture(this)
    override val viewerRotation = ViewerRotationState()
    override val keepViewerPlayingOnPause = false

    override fun requestViewerPictureInPicture(params: PictureInPictureParams): Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val container = checkNotNull(fixtureContainer) { "Install a fixture before launching the journey host" }
        if (savedInstanceState == null) incomingUri.value = intent?.data
        setContent {
            CompositionLocalProvider(
                LocalActivityResultRegistryOwner provides declinedNotificationAsks,
                LocalPictureLookUp provides { png ->
                    lastGrab = png
                    IncomingImages.offer(LookupPicture.Grabbed(png))
                },
            ) {
                Box(Modifier.semantics { testTagsAsResourceId = true }) {
                    TheoriaAppContent(
                        appContainer = container,
                        viewerSessionOwner = viewModel<ViewerSessionRetentionViewModel>(),
                        appShellOwner = viewModel<AppShellViewModel>(),
                        incomingUri = incomingUri.value,
                        onIncomingUriConsumed = { incomingUri.value = null },
                    )
                }
            }
        }
    }

    private val incomingUri = mutableStateOf<Uri?>(null)

    private val declinedNotificationAsks = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                check(contract is ActivityResultContracts.RequestPermission && input == Manifest.permission.POST_NOTIFICATIONS) {
                    "The journey host answers only the notification request, not ${contract::class.java.name} with $input"
                }
                notificationAsks.incrementAndGet()
                dispatchResult(requestCode, false)
            }
        }
    }

    companion object {
        val notificationAsks = AtomicInteger()
        @Volatile var fixtureContainer: TheoriaAppContainer? = null
        @Volatile var lastGrab: ByteArray? = null
    }
}
