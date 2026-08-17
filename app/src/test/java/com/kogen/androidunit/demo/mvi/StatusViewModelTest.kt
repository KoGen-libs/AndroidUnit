package com.kogen.androidunit.demo.mvi

import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.verify

class StatusViewModelTest : AbstractStatusViewModelTest() {

    override fun arrangeRefresh() {
        every { repository.currentStatus() } returns "OK"
    }

    override suspend fun verifyRefresh(state: StatusState) {
        assertThat(state.status).isEqualTo("OK")
        assertThat(awaitEffect()).isEqualTo(StatusEffect.Refreshed)
    }

    override fun createSetStatus() = StatusAction.SetStatus("DEGRADED")

    override suspend fun verifySetStatus(state: StatusState) {
        assertThat(state.status).isEqualTo("DEGRADED")
        verify { repository.setStatus("DEGRADED") }
        assertNoEffect()
    }
}
