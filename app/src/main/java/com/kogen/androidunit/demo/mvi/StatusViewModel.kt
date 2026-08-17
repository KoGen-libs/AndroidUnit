package com.kogen.androidunit.demo.mvi

import com.kogen.androidunit.annotations.KoGenUnit
import com.kogen.androidarc.mvi.BaseMviViewModel
import com.kogen.androidarc.mvi.UiAction
import com.kogen.androidarc.mvi.UiEffect
import com.kogen.androidarc.mvi.UiState

interface StatusRepository {
    fun currentStatus(): String
    fun setStatus(text: String)
}

sealed interface StatusAction : UiAction {
    data object Refresh : StatusAction
    data class SetStatus(val text: String) : StatusAction
}

data class StatusState(val status: String = "") : UiState

sealed interface StatusEffect : UiEffect {
    data object Refreshed : StatusEffect
}

/** Tier 2 target: a real AndroidUnit/androidArc MVI ViewModel - @KoGenUnit alone is enough, AndroidUnit detects the direct BaseMviViewModel supertype itself. */
@KoGenUnit
class StatusViewModel(
    private val repository: StatusRepository,
) : BaseMviViewModel<StatusAction, StatusState, StatusEffect>(StatusState()) {
    override fun handleAction(action: StatusAction) {
        when (action) {
            is StatusAction.Refresh -> {
                updateState { it.copy(status = repository.currentStatus()) }
                emitEffect(StatusEffect.Refreshed)
            }

            is StatusAction.SetStatus -> {
                repository.setStatus(action.text)
                updateState { it.copy(status = action.text) }
            }
        }
    }
}
