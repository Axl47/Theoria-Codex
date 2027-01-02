package com.theoriacodex.app.ui.backstack

import android.os.Bundle
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import java.util.UUID
import kotlinx.serialization.Serializable

@Serializable
internal data class EntryMarks(
    val trailLabel: String? = null,
    val trailKey: String? = null,
    val trailTag: String? = null,
    val trailReplay: List<String>? = null,
    val sharedFocusUsed: Boolean = false,
    val linkedEntryOpened: Boolean = false,
    val tagSheetRequested: Boolean = false,
    val visitedCodex: String? = null,
)

@Stable
internal class BackStackEntry private constructor(
    val screen: AppScreen,
    val below: BackStackEntry?,
    val id: String,
    val revision: Int,
    private val markState: MutableState<EntryMarks>,
    val savedState: EntrySavedState,
) {
    constructor(
        screen: AppScreen,
        below: BackStackEntry?,
        id: String = UUID.randomUUID().toString(),
        revision: Int = 0,
        marks: EntryMarks = EntryMarks(),
        savedState: Bundle? = null,
    ) : this(screen, below, id, revision, mutableStateOf(marks), EntrySavedState(savedState))

    var marks by markState

    val searchOrigin: String? = if (screen is AppScreen.BranchSearch) id else below?.searchOrigin
    val viewersBelow: List<BackStackEntry> = below?.takeIf { it.screen == AppScreen.Viewer }?.let { it.viewersBelow + it }.orEmpty()

    fun reusedFor(screen: AppScreen) = BackStackEntry(screen, below, id, revision + 1, markState, savedState)
}

internal class EntrySavedState(restored: Bundle?) : SavedStateRegistryOwner {
    override val lifecycle = LifecycleRegistry(this)
    private val controller = SavedStateRegistryController.create(this)
    override val savedStateRegistry get() = controller.savedStateRegistry

    init {
        controller.performRestore(restored)
        lifecycle.currentState = Lifecycle.State.CREATED
    }

    fun save() = Bundle().also(controller::performSave)
}
