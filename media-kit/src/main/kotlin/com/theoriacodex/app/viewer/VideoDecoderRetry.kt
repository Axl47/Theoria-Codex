@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import androidx.media3.common.PlaybackException

const val VIDEO_DECODER_RETRY_DELAY_MS = 250L

private val DECODER_ERRORS = setOf(
    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
    PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
    PlaybackException.ERROR_CODE_DECODING_FAILED,
    PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED,
    PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSOR_INIT_FAILED,
    PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED,
)

fun isRetryableDecoderError(errorCode: Int): Boolean = errorCode in DECODER_ERRORS
