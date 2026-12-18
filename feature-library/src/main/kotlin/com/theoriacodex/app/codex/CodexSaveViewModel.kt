package com.theoriacodex.app.codex

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.theoriacodex.app.codex.transfer.CodexSaveResult
import com.theoriacodex.app.codex.transfer.CodexTransferService
import com.theoriacodex.data.repository.CodexRepository
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.data.repository.StatisticsRepository
import com.theoriacodex.domain.model.Post
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

class CodexSaveViewModel(
    transfer: CodexTransferService,
    codices: CodexRepository,
    statistics: StatisticsRepository,
) : ViewModel() {
    private val saver = CodexSaver(transfer, codices, statistics)
    private val messages = Channel<String>(Channel.BUFFERED)
    val effects = messages.receiveAsFlow()

    fun save(
        codexId: String,
        posts: List<Post>,
        cacheFullImage: Boolean,
        fromForYou: Boolean,
        newCollectionName: String? = null,
        profileId: String = ProfileLibraryIds.ownerOf(codexId),
        onSaved: () -> Unit = {},
    ) {
        viewModelScope.launch {
            val result = saver.save(codexId, posts, cacheFullImage, fromForYou, newCollectionName, profileId)
            if (result is CodexSaveResult.Success) onSaved()
            val codexName = if (result is CodexSaveResult.Success) {
                saver.codexName(codexId) ?: newCollectionName ?: "Codex"
            } else "Codex"
            messages.send(
                when (result) {
                    is CodexSaveResult.Failure -> result.message
                    is CodexSaveResult.Success -> when {
                        result.cacheFailures > 0 -> "Posts saved. Some offline copies could not be cached."
                        result.inserted == 0 -> "Posts are already in this Codex."
                        result.inserted == 1 -> "Post saved to $codexName."
                        else -> "${result.inserted} posts saved to $codexName."
                    }
                },
            )
        }
    }
}
