package com.kogen.androidunit.demo.plain

import com.google.common.truth.Truth.assertThat
import io.mockk.every
import org.junit.Test

class GreetingFormatterTest : AbstractGreetingFormatterTest() {

    override val punctuation = "!"

    @Test
    fun `format uppercases the repository's greeting and appends punctuation`() {
        every { repository.greetingFor("Ann") } returns "hi ann"

        assertThat(subject.format("Ann")).isEqualTo("HI ANN!")
    }
}
