package com.kogen.androidunit.demo.plain

import com.kogen.androidunit.annotations.KoGenUnit

interface GreetingRepository {
    fun greetingFor(name: String): String
}

/**
 * Tier 0 spike target: a plain class, not a ViewModel at all. [punctuation] is a plain `String`,
 * not an interface - AndroidUnit can't mock it, so the generated abstract test exposes it as
 * `protected abstract val punctuation: String` for the concrete test to fill in, same as
 * [com.kogen.androidunit.demo.mvi.WeatherViewModel]'s `unitSuffix` does for the MVI tier.
 */
@KoGenUnit
class GreetingFormatter(
    private val repository: GreetingRepository,
    private val punctuation: String,
) {
    fun format(name: String): String = repository.greetingFor(name).uppercase() + punctuation
}
