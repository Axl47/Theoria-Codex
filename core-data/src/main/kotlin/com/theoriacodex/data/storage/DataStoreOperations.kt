package com.theoriacodex.data.storage

import androidx.datastore.core.DataStore
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.withContext

internal suspend fun <T> DataStore<T>.updateDataInBackground(storage: CoroutineContext, transform: suspend (T) -> T): T =
    withContext(storage) { updateData(transform) }
