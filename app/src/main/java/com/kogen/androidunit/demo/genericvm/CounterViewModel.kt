package com.kogen.androidunit.demo.genericvm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.kogen.androidunit.annotations.KoGenUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

interface CounterRepository {
    suspend fun loadInitialCount(): Int
}

/**
 * Tier 1 spike target: a plain androidx ViewModel, not built on AndroidUnit's own MVI base.
 * [step] is a plain `Int`, not an interface - covers the "not interface -> abstract, fill in
 * yourself" path for this tier too, not just the plain-class and MVI tiers.
 */
@KoGenUnit
class CounterViewModel(
    private val repository: CounterRepository,
    private val step: Int,
) : ViewModel() {
    private val _count = MutableStateFlow(0)
    val count = _count.asStateFlow()

    fun refresh() {
        viewModelScope.launch {
            _count.value = repository.loadInitialCount() + step
        }
    }
}
