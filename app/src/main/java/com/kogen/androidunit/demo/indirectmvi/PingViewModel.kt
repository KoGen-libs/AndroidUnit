package com.kogen.androidunit.demo.indirectmvi

import com.kogen.androidarc.mvi.BaseMviViewModel
import com.kogen.androidarc.mvi.UiAction
import com.kogen.androidarc.mvi.UiEffect
import com.kogen.androidarc.mvi.UiState
import com.kogen.androidunit.annotations.KoGenUnit

interface PingRepository {
    fun ping(): String
}

sealed interface PingAction : UiAction {
    data object Ping : PingAction
}

data class PingState(val lastPing: String = "") : UiState

sealed interface PingEffect : UiEffect

/**
 * One level of indirection between [PingViewModel] and [BaseMviViewModel] - AndroidUnit can't
 * resolve `<Action, State, Effect>` through this, so [PingViewModel]'s `@KoGenUnit` only gets a
 * warning plus base-tier scaffolding (mocks + coroutine scope), not per-Action tests. See
 * [PingViewModel] itself.
 */
abstract class MiddleViewModel(
    private val repository: PingRepository,
) : BaseMviViewModel<PingAction, PingState, PingEffect>(PingState()) {
    override fun handleAction(action: PingAction) {
        when (action) {
            PingAction.Ping -> updateState { it.copy(lastPing = repository.ping()) }
        }
    }
}

/** Demonstrates the indirect-inheritance tier: extends [BaseMviViewModel] through [MiddleViewModel], not directly. */
@KoGenUnit
class PingViewModel(repository: PingRepository) : MiddleViewModel(repository)
