package com.kogen.androidunit.demo.plain

import com.kogen.androidunit.annotations.KoGenUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch

interface EventReporter {
    fun report(event: String)
}

/**
 * Tier 0 target that does its own coroutine work off a `CoroutineScope` tied to
 * `Dispatchers.Main` - not a ViewModel, so `coroutineScope = true` has to be explicit; nothing
 * auto-detects this the way it does for a ViewModel's `viewModelScope`.
 */
@KoGenUnit(coroutineScope = true)
class EventLogger(private val reporter: EventReporter) {
    private val scope: CoroutineScope = MainScope()

    fun logAsync(event: String) {
        scope.launch {
            reporter.report(event)
        }
    }
}
