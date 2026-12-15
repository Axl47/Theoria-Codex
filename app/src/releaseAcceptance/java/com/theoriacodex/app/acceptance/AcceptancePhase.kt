package com.theoriacodex.app.acceptance

import android.util.Log
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.theoriacodex.domain.coroutines.runCatchingExceptionsPreservingCancellation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun ComponentActivity.runAcceptancePhase(label: String, phases: Set<String>, check: suspend (token: String, phase: String) -> Unit) {
    val token = intent.getStringExtra("token").orEmpty()
    val phase = intent.getStringExtra("phase").orEmpty()
    require(token.matches(Regex("[a-f0-9]{24}")) && phase in phases) { "bad token or phase: token=$token phase=$phase" }
    val status = TextView(this).also { setContentView(it) }
    status.text = "$label: $phase"
    lifecycleScope.launch {
        runCatchingExceptionsPreservingCancellation {
            withContext(Dispatchers.IO) { check(token, phase) }
            status.text = "$label passed: $phase"
            Log.i(RESULT_TAG, "PASS:$token:$phase")
        }.onFailure { failure ->
            status.text = "$label failed: $phase"
            Log.e(RESULT_TAG, "FAIL:$token:$phase:${failure.javaClass.simpleName}: ${failure.message}", failure)
        }
    }
}

private const val RESULT_TAG = "TheoriaReleaseData"
