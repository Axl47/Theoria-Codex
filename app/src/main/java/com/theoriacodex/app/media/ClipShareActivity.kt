package com.theoriacodex.app.media

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withResumed
import com.theoriacodex.app.applock.DeviceOwnerCheck
import com.theoriacodex.app.applock.confirmDeviceOwner
import kotlinx.coroutines.launch

class ClipShareActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val file = DownloadedPostFile(intent.data ?: return finish(), intent.type)
        lifecycleScope.launch {
            val locked = appLockEnabled(this@ClipShareActivity)
            lifecycle.withResumed {
                if (isFinishing) return@withResumed
                if (locked) shareAfterDeviceOwner(file) else share(file)
            }
        }
    }

    private fun shareAfterDeviceOwner(file: DownloadedPostFile) {
        window.decorView.setBackgroundColor(Color.BLACK)
        confirmDeviceOwner { check ->
            if (isDestroyed) return@confirmDeviceOwner
            if (check == DeviceOwnerCheck.CANCELLED) finish() else share(file)
        }
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) finish()
    }

    private fun share(file: DownloadedPostFile) {
        if (isFinishing) return
        shareDownloadedPostFile(this, file)
        finish()
    }

    internal companion object {
        fun intent(context: Context, file: DownloadedPostFile): Intent =
            Intent(context, ClipShareActivity::class.java).setDataAndType(file.uri, file.mime)
    }
}
