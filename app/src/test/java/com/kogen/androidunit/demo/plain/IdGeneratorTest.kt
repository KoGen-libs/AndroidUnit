package com.kogen.androidunit.demo.plain

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class IdGeneratorTest : AbstractIdGeneratorTest() {

    @Test
    fun `next returns increasing ids starting at 1`() {
        assertThat(subject.next()).isEqualTo(1)
        assertThat(subject.next()).isEqualTo(2)
    }
}
