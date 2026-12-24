@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.content.Context
import android.widget.FrameLayout
import androidx.media3.common.text.Cue
import androidx.media3.ui.SubtitleView

class ViewerSubtitleOverlay(context: Context) : FrameLayout(context) {
    private val placed = SubtitleView(context)
    private val dialogue = SubtitleView(context)
    private val gapPx = SUBTITLE_GAP_DP * context.resources.displayMetrics.density

    init {
        addView(placed)
        addView(dialogue)
    }

    var sizePercent: Int? = null
        set(value) {
            if (field == value) return
            field = value
            value?.let { percent -> listOf(placed, dialogue).forEach { it.applyViewerSubtitleStyle(percent) } }
        }

    var bottomCoverPx: Float = 0f
        set(value) {
            field = value
            liftDialogue(height)
        }

    fun setCues(cues: List<Cue>) {
        val (spoken, positioned) = cues.map(::sanitizeViewerSubtitleCue).partition { it.isDialogue }
        placed.setCues(positioned)
        dialogue.setCues(spoken.map { it.onBottomEdge() })
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        liftDialogue(h)
    }

    private fun liftDialogue(height: Int) {
        dialogue.translationY = -maxOf(height * SUBTITLE_RESTING_FRACTION, bottomCoverPx + gapPx)
    }
}

private val Cue.isDialogue: Boolean
    get() = bitmap == null && verticalType == Cue.TYPE_UNSET && when {
        line == Cue.DIMEN_UNSET -> true
        lineType == Cue.LINE_TYPE_NUMBER -> line < 0f
        else -> lineAnchor == Cue.ANCHOR_TYPE_END && PARSER_DEFAULT_MARGINS.any { margin ->
            line == 1f - margin && (position == margin || position == PARSER_DEFAULT_CENTER || position == 1f - margin)
        }
    }

private fun Cue.onBottomEdge(): Cue =
    if (lineType == Cue.LINE_TYPE_FRACTION) buildUpon().setLine(Cue.DIMEN_UNSET, Cue.TYPE_UNSET).build() else this

private const val SUBTITLE_RESTING_FRACTION = 0.04f
private const val SUBTITLE_GAP_DP = 3f
private const val PARSER_DEFAULT_CENTER = 0.5f
private val PARSER_DEFAULT_MARGINS = listOf(0.05f, 0.08f)
