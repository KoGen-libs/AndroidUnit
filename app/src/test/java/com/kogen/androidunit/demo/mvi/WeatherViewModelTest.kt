package com.kogen.androidunit.demo.mvi

import com.google.common.truth.Truth.assertThat
import io.mockk.coEvery

class WeatherViewModelTest : AbstractWeatherViewModelTest() {

    override val unitSuffix = "°C"

    override fun createLoad() = WeatherAction.Load("Almaty")

    override fun arrangeLoad() {
        coEvery { repository.currentTemperatureC("Almaty") } returns 28
    }

    override suspend fun verifyLoad(state: WeatherState) {
        assertThat(state.summary).isEqualTo("28°C")
    }

    override suspend fun verifyClear(state: WeatherState) {
        assertThat(state.summary).isEmpty()
        assertThat(awaitEffect()).isEqualTo(WeatherEffect.Cleared)
    }
}
