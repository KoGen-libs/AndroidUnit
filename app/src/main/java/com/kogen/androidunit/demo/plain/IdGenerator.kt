package com.kogen.androidunit.demo.plain

import com.kogen.androidunit.annotations.KoGenUnit
import java.util.concurrent.atomic.AtomicInteger

/** Tier 0 target with zero constructor parameters - covers that edge case in the generated `setUp()`'s constructor call. */
@KoGenUnit
class IdGenerator {
    private val counter = AtomicInteger(0)

    fun next(): Int = counter.incrementAndGet()
}
