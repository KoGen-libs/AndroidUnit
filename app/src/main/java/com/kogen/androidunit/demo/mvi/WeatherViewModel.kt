package com.kogen.androidunit.demo.mvi

import com.kogen.androidarc.mvi.BaseMviViewModel
import com.kogen.androidarc.mvi.UiAction
import com.kogen.androidarc.mvi.UiEffect
import com.kogen.androidarc.mvi.UiState
import com.kogen.androidunit.annotations.KoGenUnit

interface WeatherRepository {
    suspend fun currentTemperatureC(city: String): Int
}

sealed interface WeatherAction : UiAction {
    data class Load(val city: String) : WeatherAction
    data object Clear : WeatherAction
}

data class WeatherState(val summary: String = "") : UiState

sealed interface WeatherEffect : UiEffect {
    data object Cleared : WeatherEffect
}

/**
 * Tier 2 target covering two things [StatusViewModel] doesn't:
 * - [WeatherAction.Load] goes through [wrappedRequest] (a *real* async round trip, unlike
 *   [StatusViewModel]'s synchronous repository calls) - the generated test's `onLoad()` needs
 *   `awaitIdle()` between `dispatch()` and reading `state.value` for this to be reliable at all.
 * - [unitSuffix] is a plain `String` constructor param, not an interface - AndroidUnit can't mock
 *   it, so the generated abstract test exposes it as `protected abstract val unitSuffix: String`
 *   for the concrete test to fill in, instead of refusing to generate anything.
 */
@KoGenUnit
class WeatherViewModel(
    private val repository: WeatherRepository,
    private val unitSuffix: String,
) : BaseMviViewModel<WeatherAction, WeatherState, WeatherEffect>(WeatherState()) {
    override fun handleAction(action: WeatherAction) {
        when (action) {
            is WeatherAction.Load -> wrappedRequest(
                call = { repository.currentTemperatureC(action.city) },
                onSuccess = { temp -> updateState { it.copy(summary = "$temp$unitSuffix") } },
            )
            WeatherAction.Clear -> {
                updateState { it.copy(summary = "") }
                emitEffect(WeatherEffect.Cleared)
            }
        }
    }
}
