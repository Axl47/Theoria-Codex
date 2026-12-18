package com.theoriacodex.app.applock

import android.app.Activity
import android.app.KeyguardManager
import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import android.app.Notification
import android.app.NotificationManager
import com.theoriacodex.app.media.APP_LOCK_ENABLED_KEY
import com.theoriacodex.app.media.appLockEnabled
import com.theoriacodex.app.media.hidePostDownloadNotices
import com.theoriacodex.app.media.markSensitive
import com.theoriacodex.app.media.CLIPS_CHANNEL
import com.theoriacodex.app.media.appLockPreferences
import com.theoriacodex.app.series.DOWNLOADS_CHANNEL
import com.theoriacodex.app.checks.NEW_POSTS_CHANNEL
import com.theoriacodex.app.checks.SKIPPED_CHANNEL
import com.theoriacodex.app.series.NEW_CHAPTERS_CHANNEL
import com.theoriacodex.app.series.SeriesDownloadJobService
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.AndroidClipboard
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.theoriacodex.app.R
import com.theoriacodex.app.ui.findActivity
import com.theoriacodex.app.ui.theme.TheoriaNightTheme
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val APP_LOCK_GRACE_MS = 60_000L

private val PRIVATE_NOTICE_CHANNELS = setOf(NEW_CHAPTERS_CHANNEL, DOWNLOADS_CHANNEL, CLIPS_CHANNEL, NEW_POSTS_CHANNEL, SKIPPED_CHANNEL)

internal suspend fun <T> postPrivately(
    context: Context,
    tag: String?,
    id: Int,
    post: suspend (locked: Boolean) -> T,
): T {
    val locked = appLockEnabled(context)
    return try {
        post(locked)
    } finally {
        if (!locked) {
            withContext(NonCancellable) {
                if (appLockEnabled(context)) {
                    context.getSystemService(NotificationManager::class.java).cancel(tag, id)
                    hidePrivateNotices(context)
                }
            }
        }
    }
}

internal fun hidePrivateNotices(context: Context) {
    val manager = context.getSystemService(NotificationManager::class.java)
    manager.activeNotifications
        .filter { it.notification.channelId in PRIVATE_NOTICE_CHANNELS && it.notification.flags and Notification.FLAG_FOREGROUND_SERVICE == 0 }
        .forEach { manager.cancel(it.tag, it.id) }
    SeriesDownloadJobService.redactActiveProgress()
}

internal class AppLockSession {
    var unlocked by mutableStateOf(false)
        private set
    private var leftAtMs: Long? = null

    fun unlock() {
        unlocked = true
    }

    fun onPause(nowMs: Long) {
        leftAtMs = nowMs
    }

    fun onResume(nowMs: Long) {
        val leftAt = leftAtMs ?: return
        leftAtMs = null
        if (nowMs - leftAt > APP_LOCK_GRACE_MS) unlocked = false
    }
}

internal class AppLockViewModel @JvmOverloads constructor(
    application: Application,
    private val io: CoroutineContext = Dispatchers.IO,
) : AndroidViewModel(application) {
    private var preferences: SharedPreferences? = null
    val session = AppLockSession()

    var enabled by mutableStateOf<Boolean?>(null)
        private set
    val locked: Boolean get() = enabled != false && !session.unlocked

    init {
        viewModelScope.launch {
            val (loaded, stored) = withContext(io) {
                val loaded = appLockPreferences(application)
                loaded to loaded.getBoolean(APP_LOCK_ENABLED_KEY, false)
            }
            preferences = loaded
            enabled = stored
            if (stored) hidePostDownloadNotices(application, io)
        }
    }

    fun update(value: Boolean) {
        val loaded = preferences ?: return
        enabled = value
        session.unlock()
        loaded.edit { putBoolean(APP_LOCK_ENABLED_KEY, value) }
        if (value) {
            hidePrivateNotices(getApplication())
            viewModelScope.launch { hidePostDownloadNotices(getApplication(), io) }
        }
    }
}

@Composable
internal fun appLockViewModel(): AppLockViewModel =
    viewModel(viewModelStoreOwner = LocalContext.current.findActivity() as ComponentActivity)

@Composable
internal fun AppLockGate(lock: AppLockViewModel = appLockViewModel(), content: @Composable () -> Unit) {
    val activity = LocalContext.current.findActivity()
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, lock) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> lock.session.onPause(SystemClock.elapsedRealtime())
                Lifecycle.Event.ON_RESUME -> lock.session.onResume(SystemClock.elapsedRealtime())
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(lock.enabled, activity) { activity?.setRecentsScreenshotEnabled(lock.enabled == false) }
    val savedState = rememberSaveableStateHolder()
    when {
        lock.enabled == null -> Unit
        lock.locked -> AppLockScreen(onUnlocked = lock.session::unlock)
        else -> {
            val context = LocalContext.current
            val clipboard = remember(context, lock) {
                AppLockClipboard(context.getSystemService(ClipboardManager::class.java)) { lock.enabled != false }
            }
            CompositionLocalProvider(LocalClipboard provides clipboard) { savedState.SaveableStateProvider("content", content) }
        }
    }
}

private class AppLockClipboard(override val clipboardManager: ClipboardManager, private val sensitive: () -> Boolean) : AndroidClipboard {
    override suspend fun getClipEntry(): ClipEntry? = clipboardManager.primaryClip?.let(::ClipEntry)

    override suspend fun setClipEntry(clipEntry: ClipEntry?) {
        val clip = clipEntry?.clipData ?: return clipboardManager.clearPrimaryClip()
        if (sensitive()) clip.markSensitive()
        clipboardManager.setPrimaryClip(clip)
    }
}

@Composable
private fun AppLockScreen(onUnlocked: () -> Unit) {
    val activity = LocalContext.current.findActivity()
    val lifecycleOwner = LocalLifecycleOwner.current
    val unlocked by rememberUpdatedState(onUnlocked)
    val ask = { activity.confirmDeviceOwner { result -> if (result != DeviceOwnerCheck.CANCELLED) unlocked() } }
    DisposableEffect(lifecycleOwner, activity) {
        var askOnResume = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> askOnResume = true
                Lifecycle.Event.ON_RESUME -> if (askOnResume && activity?.isInPictureInPictureMode != true) {
                    askOnResume = false
                    ask()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    TheoriaNightTheme {
        Surface(Modifier.fillMaxSize()) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterVertically),
            ) {
                Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(48.dp))
                Button(onClick = ask) { Text("Unlock") }
            }
        }
    }
}

internal enum class DeviceOwnerCheck { CONFIRMED, CANCELLED, NO_SCREEN_LOCK }

private const val OWNER_AUTHENTICATORS =
    BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL

internal fun Activity?.confirmDeviceOwner(onResult: (DeviceOwnerCheck) -> Unit) {
    val keyguard = this?.getSystemService(KeyguardManager::class.java)
    if (this == null || keyguard == null) {
        onResult(DeviceOwnerCheck.CANCELLED)
        return
    }
    if (!keyguard.isDeviceSecure) {
        onResult(DeviceOwnerCheck.NO_SCREEN_LOCK)
        return
    }
    BiometricPrompt.Builder(this)
        .setTitle(getString(R.string.app_name))
        .setAllowedAuthenticators(OWNER_AUTHENTICATORS)
        .build()
        .authenticate(CancellationSignal(), mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) =
                onResult(DeviceOwnerCheck.CONFIRMED)

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) =
                onResult(DeviceOwnerCheck.CANCELLED)
        })
}
