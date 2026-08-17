package com.kogen.androidunit.demo.plain

import io.mockk.verify
import org.junit.Test

class EventLoggerTest : AbstractEventLoggerTest() {

    @Test
    fun `logAsync reports the event`() {
        subject.logAsync("clicked")

        verify { reporter.report("clicked") }
    }
}
