package com.kogen.androidunit.demo.genericvm

import com.google.common.truth.Truth.assertThat
import io.mockk.coEvery
import kotlinx.coroutines.test.runTest
import org.junit.Test

class CounterViewModelTest : AbstractCounterViewModelTest() {

    override val step = 8

    @Test
    fun `refresh loads the initial count from the repository, plus step`() = runTest(dispatcher) {
        coEvery { repository.loadInitialCount() } returns 42

        subject.refresh()

        assertThat(subject.count.value).isEqualTo(50)
    }
}
