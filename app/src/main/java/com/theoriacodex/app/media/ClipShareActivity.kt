package com.theoriacodex.app.media

import android.content.Context
import android.content.Intent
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
                if (!locked) return@withResumed share(file)
                confirmDeviceOwner { check ->
                    if (check == DeviceOwnerCheck.CANCELLED) finish() else share(file)
                }
            }
        }
    }

    private fun share(file: DownloadedPostFile) {
        startActivity(shareDownloadedPostFileIntent(file))
        finish()
    }

    internal companion object {
        fun intent(context: Context, file: DownloadedPostFile): Intent =
            Intent(context, ClipShareActivity::class.java).setDataAndType(file.uri, file.mime)
    }
}
