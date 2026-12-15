package com.theoriacodex.app

import android.app.job.JobParameters
import com.theoriacodex.domain.coroutines.runCatchingExceptionsPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

internal interface AppJobPolicy<in T> {
    val area: String

    fun failureMessage(error: Throwable): String

    fun onEnded() = Unit

    fun afterSuccess(result: T): Boolean

    fun afterFailure(error: Throwable): Boolean

    fun afterStop(stopReason: Int): Boolean
}

internal class AppJobRunner(
    private val jobFinished: (JobParameters, Boolean) -> Unit,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val runs = ConcurrentHashMap<Int, Job>()
    private val policies = ConcurrentHashMap<Int, AppJobPolicy<*>>()

    fun <T> start(params: JobParameters, policy: AppJobPolicy<T>, work: suspend () -> T) =
        start(params.jobId, policy, { retry -> jobFinished(params, retry) }, work)

    fun <T> start(jobId: Int, policy: AppJobPolicy<T>, finish: (Boolean) -> Unit, work: suspend () -> T) {
        policies[jobId] = policy
        runs[jobId] = scope.launch {
            val outcome = runCatchingExceptionsPreservingCancellation { work() }
            outcome.onFailure { Diagnostics.report(policy.area, policy.failureMessage(it), it) }
            policy.onEnded()
            val retry = outcome.fold(policy::afterSuccess, policy::afterFailure)
            runs.remove(jobId, coroutineContext.job)
            finish(retry)
        }
    }

    fun stop(params: JobParameters): Boolean = stop(params.jobId, params.stopReason)

    fun stop(jobId: Int, stopReason: Int): Boolean {
        runs.remove(jobId)?.cancel()
        return policies.getValue(jobId).afterStop(stopReason)
    }

    fun close() = scope.cancel()
}
