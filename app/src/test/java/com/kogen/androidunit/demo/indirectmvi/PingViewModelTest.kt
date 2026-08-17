package com.kogen.androidunit.demo.indirectmvi

import com.google.common.truth.Truth.assertThat
import io.mockk.every
import org.junit.Test

class PingViewModelTest : AbstractPingViewModelTest() {

    @Test
    fun `dispatching Ping updates lastPing from the repository`() {
        every { repository.ping() } returns "pong"

        subject.dispatch(PingAction.Ping)

        assertThat(subject.state.value.lastPing).isEqualTo("pong")
    }
}
