package com.theoriacodex.app

import android.app.job.JobParameters

internal fun jobParameters(jobId: Int): JobParameters =
    JobParameters::class.java.constructors.single { it.parameterCount == JOB_PARAMETER_COUNT }
        .newInstance(null, null, jobId, null, null, null, 0, false, false, false, null, null, null) as JobParameters

private const val JOB_PARAMETER_COUNT = 13
