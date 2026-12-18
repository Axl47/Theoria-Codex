package com.theoriacodex.app.viewer

import java.util.concurrent.Executor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor

class ViewerGifLane : Executor by Dispatchers.Default.limitedParallelism(1).asExecutor() {
    var clockOwner: Any? = null
}
